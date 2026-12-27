package io.github.hyperos.truerotationlock;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.SystemClock;
import android.view.Surface;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * True Rotation Lock Xposed module entry (system_server only).
 *
 * Hooks DisplayRotation & ActivityTaskSupervisor inside "android" (system_server):
 * 1. Never injects into game or third-party app processes.
 * 2. Keeps global mUserRotation locked to portrait (ROTATION_0) so landscape never leaks
 *    to Launcher, recents-switched apps, or freeform windows expanded to fullscreen.
 * 3. When system rotation lock is ON:
 *    - SENSOR_LANDSCAPE apps (games / landscape video): adopt current 90°/270° sensor pose
 *      on entry from portrait, then stay strictly locked with no 180° flip.
 *    - Normal apps where user enabled rotation lock while in landscape: marked per-package
 *      as landscape-locked until rotation lock is turned OFF or task is removed from recents,
 *      following the exact same entry-pose & lock behavior without infecting other apps.
 *    - Optional toggle to also cover SENSOR / FULL_SENSOR / SENSOR_PORTRAIT apps.
 *    - Blacklisted apps bypass the module completely (100% stock behavior).
 */
public final class RotationLockHook implements IXposedHookLoadPackage {
    private static final String TAG = "TrueRotationLock";
    private static final int USER_ROTATION_FREE = 0;
    private static final int USER_ROTATION_LOCKED = 1;
    private static final long PREFS_RELOAD_MIN_INTERVAL_MS = 200L;

    private static volatile XSharedPreferences sPrefs;
    private static volatile long sLastPrefsCheckMs = 0L;
    private static volatile boolean sEnabled = true;
    private static volatile boolean sIncludeAllSensor = false;
    private static volatile Set<String> sBlacklist = Collections.emptySet();

