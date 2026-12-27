package io.github.hyperos.truerotationlock;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String PERM_GET_INSTALLED_APPS = "com.android.permission.GET_INSTALLED_APPS";
    private static final int REQ_GET_INSTALLED_APPS = 1001;
    private static final long SEARCH_ANIM_DURATION_MS = 220L;

    private SharedPreferences prefs;
    private boolean xposedActive;
    private final Set<String> blacklist = new HashSet<>();
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> homeApps = new ArrayList<>();
    private final List<AppEntry> searchApps = new ArrayList<>();

    private boolean showSystemApps = false;
    private boolean appsLoaded = false;
    private boolean requestedPermOnce = false;
    private boolean lastPermGranted = false;
    private boolean searchOverlayOpen = false;
    private boolean animatingSearch = false;
    private float savedSearchDeltaY = 0f;
    private int cancelSlotWidth = 0;
    private ValueAnimator searchAnimator;
    private String searchQuery = "";

    private int sysTopInset = 0;
    private int sysBottomInset = 0;
    private int imeBottomInset = 0;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Drawable> iconCache = new LruCache<>(160);

    // Home full-page scrollable ListView (header cards + app list scroll seamlessly as one page)
    private ListView homeListView;
    private AppListAdapter homeAdapter;
    private LinearLayout permCardView;
    private LinearLayout homeSearchTrigger;
    private TextView homeCountChipView;
    private TextView homeShowSystemChipView;
    private TextView homeEmptyOrLoadingView;

    // Animated Search Overlay (strictly outside ListView -> zero focus loss, smooth Hero slide-to-top)
    private FrameLayout searchOverlay;
    private View searchBackdrop;
    private LinearLayout searchColumn;
    private FrameLayout searchBarRow;
    private LinearLayout searchBar;
    private LiquidGlassDrawable searchBarDrawable;
    private EditText searchInput;
    private TextView searchCancelBtn;
    private LinearLayout searchChipsRow;
    private TextView searchCountChipView;
    private TextView searchShowSystemChipView;
    private TextView searchEmptyView;
    private ListView searchListView;
    private AppListAdapter searchAdapter;

    private float density;
    private float nativeRefreshRate = 120f;
    private OnBackInvokedCallback backCallback;

    private static final class AppEntry {
        final String packageName;
        final String label;
        final String labelLower;
        final String pkgLower;
        final boolean isSystem;

        AppEntry(String packageName, String label, boolean isSystem) {
            this.packageName = packageName;
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.ROOT);
            this.pkgLower = packageName.toLowerCase(Locale.ROOT);
            this.isSystem = isSystem;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;

        configureEdgeToEdge();
        configureNativeRefreshRate();

        Prefs.Holder holder = Prefs.open(this);
        prefs = holder.prefs;
        xposedActive = holder.xposedActive;
        blacklist.addAll(Prefs.getBlacklist(prefs));

        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. Ambient blurred mesh glow background
        AmbientGlassBackgroundView bgView = new AmbientGlassBackgroundView(this);
        root.addView(bgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Full-page scrollable home ListView (no EditText inside -> smooth 120Hz whole-page scroll)
        homeListView = new ListView(this);
        homeListView.setDivider(null);
        homeListView.setDividerHeight(dp(8));
        homeListView.setSelector(android.R.color.transparent);
        homeListView.setClipToPadding(false);
        homeListView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        homeListView.setVerticalScrollBarEnabled(false);
        homeListView.addHeaderView(buildHomeHeaderView(), null, false);
        homeListView.addFooterView(buildFooterView(), null, false);

        homeAdapter = new AppListAdapter(homeApps, false);
        homeListView.setAdapter(homeAdapter);
        applyViewFrameRate(homeListView, View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        root.addView(homeListView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 3. Animated Search Overlay layer (hidden by default)
        searchOverlay = buildSearchOverlay();
        searchOverlay.setVisibility(View.GONE);
        root.addView(searchOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            sysTopInset = sys.top;
            sysBottomInset = sys.bottom;
            imeBottomInset = ime.bottom;
            applyAllInsets();
            return insets;
        });

        backCallback = () -> {
            if (searchOverlayOpen) {
                closeSearchOverlay();
            } else {
                finish();
            }
        };
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);

        ensureAppListPermissionAndLoad(true);
    }

    private void applyAllInsets() {
        if (animatingSearch) return;
        int side = dp(16);
        homeListView.setPadding(side, sysTopInset + dp(12), side, sysBottomInset + dp(24));
        int searchBottom = Math.max(sysBottomInset, imeBottomInset);
        searchColumn.setPadding(side, sysTopInset + dp(12), side, searchBottom);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean nowGranted = hasAppListPermission();
        if (nowGranted != lastPermGranted || (nowGranted && allApps.isEmpty())) {
            ensureAppListPermissionAndLoad(false);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_GET_INSTALLED_APPS) {
            boolean granted = (grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED)
                    || hasAppListPermission();
            lastPermGranted = granted;
            updatePermissionBanner(granted);
            loadInstalledApps();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (backCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            } catch (Throwable ignored) {}
        }
        ioExecutor.shutdownNow();
    }

    // ==================== Smooth Native-Refresh-Rate Linear Search Transition ====================

    private void configureNativeRefreshRate() {
        try {
            Display display = getDisplay();
            if (display != null && display.getMode() != null) {
                float hz = display.getMode().getRefreshRate();
                if (hz >= 60f) {
                    nativeRefreshRate = hz;
                }
            }
            getWindow().setFrameRateBoostOnTouchEnabled(true);
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredRefreshRate = nativeRefreshRate;
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {}
    }

    private void applyViewFrameRate(View view, float frameRate) {
        if (view == null) return;
        try {
            view.setRequestedFrameRate(frameRate);
        } catch (Throwable ignored) {}
    }

    private void setSearchAnimationPerformanceMode(boolean active) {
        float rate = active ? nativeRefreshRate : View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT;
        int layer = active ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        applyViewFrameRate(searchOverlay, rate);
        applyViewFrameRate(searchBarRow, rate);
        applyViewFrameRate(searchCancelBtn, rate);
        applyViewFrameRate(searchBackdrop, rate);
        searchBackdrop.setLayerType(layer, null);
        searchCancelBtn.setLayerType(layer, null);
        searchChipsRow.setLayerType(layer, null);
        searchListView.setLayerType(layer, null);
        homeListView.setLayerType(layer, null);
    }

    private void ensureCancelSlotWidth() {
        if (cancelSlotWidth > 0) return;
        int measured = searchCancelBtn.getWidth();
        if (measured <= 0) {
            searchCancelBtn.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            measured = searchCancelBtn.getMeasuredWidth();
        }
        cancelSlotWidth = measured + dp(8);
    }

    private void applySearchTransitionProgress(float t) {
        // Pure GPU properties + zero-layout drawable inset -> zero requestLayout() per frame!
        searchBarRow.setTranslationY(savedSearchDeltaY * (1f - t));

        // Search pill smoothly narrows while Cancel button glides in from the right edge
        ensureCancelSlotWidth();
        searchBarDrawable.setRightInset(cancelSlotWidth * t);
        searchCancelBtn.setTranslationX(cancelSlotWidth * (1f - t));
        searchCancelBtn.setAlpha(t);

        // Backdrop and home list crossfade smoothly
        searchBackdrop.setAlpha(t);
        homeListView.setAlpha(1f - 0.90f * t);

        // Staggered content fade (only visible after bar has cleared the list area -> zero overlap!)
        float contentAlpha = Math.max(0f, Math.min(1f, (t - 0.55f) / 0.45f));
        searchChipsRow.setAlpha(contentAlpha);
        searchListView.setAlpha(contentAlpha);
        searchEmptyView.setAlpha(contentAlpha);
    }

    private void openSearchOverlay() {
        if (searchOverlayOpen || animatingSearch) return;
        searchOverlayOpen = true;
        animatingSearch = true;

        int[] loc = new int[2];
        homeSearchTrigger.getLocationInWindow(loc);
        float startY = loc[1];
        float targetY = sysTopInset + dp(12);
        savedSearchDeltaY = Math.max(0f, startY - targetY);

        searchQuery = "";
        searchInput.setText("");
        rebuildSearchList();

        ensureCancelSlotWidth();
        // Reserve right text space once before animation starts so text never collides with Cancel
        searchInput.setPadding(0, dp(10), cancelSlotWidth + dp(4), dp(10));

        homeSearchTrigger.setVisibility(View.INVISIBLE);
        searchOverlay.setVisibility(View.VISIBLE);
        setSearchAnimationPerformanceMode(true);
        applySearchTransitionProgress(0f);

        if (searchAnimator != null) searchAnimator.cancel();
        searchAnimator = ValueAnimator.ofFloat(0f, 1f);
        searchAnimator.setDuration(SEARCH_ANIM_DURATION_MS);
        searchAnimator.setInterpolator(new LinearInterpolator());
        searchAnimator.addUpdateListener(a -> applySearchTransitionProgress((float) a.getAnimatedValue()));
        searchAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                animatingSearch = false;
                setSearchAnimationPerformanceMode(false);
                applyAllInsets();
                applySearchTransitionProgress(1f);
                searchInput.requestFocus();
                showKeyboard(searchInput);
            }
        });
        searchAnimator.start();
    }

    private void closeSearchOverlay() {
        if (!searchOverlayOpen || animatingSearch) return;
        animatingSearch = true;

        searchInput.clearFocus();
        hideKeyboard();
        setSearchAnimationPerformanceMode(true);

        if (searchAnimator != null) searchAnimator.cancel();
        searchAnimator = ValueAnimator.ofFloat(1f, 0f);
        searchAnimator.setDuration(SEARCH_ANIM_DURATION_MS);
        searchAnimator.setInterpolator(new LinearInterpolator());
        searchAnimator.addUpdateListener(a -> applySearchTransitionProgress((float) a.getAnimatedValue()));
        searchAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                applySearchTransitionProgress(0f);
                setSearchAnimationPerformanceMode(false);
                homeSearchTrigger.setVisibility(View.VISIBLE);
                homeListView.setAlpha(1f);
                searchOverlay.setVisibility(View.GONE);
                searchOverlayOpen = false;
                animatingSearch = false;
                applyAllInsets();
                searchQuery = "";
                searchInput.setText("");
                rebuildHomeList();
            }
        });
        searchAnimator.start();
    }

    private void showKeyboard(View target) {
        target.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    // ==================== Permissions ====================

    private boolean isMiuiAppListPermissionDeclaredOnDevice() {
        try {
            getPackageManager().getPermissionInfo(PERM_GET_INSTALLED_APPS, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean hasAppListPermission() {
        if (!isMiuiAppListPermissionDeclaredOnDevice()) {
            return true;
        }
        return checkSelfPermission(PERM_GET_INSTALLED_APPS) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensureAppListPermissionAndLoad(boolean allowAutoPrompt) {
        boolean granted = hasAppListPermission();
        lastPermGranted = granted;
        updatePermissionBanner(granted);
        if (!granted && allowAutoPrompt && !requestedPermOnce) {
            requestedPermOnce = true;
            requestPermissions(new String[]{PERM_GET_INSTALLED_APPS}, REQ_GET_INSTALLED_APPS);
            return;
        }
        loadInstalledApps();
    }

    private void requestOrOpenPermissionSettings() {
        if (shouldShowRequestPermissionRationale(PERM_GET_INSTALLED_APPS) || !requestedPermOnce) {
            requestedPermOnce = true;
            requestPermissions(new String[]{PERM_GET_INSTALLED_APPS}, REQ_GET_INSTALLED_APPS);
        } else {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(intent);
            } catch (Throwable ignored) {
                requestPermissions(new String[]{PERM_GET_INSTALLED_APPS}, REQ_GET_INSTALLED_APPS);
            }
        }
    }

    private void updatePermissionBanner(boolean granted) {
        if (permCardView != null) {
            permCardView.setVisibility(granted ? View.GONE : View.VISIBLE);
        }
    }

    private void configureEdgeToEdge() {
        getWindow().setDecorFitsSystemWindows(false);
        boolean isNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        View decor = getWindow().getDecorView();
        decor.post(() -> {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(isNight ? 0 : mask, mask);
            }
        });
    }

    // ==================== Home Full-Page Header ====================

    private View buildHomeHeaderView() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(0, 0, 0, dp(4));

        // 1. Hero Liquid Glass card
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setBackground(new LiquidGlassDrawable(this, 24f, true, false));
        heroCard.setPadding(dp(20), dp(18), dp(20), dp(18));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        logoLp.rightMargin = dp(14);
        titleRow.addView(logo, logoLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView appTitle = new TextView(this);
        appTitle.setText(R.string.app_name);
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20.5f);
        appTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        appTitle.setTextColor(getColor(R.color.text_primary));
        titleCol.addView(appTitle);

        TextView appSub = new TextView(this);
        appSub.setText(R.string.app_subtitle);
        appSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        appSub.setTextColor(getColor(R.color.text_secondary));
        titleCol.addView(appSub, matchWrap(dp(2)));

        titleRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView statusPill = new TextView(this);
        statusPill.setText(xposedActive ? R.string.status_active_title : R.string.status_inactive_title);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setTextColor(getColor(xposedActive
                ? R.color.status_active_text : R.color.status_inactive_text));
        statusPill.setBackgroundResource(xposedActive
                ? R.drawable.bg_status_pill_active : R.drawable.bg_status_pill_inactive);
        statusPill.setPadding(dp(11), dp(4.5f), dp(11), dp(4.5f));
        titleRow.addView(statusPill);

        heroCard.addView(titleRow);

        TextView statusDesc = new TextView(this);
        statusDesc.setText(xposedActive ? R.string.status_active_desc : R.string.status_inactive_desc);
        statusDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusDesc.setLineSpacing(dp(2), 1f);
        statusDesc.setTextColor(getColor(R.color.text_secondary));
        heroCard.addView(statusDesc, matchWrap(dp(10)));

        header.addView(heroCard, matchWrap(0));

        // 2. Core control section
        header.addView(buildSectionLabel(getString(R.string.section_core)), matchWrap(dp(18)));

        LinearLayout coreCard = new LinearLayout(this);
        coreCard.setOrientation(LinearLayout.VERTICAL);
        coreCard.setBackground(new LiquidGlassDrawable(this, 22f, false, false));

        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_enable_title),
                getString(R.string.pref_enable_desc),
                Prefs.isEnabled(prefs),
                checked -> Prefs.setEnabled(this, prefs, checked)));

        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.glass_card_inner_divider));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
        divLp.leftMargin = dp(18);
        divLp.rightMargin = dp(18);
        coreCard.addView(divider, divLp);

        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_all_sensor_title),
                getString(R.string.pref_all_sensor_desc),
                Prefs.isIncludeAllSensor(prefs),
                checked -> Prefs.setIncludeAllSensor(this, prefs, checked)));

        header.addView(coreCard, matchWrap(dp(8)));

        // 3. Blacklist section
        header.addView(buildSectionLabel(getString(R.string.section_blacklist)), matchWrap(dp(18)));

        TextView blDesc = new TextView(this);
        blDesc.setText(R.string.section_blacklist_desc);
        blDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        blDesc.setTextColor(getColor(R.color.text_secondary));
        blDesc.setPadding(dp(4), dp(4), dp(4), dp(10));
        header.addView(blDesc, matchWrap(0));

        permCardView = buildPermissionBanner();
        permCardView.setVisibility(View.GONE);
        LinearLayout.LayoutParams permLp = matchWrap(0);
        permLp.bottomMargin = dp(10);
        header.addView(permCardView, permLp);

        // Read-only glass search trigger bar (no EditText inside ListView!)
        homeSearchTrigger = new LinearLayout(this);
        homeSearchTrigger.setOrientation(LinearLayout.HORIZONTAL);
        homeSearchTrigger.setGravity(Gravity.CENTER_VERTICAL);
        homeSearchTrigger.setBackground(makeGlassTriggerDrawable());
        homeSearchTrigger.setPadding(dp(14), dp(12), dp(14), dp(12));
        homeSearchTrigger.setClickable(true);
        homeSearchTrigger.setOnClickListener(v -> openSearchOverlay());

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        siLp.rightMargin = dp(10);
        homeSearchTrigger.addView(searchIcon, siLp);

        TextView fakeHint = new TextView(this);
        fakeHint.setText(R.string.search_hint);
        fakeHint.setTextColor(getColor(R.color.text_tertiary));
        fakeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        homeSearchTrigger.addView(fakeHint, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        header.addView(homeSearchTrigger, matchWrap(0));

        // Chips row on Home
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowLp = matchWrap(dp(10));
        chipRowLp.bottomMargin = dp(10);

        homeCountChipView = makeCountChip();
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ccLp.rightMargin = dp(8);
        chipRow.addView(homeCountChipView, ccLp);

        homeShowSystemChipView = makeShowSystemChip();
        chipRow.addView(homeShowSystemChipView);

        header.addView(chipRow, chipRowLp);

        homeEmptyOrLoadingView = new TextView(this);
        homeEmptyOrLoadingView.setText(R.string.loading_apps);
        homeEmptyOrLoadingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        homeEmptyOrLoadingView.setTextColor(getColor(R.color.text_tertiary));
        homeEmptyOrLoadingView.setGravity(Gravity.CENTER);
        homeEmptyOrLoadingView.setPadding(dp(16), dp(24), dp(16), dp(24));
        header.addView(homeEmptyOrLoadingView, matchWrap(0));

        return header;
    }

    // ==================== Search Overlay Layer ====================

    private FrameLayout buildSearchOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setClickable(true);
        overlay.setFocusable(true);

        // Translucent frosted backdrop matching ambient glass theme
        searchBackdrop = new AmbientGlassBackgroundView(this);
        overlay.addView(searchBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        searchColumn = new LinearLayout(this);
        searchColumn.setOrientation(LinearLayout.VERTICAL);

        // 1. Search bar + cancel button in fixed FrameLayout (zero requestLayout during animation!)
        searchBarRow = new FrameLayout(this);
        searchBarRow.setClipChildren(true);
        searchBarRow.setClipToPadding(true);

        searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBarDrawable = new LiquidGlassDrawable(this, 16f, true, true);
        searchBar.setBackground(searchBarDrawable);
        searchBar.setPadding(dp(14), dp(2), dp(12), dp(2));
        searchBar.setOnClickListener(v -> {
            searchInput.requestFocus();
            showKeyboard(searchInput);
        });

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_search);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        siLp.rightMargin = dp(10);
        searchBar.addView(icon, siLp);

        searchInput = new EditText(this);
        searchInput.setHint(R.string.search_hint);
        searchInput.setHintTextColor(getColor(R.color.text_tertiary));
        searchInput.setTextColor(getColor(R.color.text_primary));
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setFocusable(true);
        searchInput.setFocusableInTouchMode(true);
        searchInput.setCursorVisible(true);
        searchInput.setBackground(null);
        searchInput.setPadding(0, dp(10), 0, dp(10));
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard();
                return true;
            }
            return false;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                rebuildSearchList();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        searchBar.addView(searchInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchBarRow.addView(searchBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        searchCancelBtn = new TextView(this);
        searchCancelBtn.setText(R.string.search_cancel);
        searchCancelBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchCancelBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        searchCancelBtn.setTextColor(getColor(R.color.accent_blue));
        searchCancelBtn.setBackground(makeChipDrawable(false));
        searchCancelBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        searchCancelBtn.setOnClickListener(v -> closeSearchOverlay());
        FrameLayout.LayoutParams cancelLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        searchBarRow.addView(searchCancelBtn, cancelLp);

        searchColumn.addView(searchBarRow, matchWrap(0));

        // 2. Chips row inside search overlay
        searchChipsRow = new LinearLayout(this);
        searchChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        searchChipsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams scLp = matchWrap(dp(10));
        scLp.bottomMargin = dp(8);

        searchCountChipView = makeCountChip();
        LinearLayout.LayoutParams sccLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sccLp.rightMargin = dp(8);
        searchChipsRow.addView(searchCountChipView, sccLp);

        searchShowSystemChipView = makeShowSystemChip();
        searchChipsRow.addView(searchShowSystemChipView);
        searchColumn.addView(searchChipsRow, scLp);

        // 3. Empty hint inside search overlay
        searchEmptyView = new TextView(this);
        searchEmptyView.setText(R.string.empty_apps);
        searchEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchEmptyView.setTextColor(getColor(R.color.text_tertiary));
        searchEmptyView.setGravity(Gravity.CENTER);
        searchEmptyView.setPadding(dp(16), dp(36), dp(16), dp(24));
        searchEmptyView.setVisibility(View.GONE);
        searchColumn.addView(searchEmptyView, matchWrap(0));

        // 4. Dedicated search results ListView (never steals EditText focus)
        searchListView = new ListView(this);
        searchListView.setDivider(null);
        searchListView.setDividerHeight(dp(8));
        searchListView.setSelector(android.R.color.transparent);
        searchListView.setClipToPadding(false);
        searchListView.setPadding(0, 0, 0, dp(16));
        searchListView.setVerticalScrollBarEnabled(false);
        searchListView.setFocusable(false);
        searchListView.setFocusableInTouchMode(false);
        searchListView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        searchListView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
                    hideKeyboard();
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {}
        });

        searchAdapter = new AppListAdapter(searchApps, true);
        searchListView.setAdapter(searchAdapter);
        applyViewFrameRate(searchListView, View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        searchColumn.addView(searchListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay.addView(searchColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        updateCountChips();
        updateShowSystemChips();
        return overlay;
    }

    // ==================== Shared UI Helpers ====================

    private TextView makeCountChip() {
        TextView tv = new TextView(this);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(getColor(R.color.accent_blue));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        tv.setBackground(makeChipDrawable(true));
        return tv;
    }

    private TextView makeShowSystemChip() {
        TextView tv = new TextView(this);
        tv.setText(R.string.chip_show_system);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        tv.setOnClickListener(v -> {
            showSystemApps = !showSystemApps;
            updateShowSystemChips();
            rebuildHomeList();
            if (searchOverlayOpen) {
                rebuildSearchList();
            }
        });
        return tv;
    }

    private void updateShowSystemChips() {
        for (TextView tv : new TextView[]{homeShowSystemChipView, searchShowSystemChipView}) {
            if (tv == null) continue;
            tv.setBackground(makeChipDrawable(showSystemApps));
            tv.setTextColor(getColor(showSystemApps
                    ? R.color.accent_blue : R.color.text_secondary));
        }
    }

    private void updateCountChips() {
        String text = getString(R.string.chip_blacklist_count, blacklist.size());
        if (homeCountChipView != null) homeCountChipView.setText(text);
        if (searchCountChipView != null) searchCountChipView.setText(text);
    }

    private LinearLayout buildPermissionBanner() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(new LiquidGlassDrawable(this, 18f, true, true));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.perm_applist_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setTextColor(getColor(R.color.text_primary));
        col.addView(title);

        TextView desc = new TextView(this);
        desc.setText(R.string.perm_applist_desc);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        desc.setLineSpacing(dp(1.5f), 1f);
        desc.setTextColor(getColor(R.color.text_secondary));
        col.addView(desc, matchWrap(dp(2)));

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(10);
        card.addView(col, colLp);

        TextView btn = new TextView(this);
        btn.setText(R.string.perm_applist_btn);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setTextColor(getColor(R.color.accent_blue));
        btn.setBackground(makeChipDrawable(true));
        btn.setPadding(dp(12), dp(7), dp(12), dp(7));
        btn.setOnClickListener(v -> requestOrOpenPermissionSettings());
        card.addView(btn);

        return card;
    }

    private View buildFooterView() {
        String ver = "1.0.0";
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi.versionName != null) ver = pi.versionName;
        } catch (Throwable ignored) {}

        TextView footer = new TextView(this);
        footer.setText(getString(R.string.version_footer, ver));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        footer.setTextColor(getColor(R.color.text_tertiary));
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(20), 0, dp(8));
        return footer;
    }

    private TextView buildSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setTextColor(getColor(R.color.accent_blue));
        tv.setPadding(dp(6), 0, dp(6), 0);
        return tv;
    }

    private interface OnToggleListener {
        void onToggled(boolean checked);
    }

    private View buildSwitchRow(String title, String desc, boolean initialValue, OnToggleListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(18), dp(15), dp(14), dp(15));
        row.setBackground(makeRippleDrawable(dp(22)));
        row.setClickable(true);
        row.setFocusable(false);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(getColor(R.color.text_primary));
        textCol.addView(titleView);

        TextView descView = new TextView(this);
        descView.setText(desc);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        descView.setLineSpacing(dp(2), 1f);
        descView.setTextColor(getColor(R.color.text_secondary));
        textCol.addView(descView, matchWrap(dp(4)));

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(10);
        row.addView(textCol, colLp);

        GlassSwitchView toggle = new GlassSwitchView(this);
        toggle.setChecked(initialValue, false);
        toggle.setOnCheckedChangeListener((v, isChecked) -> listener.onToggled(isChecked));
        row.addView(toggle);

        row.setOnClickListener(v -> toggle.toggleWithLiquidGlass());
        return row;
    }

    private Drawable makeChipDrawable(boolean selected) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(999));
        gd.setColor(getColor(selected ? R.color.glass_chip_checked_fill : R.color.glass_chip_fill));
        gd.setStroke(dp(1), getColor(selected ? R.color.glass_chip_checked_stroke : R.color.glass_chip_stroke));
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), gd, null);
    }

    private Drawable makeGlassTriggerDrawable() {
        Drawable glass = new LiquidGlassDrawable(this, 16f, false, false);
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), glass, null);
    }

    private Drawable makeGlassRowDrawable(boolean excluded) {
        Drawable glass = new LiquidGlassDrawable(this, 18f, excluded, excluded);
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), glass, null);
    }

    private Drawable makeRippleDrawable(int radiusPx) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(radiusPx);
        mask.setColor(0xFFFFFFFF);
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), null, mask);
    }

    // ==================== App Loading & Filtering ====================

    private void loadInstalledApps() {
        ioExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            List<AppEntry> loaded = new ArrayList<>(installed.size());
            String selfPkg = getPackageName();
            for (ApplicationInfo ai : installed) {
                if (selfPkg.equals(ai.packageName)) continue;
                if (ai.isResourceOverlay() && !blacklist.contains(ai.packageName)) {
                    continue;
                }
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null && cs.length() > 0 ? cs.toString() : ai.packageName;
                loaded.add(new AppEntry(ai.packageName, label, isSys));
            }
            mainHandler.post(() -> {
                allApps.clear();
                allApps.addAll(loaded);
                appsLoaded = true;
                if (loaded.size() <= 1 && isMiuiAppListPermissionDeclaredOnDevice()) {
                    updatePermissionBanner(false);
                } else {
                    updatePermissionBanner(hasAppListPermission());
                }
                rebuildHomeList();
                if (searchOverlayOpen) {
                    rebuildSearchList();
                }
            });
        });
    }

    private void populateFiltered(List<AppEntry> target, String query) {
        target.clear();
        for (AppEntry entry : allApps) {
            boolean isExcluded = blacklist.contains(entry.packageName);
            if (!showSystemApps && entry.isSystem && !isExcluded) {
                continue;
            }
            if (!query.isEmpty()
                    && !entry.labelLower.contains(query)
                    && !entry.pkgLower.contains(query)) {
                continue;
            }
            target.add(entry);
        }

        Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(target, (a, b) -> {
            boolean ba = blacklist.contains(a.packageName);
            boolean bb = blacklist.contains(b.packageName);
            if (ba != bb) return ba ? -1 : 1;
            int cmp = collator.compare(a.label, b.label);
            if (cmp != 0) return cmp;
            return a.packageName.compareTo(b.packageName);
        });
    }

    private void rebuildHomeList() {
        if (!appsLoaded) return;
        populateFiltered(homeApps, "");
        if (homeApps.isEmpty()) {
            homeEmptyOrLoadingView.setText(R.string.empty_apps);
            homeEmptyOrLoadingView.setVisibility(View.VISIBLE);
        } else {
            homeEmptyOrLoadingView.setVisibility(View.GONE);
        }
        homeAdapter.notifyDataSetChanged();
    }

    private void rebuildSearchList() {
        if (!appsLoaded) return;
        populateFiltered(searchApps, searchQuery);
        searchEmptyView.setVisibility(searchApps.isEmpty() ? View.VISIBLE : View.GONE);
        searchAdapter.notifyDataSetChanged();
    }

    private LinearLayout.LayoutParams matchWrap(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private int dp(float value) {
        return Math.round(value * density);
    }

    // ==================== Reusable App List Adapter ====================

    private final class AppListAdapter extends BaseAdapter {
        private final List<AppEntry> data;
        private final boolean isSearchList;

        AppListAdapter(List<AppEntry> data, boolean isSearchList) {
            this.data = data;
            this.isSearchList = isSearchList;
        }

        private final class ViewHolder {
            final LinearLayout container;
            final ImageView icon;
            final TextView name;
            final TextView pkg;
            final TextView badge;
            final GlassSwitchView toggle;
            String boundPkg;

            ViewHolder(LinearLayout container, ImageView icon, TextView name,
                       TextView pkg, TextView badge, GlassSwitchView toggle) {
                this.container = container;
                this.icon = icon;
                this.name = name;
                this.pkg = pkg;
                this.badge = badge;
                this.toggle = toggle;
            }
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public AppEntry getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return data.get(position).packageName.hashCode();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder vh;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(10), dp(10), dp(10));

                ImageView icon = new ImageView(MainActivity.this);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
                iconLp.rightMargin = dp(12);
                row.addView(icon, iconLp);

                LinearLayout infoCol = new LinearLayout(MainActivity.this);
                infoCol.setOrientation(LinearLayout.VERTICAL);

                LinearLayout nameRow = new LinearLayout(MainActivity.this);
                nameRow.setOrientation(LinearLayout.HORIZONTAL);
                nameRow.setGravity(Gravity.CENTER_VERTICAL);

                TextView name = new TextView(MainActivity.this);
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                name.setTextColor(getColor(R.color.text_primary));
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                nameRow.addView(name, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView badge = new TextView(MainActivity.this);
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                badge.setTextColor(getColor(R.color.accent_blue));
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(999));
                bg.setColor(getColor(R.color.accent_blue_soft));
                badge.setBackground(bg);
                LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                badgeLp.leftMargin = dp(6);
                nameRow.addView(badge, badgeLp);

                infoCol.addView(nameRow);

                TextView pkg = new TextView(MainActivity.this);
                pkg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                pkg.setTextColor(getColor(R.color.text_tertiary));
                pkg.setSingleLine(true);
                pkg.setEllipsize(TextUtils.TruncateAt.END);
                infoCol.addView(pkg, matchWrap(dp(2)));

                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                colLp.rightMargin = dp(6);
                row.addView(infoCol, colLp);

                GlassSwitchView toggle = new GlassSwitchView(MainActivity.this);
                row.addView(toggle);

                vh = new ViewHolder(row, icon, name, pkg, badge, toggle);
                row.setTag(vh);
                convertView = row;
            } else {
                vh = (ViewHolder) convertView.getTag();
            }

            AppEntry entry = data.get(position);
            boolean excluded = blacklist.contains(entry.packageName);
            vh.boundPkg = entry.packageName;
            vh.name.setText(entry.label);
            vh.pkg.setText(entry.packageName);
            vh.container.setBackground(makeGlassRowDrawable(excluded));
            vh.toggle.setOnCheckedChangeListener(null);
            vh.toggle.setChecked(excluded, false);

            if (excluded) {
                vh.badge.setText(R.string.badge_excluded);
                vh.badge.setVisibility(View.VISIBLE);
            } else if (entry.isSystem) {
                vh.badge.setText(R.string.badge_system);
                vh.badge.setVisibility(View.VISIBLE);
            } else {
                vh.badge.setVisibility(View.GONE);
            }

            Drawable cached = iconCache.get(entry.packageName);
            if (cached != null) {
                vh.icon.setImageDrawable(cached);
            } else {
                vh.icon.setImageDrawable(null);
                final String targetPkg = entry.packageName;
                ioExecutor.execute(() -> {
                    Drawable loaded = null;
                    try {
                        loaded = getPackageManager().getApplicationIcon(targetPkg);
                    } catch (Throwable ignored) {}
                    if (loaded != null) {
                        iconCache.put(targetPkg, loaded);
                        final Drawable finalDrawable = loaded;
                        mainHandler.post(() -> {
                            if (targetPkg.equals(vh.boundPkg)) {
                                vh.icon.setImageDrawable(finalDrawable);
                            }
                        });
                    }
                });
            }

            GlassSwitchView.OnCheckedChangeListener onToggle = (sw, nowExcluded) -> {
                if (nowExcluded) {
                    blacklist.add(entry.packageName);
                } else {
                    blacklist.remove(entry.packageName);
                }
                Prefs.setBlacklist(MainActivity.this, prefs, blacklist);
                vh.container.setBackground(makeGlassRowDrawable(nowExcluded));
                updateCountChips();
                mainHandler.postDelayed(() -> {
                    if (isSearchList) {
                        rebuildSearchList();
                    } else {
                        rebuildHomeList();
                    }
                }, 300L);
            };
            vh.toggle.setOnCheckedChangeListener(onToggle);
            vh.container.setOnClickListener(v -> vh.toggle.toggleWithLiquidGlass());

            return convertView;
        }
    }
}