    /**
     * Packages that were manually locked while in landscape (for flexible/normal apps).
     * Value stores the fallback landscape rotation (ROTATION_90 or ROTATION_270) when
     * re-entering the app while holding the phone upright.
     */
    private static final ConcurrentHashMap<String, Integer> sManualLandscapePackages =
            new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        initPrefs();
        hookDisplayRotation(lpparam.classLoader);
        hookTaskRemoval(lpparam.classLoader);
        XposedBridge.log(TAG + ": initialized in system_server");
    }

    private static void initPrefs() {
        try {
            XSharedPreferences xsp = new XSharedPreferences(Prefs.PACKAGE_NAME, Prefs.PREFS_NAME);
            xsp.makeWorldReadable();
            sPrefs = xsp;
            reloadPrefsLocked(true);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": initPrefs failed: " + t);
        }
    }

    private static void refreshPrefsIfNeeded() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastPrefsCheckMs < PREFS_RELOAD_MIN_INTERVAL_MS) {
            return;
        }
        synchronized (RotationLockHook.class) {
            now = SystemClock.uptimeMillis();
            if (now - sLastPrefsCheckMs < PREFS_RELOAD_MIN_INTERVAL_MS) {
                return;
            }
            sLastPrefsCheckMs = now;
            reloadPrefsLocked(false);
        }
    }

    private static void reloadPrefsLocked(boolean force) {
        XSharedPreferences xsp = sPrefs;
        if (xsp == null) return;
        try {
            if (force || xsp.hasFileChanged()) {
                xsp.reload();
                sEnabled = xsp.getBoolean(Prefs.KEY_ENABLED, true);
                sIncludeAllSensor = xsp.getBoolean(Prefs.KEY_INCLUDE_ALL_SENSOR, false);
                Set<String> raw = xsp.getStringSet(Prefs.KEY_BLACKLIST, Collections.emptySet());
                sBlacklist = raw == null
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(new HashSet<>(raw));
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": reloadPrefs failed: " + t);
        }
    }

    private static void hookDisplayRotation(ClassLoader cl) {
        Class<?> drClass = XposedHelpers.findClassIfExists("com.android.server.wm.DisplayRotation", cl);
        if (drClass == null) {
            XposedBridge.log(TAG + ": DisplayRotation class not found");
            return;
        }

        // 1. Track rotation lock ON/OFF and enforce global portrait user_rotation
        XposedBridge.hookAllMethods(drClass, "setUserRotation", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length < 2) return;
                if (!(param.args[0] instanceof Integer) || !(param.args[1] instanceof Integer)) return;
                if (!isDefaultDisplay(param.thisObject)) return;

                int mode = (Integer) param.args[0];
                if (mode != USER_ROTATION_LOCKED) {
                    // Do NOT clear sManualLandscapePackages here yet!
                    // On HyperOS/Android, setUserRotation(FREE) writes Settings asynchronously
                    // while mUserRotationMode in memory is still LOCKED for a few milliseconds.
                    // Clearing early causes an intermediate rotationForOrientation() call to see
                    // LOCKED + no manual entry -> flashes back to portrait before snapping back to landscape.
                    return;
                }

                refreshPrefsIfNeeded();
                if (!sEnabled) return;

                int currentRot = getIntFieldSafe(param.thisObject, "mRotation", Surface.ROTATION_0);
                if (isLandscapeOrSeascape(param.thisObject, currentRot)) {
                    Object ar = getForegroundFullscreenActivity(param.thisObject);
                    String pkg = getPackageNameFromActivity(ar);
                    if (pkg != null && !isHomeActivity(ar, pkg) && !sBlacklist.contains(pkg)) {
                        int appOrient = getIntFieldSafe(param.thisObject, "mCurrentAppOrientation",
                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                        if (isManuallyLockableOrientation(appOrient)) {
                            sManualLandscapePackages.put(pkg, currentRot);
                        }
                    }
                }

                // Keep global user_rotation strictly at portrait so landscape never leaks
                // to Launcher, recents-switched apps, or expanded freeform windows.
                int portraitRot = getIntFieldSafe(param.thisObject, "mPortraitRotation", Surface.ROTATION_0);
                param.args[1] = portraitRot;
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) return;
                if (!isDefaultDisplay(param.thisObject)) return;
                // Only clear if this call was explicitly unlocking (FREE) AND in-memory mode is now FREE.
                // Never clear during a LOCKED call while in-memory mode is still asynchronously FREE!
                int reqMode = (Integer) param.args[0];
                int curMode = getIntFieldSafe(param.thisObject, "mUserRotationMode", USER_ROTATION_FREE);
                if (reqMode == USER_ROTATION_FREE && curMode == USER_ROTATION_FREE) {
                    sManualLandscapePackages.clear();
                }
            }
        });

        // 2. Track LOCKED <-> FREE transitions in updateSettings()
        XposedBridge.hookAllMethods(drClass, "updateSettings", new XC_MethodHook() {
            private final ThreadLocal<Integer> prevMode = new ThreadLocal<>();

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!isDefaultDisplay(param.thisObject)) return;
                prevMode.set(getIntFieldSafe(param.thisObject, "mUserRotationMode", USER_ROTATION_FREE));
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Integer oldMode = prevMode.get();
                prevMode.remove();
                if (!isDefaultDisplay(param.thisObject)) return;
                int newMode = getIntFieldSafe(param.thisObject, "mUserRotationMode", USER_ROTATION_FREE);
                if (oldMode == null || oldMode == newMode) return;

                if (oldMode == USER_ROTATION_LOCKED && newMode == USER_ROTATION_FREE) {
                    sManualLandscapePackages.clear();
                } else if (oldMode == USER_ROTATION_FREE && newMode == USER_ROTATION_LOCKED) {
                    // Fallback capture if lock was toggled directly via Settings (bypassing setUserRotation)
                    refreshPrefsIfNeeded();
                    if (!sEnabled) return;
                    int currentRot = getIntFieldSafe(param.thisObject, "mRotation", Surface.ROTATION_0);
                    if (isLandscapeOrSeascape(param.thisObject, currentRot)) {
                        Object ar = getForegroundFullscreenActivity(param.thisObject);
                        String pkg = getPackageNameFromActivity(ar);
                        if (pkg != null && !isHomeActivity(ar, pkg) && !sBlacklist.contains(pkg)) {
                            int appOrient = getIntFieldSafe(param.thisObject, "mCurrentAppOrientation",
                                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                            if (isManuallyLockableOrientation(appOrient)) {
                                sManualLandscapePackages.putIfAbsent(pkg, currentRot);
                            }
                        }
                    }
                    int portraitRot = getIntFieldSafe(param.thisObject, "mPortraitRotation", Surface.ROTATION_0);
                    try {
                        XposedHelpers.setIntField(param.thisObject, "mUserRotation", portraitRot);
                    } catch (Throwable ignored) {}
                }
            }
        });

        // 3. Core rotation decision hook
        XposedHelpers.findAndHookMethod(
                drClass,
                "rotationForOrientation",
                int.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDefaultDisplay(param.thisObject)) return;

                        refreshPrefsIfNeeded();
                        if (!sEnabled) return;

                        int userMode = getIntFieldSafe(param.thisObject, "mUserRotationMode", USER_ROTATION_FREE);
                        if (userMode != USER_ROTATION_LOCKED) return;

                        // Respect explicit fixed-to-user-rotation override (e.g. adb wm command)
                        if (isFixedToUserRotation(param.thisObject)) return;

                        int orientation = (Integer) param.args[0];
                        int lastRotation = (Integer) param.args[1];

                        // Respect explicit locked / special hardware overrides
                        if (orientation == ActivityInfo.SCREEN_ORIENTATION_LOCKED) return;
                        if (hasHardwareRotationOverride(param.thisObject)) return;

                        Object ar = getForegroundFullscreenActivity(param.thisObject);
                        String pkg = getPackageNameFromActivity(ar);
                        if (pkg != null && sBlacklist.contains(pkg)) {
                            return; // Blacklisted app: 100% stock behavior
                        }

                        // Case A: Forced sensor landscape apps (most landscape games & video players)
                        if (orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                            int target = resolveLandscapeLockedRotation(
                                    param.thisObject, lastRotation,
                                    getIntFieldSafe(param.thisObject, "mLandscapeRotation", Surface.ROTATION_90));
                            param.setResult(target);
                            return;
                        }

                        // Case B: Normal apps manually locked while in landscape
                        Integer manualFallback = pkg == null ? null : sManualLandscapePackages.get(pkg);
                        if (manualFallback != null && isFlexibleForManualLandscape(orientation)) {
                            int target = resolveLandscapeLockedRotation(
                                    param.thisObject, lastRotation, manualFallback);
                            param.setResult(target);
                            return;
                        }

                        // Case C: Optional coverage for all-sensor / portrait-sensor apps
                        if (sIncludeAllSensor) {
                            if (orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT) {
                                int target = resolvePortraitLockedRotation(param.thisObject, lastRotation);
                                param.setResult(target);
                                return;
                            }
                            if (orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR
                                    || orientation == ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR) {
                                if (isLandscapeOrSeascape(param.thisObject, lastRotation)) {
                                    param.setResult(lastRotation);
                                } else if (manualFallback != null) {
                                    param.setResult(resolveLandscapeLockedRotation(
                                            param.thisObject, lastRotation, manualFallback));
                                } else {
                                    param.setResult(resolvePortraitLockedRotation(
                                            param.thisObject, lastRotation));
                                }
                            }
                        }
                    }
                });
    }

    private static void hookTaskRemoval(ClassLoader cl) {
        Class<?> atsClass = XposedHelpers.findClassIfExists(
                "com.android.server.wm.ActivityTaskSupervisor", cl);
        if (atsClass == null) {
            XposedBridge.log(TAG + ": ActivityTaskSupervisor class not found");
            return;
        }
        XposedBridge.hookAllMethods(atsClass, "removeTask", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                String pkg = getPackageNameFromTask(param.args[0]);
                if (pkg != null) {
                    sManualLandscapePackages.remove(pkg);
                }
            }
        });
    }

    /**
     * Unified landscape lock rule:
     * - If already in landscape (90° or 270°): stay locked at lastRotation (never flip 180°).
     * - If entering landscape from portrait: adopt live sensor 90°/270° immediately;
     *   if device is held upright or sensor unavailable, fall back to defaultLandscape.
     */
    private static int resolveLandscapeLockedRotation(
            Object displayRotation, int lastRotation, int defaultLandscape) {
        if (isLandscapeOrSeascape(displayRotation, lastRotation)) {
            return lastRotation;
        }
        int sensorRot = getCurrentSensorRotation(displayRotation);
        if (isLandscapeOrSeascape(displayRotation, sensorRot)) {
            return sensorRot;
        }
        return isLandscapeOrSeascape(displayRotation, defaultLandscape)
                ? defaultLandscape
                : getIntFieldSafe(displayRotation, "mLandscapeRotation", Surface.ROTATION_90);
    }

    private static int resolvePortraitLockedRotation(Object displayRotation, int lastRotation) {
        if (isAnyPortrait(displayRotation, lastRotation)) {
            return lastRotation;
        }
        int sensorRot = getCurrentSensorRotation(displayRotation);
        if (isAnyPortrait(displayRotation, sensorRot)) {
            return sensorRot;
        }
        return getIntFieldSafe(displayRotation, "mPortraitRotation", Surface.ROTATION_0);
    }

    private static int getCurrentSensorRotation(Object displayRotation) {
        try {
            Object listener = XposedHelpers.getObjectField(displayRotation, "mOrientationListener");
            if (listener != null) {
                Object proposed = XposedHelpers.callMethod(listener, "getProposedRotation");
                if (proposed instanceof Integer) {
                    int rot = (Integer) proposed;
                    if (rot >= 0) {
                        return rot;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return getIntFieldSafe(displayRotation, "mLastSensorRotation", -1);
    }

    private static boolean isManuallyLockableOrientation(int orientation) {
        switch (orientation) {
            case ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED:
            case ActivityInfo.SCREEN_ORIENTATION_USER:
            case ActivityInfo.SCREEN_ORIENTATION_FULL_USER:
            case ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE:
            case ActivityInfo.SCREEN_ORIENTATION_BEHIND:
                return true;
            case ActivityInfo.SCREEN_ORIENTATION_SENSOR:
            case ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR:
                return sIncludeAllSensor;
            default:
                return false;
        }
    }

    private static boolean isFlexibleForManualLandscape(int orientation) {
        switch (orientation) {
            case ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED:
            case ActivityInfo.SCREEN_ORIENTATION_USER:
            case ActivityInfo.SCREEN_ORIENTATION_FULL_USER:
            case ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE:
            case ActivityInfo.SCREEN_ORIENTATION_BEHIND:
                return true;
            default:
                return false;
        }
    }

    private static boolean isDefaultDisplay(Object displayRotation) {
        try {
            return XposedHelpers.getBooleanField(displayRotation, "isDefaultDisplay");
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isFixedToUserRotation(Object displayRotation) {
        try {
            Object r = XposedHelpers.callMethod(displayRotation, "isFixedToUserRotation");
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasHardwareRotationOverride(Object displayRotation) {
        try {
            if (XposedHelpers.getBooleanField(displayRotation, "mDemoRotationLock")) {
                return true;
            }
            Object policy = XposedHelpers.getObjectField(displayRotation, "mDisplayPolicy");
            if (policy != null) {
                Object vr = XposedHelpers.callMethod(policy, "isPersistentVrModeEnabled");
                if (Boolean.TRUE.equals(vr)) return true;
                Object hdmi = XposedHelpers.callMethod(policy, "isHdmiPlugged");
                if (Boolean.TRUE.equals(hdmi)) {
                    int undocked = getIntFieldSafe(displayRotation, "mUndockedHdmiRotation", -1);
                    boolean demoHdmi = getBooleanFieldSafe(displayRotation, "mDemoHdmiRotationLock", false);
                    if (undocked >= 0 || demoHdmi) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isLandscapeOrSeascape(Object displayRotation, int rotation) {
        int land = getIntFieldSafe(displayRotation, "mLandscapeRotation", Surface.ROTATION_90);
        int sea = getIntFieldSafe(displayRotation, "mSeascapeRotation", Surface.ROTATION_270);
        return rotation == land || rotation == sea;
    }

    private static boolean isAnyPortrait(Object displayRotation, int rotation) {
        int port = getIntFieldSafe(displayRotation, "mPortraitRotation", Surface.ROTATION_0);
        int upsideDown = getIntFieldSafe(displayRotation, "mUpsideDownRotation", Surface.ROTATION_180);
        return rotation == port || rotation == upsideDown;
    }

    private static Object getForegroundFullscreenActivity(Object displayRotation) {
        try {
            Object dc = XposedHelpers.getObjectField(displayRotation, "mDisplayContent");
            if (dc == null) return null;

            // 1. Best source on HyperOS / Android 14-17: orientation source app (ignores freeform)
            Object ar = callNoArgSafe(dc, "getLastOrientationSourceApp");
            if (ar != null && !isFreeform(ar)) return ar;

            // 2. Fallback: top running activity excluding freeform windows
            ar = callNoArgSafe(dc, "topRunningActivityExcludeFreeform");
            if (ar != null && !isFreeform(ar)) return ar;

            // 3. Fallback: walk getLastOrientationSource()
            Object src = callNoArgSafe(dc, "getLastOrientationSource");
            if (src != null) {
                Object asAr = callNoArgSafe(src, "asActivityRecord");
                if (asAr != null && !isFreeform(asAr)) return asAr;
            }

            // 4. Final fallback: focusedApp / topRunningActivity
            Object focused = getObjectFieldSafe(dc, "mFocusedApp");
            if (focused != null && !isFreeform(focused)) return focused;

            return callNoArgSafe(dc, "topRunningActivity");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isFreeform(Object activityRecord) {
        if (activityRecord == null) return false;
        Object r = callNoArgSafe(activityRecord, "inFreeformWindowingMode");
        return Boolean.TRUE.equals(r);
    }

    private static boolean isHomeActivity(Object activityRecord, String pkg) {
        if ("com.miui.home".equals(pkg)) return true;
        if (activityRecord == null) return false;
        Object r = callNoArgSafe(activityRecord, "isActivityTypeHome");
        return Boolean.TRUE.equals(r);
    }

    private static String getPackageNameFromActivity(Object activityRecord) {
        if (activityRecord == null) return null;
        Object pkg = getObjectFieldSafe(activityRecord, "packageName");
        return pkg instanceof String ? (String) pkg : null;
    }

    private static String getPackageNameFromTask(Object task) {
        if (task == null) return null;
        try {
            Object realAct = getObjectFieldSafe(task, "realActivity");
            if (realAct instanceof ComponentName) {
                return ((ComponentName) realAct).getPackageName();
            }
            Object origAct = getObjectFieldSafe(task, "origActivity");
            if (origAct instanceof ComponentName) {
                return ((ComponentName) origAct).getPackageName();
            }
            Object intent = getObjectFieldSafe(task, "intent");
            if (intent instanceof Intent) {
                ComponentName cn = ((Intent) intent).getComponent();
                if (cn != null) return cn.getPackageName();
                String p = ((Intent) intent).getPackage();
                if (p != null) return p;
            }
            Object topAr = callNoArgSafe(task, "getTopMostActivity");
            if (topAr != null) {
                return getPackageNameFromActivity(topAr);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object callNoArgSafe(Object target, String methodName) {
        try {
            return XposedHelpers.callMethod(target, methodName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getObjectFieldSafe(Object target, String fieldName) {
        try {
            return XposedHelpers.getObjectField(target, fieldName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getIntFieldSafe(Object target, String fieldName, int fallback) {
        try {
            return XposedHelpers.getIntField(target, fieldName);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static boolean getBooleanFieldSafe(Object target, String fieldName, boolean fallback) {
        try {
            return XposedHelpers.getBooleanField(target, fieldName);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
