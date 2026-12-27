package io.github.hyperos.truerotationlock;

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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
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

    private SharedPreferences prefs;
    private boolean xposedActive;
    private final Set<String> blacklist = new HashSet<>();
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> filteredApps = new ArrayList<>();

    private boolean showSystemApps = false;
    private boolean appsLoaded = false;
    private boolean requestedPermOnce = false;
    private boolean lastPermGranted = false;
    private boolean searchMode = false;
    private String searchQuery = "";

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Drawable> iconCache = new LruCache<>(160);

    private LinearLayout mainColumn;
    private LinearLayout topCardsContainer;
    private LinearLayout permCardView;
    private EditText searchInput;
    private TextView searchCancelBtn;
    private TextView countChipView;
    private TextView showSystemChipView;
    private TextView emptyOrLoadingView;
    private ListView listView;
    private AppListAdapter adapter;
    private float density;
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

        // 2. Main vertical column:
        //    [topCardsContainer] (auto-collapses cleanly when searching)
        //    [search & filter bar] (OUTSIDE ListView -> never loses focus or cursor!)
        //    [ListView weight=1] (pure app list, never steals EditText focus)
        mainColumn = new LinearLayout(this);
        mainColumn.setOrientation(LinearLayout.VERTICAL);

        topCardsContainer = buildTopCardsSection();
        mainColumn.addView(topCardsContainer, matchWrap(0));

        // Permission banner card (shown when MIUI GET_INSTALLED_APPS is denied)
        permCardView = buildPermissionBanner();
        permCardView.setVisibility(View.GONE);
        LinearLayout.LayoutParams permLp = matchWrap(0);
        permLp.bottomMargin = dp(10);
        mainColumn.addView(permCardView, permLp);

        // Search bar + filter chips (strictly outside ListView)
        mainColumn.addView(buildSearchAndFilterSection(), matchWrap(0));

        // Empty / loading indicator
        emptyOrLoadingView = new TextView(this);
        emptyOrLoadingView.setText(R.string.loading_apps);
        emptyOrLoadingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        emptyOrLoadingView.setTextColor(getColor(R.color.text_tertiary));
        emptyOrLoadingView.setGravity(Gravity.CENTER);
        emptyOrLoadingView.setPadding(dp(16), dp(28), dp(16), dp(28));
        mainColumn.addView(emptyOrLoadingView, matchWrap(0));

        // App ListView (independent focus, smooth 120Hz scrolling)
        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(8));
        listView.setSelector(android.R.color.transparent);
        listView.setClipToPadding(false);
        listView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        listView.setVerticalScrollBarEnabled(false);
        listView.setFocusable(false);
        listView.setFocusableInTouchMode(false);
        listView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        listView.addFooterView(buildFooterView(), null, false);
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
                    hideKeyboard();
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {}
        });

        adapter = new AppListAdapter();
        listView.setAdapter(adapter);
        mainColumn.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(mainColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        // Handle system bars, cutout AND IME keyboard insets properly in Android 17 edge-to-edge
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            int side = dp(16);
            int bottomPad = Math.max(sys.bottom, ime.bottom);
            mainColumn.setPadding(side, sys.top + dp(10), side, bottomPad);
            listView.setPadding(0, 0, 0, dp(16));
            return insets;
        });

        // Register predictive back callback to exit search mode before exiting Activity
        backCallback = () -> {
            if (searchMode) {
                exitSearchMode();
            } else {
                finish();
            }
        };
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);

        ensureAppListPermissionAndLoad(true);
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

    private void enterSearchMode() {
        if (!searchMode) {
            searchMode = true;
            topCardsContainer.setVisibility(View.GONE);
            searchCancelBtn.setVisibility(View.VISIBLE);
        }
        searchInput.requestFocus();
        showKeyboard(searchInput);
    }

    private void exitSearchMode() {
        searchMode = false;
        searchQuery = "";
        searchInput.setText("");
        searchInput.clearFocus();
        hideKeyboard();
        searchCancelBtn.setVisibility(View.GONE);
        topCardsContainer.setVisibility(View.VISIBLE);
        rebuildFilteredList();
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

    private LinearLayout buildTopCardsSection() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        // 1. Hero Liquid Glass card (compact & crisp)
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setBackground(new LiquidGlassDrawable(this, 22f, true, false));
        heroCard.setPadding(dp(18), dp(14), dp(18), dp(14));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        logoLp.rightMargin = dp(12);
        titleRow.addView(logo, logoLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView appTitle = new TextView(this);
        appTitle.setText(R.string.app_name);
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.5f);
        appTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        appTitle.setTextColor(getColor(R.color.text_primary));
        titleCol.addView(appTitle);

        TextView appSub = new TextView(this);
        appSub.setText(R.string.app_subtitle);
        appSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        appSub.setTextColor(getColor(R.color.text_secondary));
        titleCol.addView(appSub, matchWrap(dp(1)));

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
        statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        titleRow.addView(statusPill);

        heroCard.addView(titleRow);

        TextView statusDesc = new TextView(this);
        statusDesc.setText(xposedActive ? R.string.status_active_desc : R.string.status_inactive_desc);
        statusDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusDesc.setLineSpacing(dp(1), 1f);
        statusDesc.setTextColor(getColor(R.color.text_secondary));
        heroCard.addView(statusDesc, matchWrap(dp(8)));

        box.addView(heroCard, matchWrap(0));

        // 2. Core control section
        box.addView(buildSectionLabel(getString(R.string.section_core)), matchWrap(dp(14)));

        LinearLayout coreCard = new LinearLayout(this);
        coreCard.setOrientation(LinearLayout.VERTICAL);
        coreCard.setBackground(new LiquidGlassDrawable(this, 20f, false, false));

        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_enable_title),
                getString(R.string.pref_enable_desc),
                Prefs.isEnabled(prefs),
                checked -> Prefs.setEnabled(prefs, checked)));

        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.glass_card_inner_divider));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
        divLp.leftMargin = dp(16);
        divLp.rightMargin = dp(16);
        coreCard.addView(divider, divLp);

        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_all_sensor_title),
                getString(R.string.pref_all_sensor_desc),
                Prefs.isIncludeAllSensor(prefs),
                checked -> Prefs.setIncludeAllSensor(prefs, checked)));

        box.addView(coreCard, matchWrap(dp(6)));

        // 3. Blacklist section header + concise description
        box.addView(buildSectionLabel(getString(R.string.section_blacklist)), matchWrap(dp(14)));

        TextView blDesc = new TextView(this);
        blDesc.setText(R.string.section_blacklist_desc);
        blDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        blDesc.setTextColor(getColor(R.color.text_secondary));
        blDesc.setPadding(dp(4), dp(3), dp(4), dp(8));
        box.addView(blDesc, matchWrap(0));

        return box;
    }

    private LinearLayout buildSearchAndFilterSection() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);

        // Search bar row: [Liquid Glass search box] + [Cancel button in search mode]
        LinearLayout searchOuterRow = new LinearLayout(this);
        searchOuterRow.setOrientation(LinearLayout.HORIZONTAL);
        searchOuterRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackground(new LiquidGlassDrawable(this, 16f, true, false));
        searchBar.setPadding(dp(14), dp(2), dp(12), dp(2));
        searchBar.setOnClickListener(v -> enterSearchMode());

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        siLp.rightMargin = dp(10);
        searchBar.addView(searchIcon, siLp);

        searchInput = new EditText(this);
        searchInput.setHint(R.string.search_hint);
        searchInput.setHintTextColor(getColor(R.color.text_tertiary));
        searchInput.setTextColor(getColor(R.color.text_primary));
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setFocusable(true);
        searchInput.setFocusableInTouchMode(true);
        searchInput.setCursorVisible(true);
        searchInput.setBackground(null);
        searchInput.setPadding(0, dp(10), 0, dp(10));
        searchInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                enterSearchMode();
            }
        });
        searchInput.setOnClickListener(v -> enterSearchMode());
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
                rebuildFilteredList();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        searchBar.addView(searchInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchOuterRow.addView(searchBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchCancelBtn = new TextView(this);
        searchCancelBtn.setText(R.string.search_cancel);
        searchCancelBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchCancelBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        searchCancelBtn.setTextColor(getColor(R.color.accent_blue));
        searchCancelBtn.setBackground(makeChipDrawable(false));
        searchCancelBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        searchCancelBtn.setVisibility(View.GONE);
        searchCancelBtn.setOnClickListener(v -> exitSearchMode());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelLp.leftMargin = dp(8);
        searchOuterRow.addView(searchCancelBtn, cancelLp);

        section.addView(searchOuterRow, matchWrap(0));

        // Chips row: Excluded count + Show system apps toggle
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowLp = matchWrap(dp(8));
        chipRowLp.bottomMargin = dp(8);

        countChipView = new TextView(this);
        countChipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        countChipView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        countChipView.setTextColor(getColor(R.color.accent_blue));
        countChipView.setPadding(dp(12), dp(6), dp(12), dp(6));
        countChipView.setBackground(makeChipDrawable(true));
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ccLp.rightMargin = dp(8);
        chipRow.addView(countChipView, ccLp);

        showSystemChipView = new TextView(this);
        showSystemChipView.setText(R.string.chip_show_system);
        showSystemChipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        showSystemChipView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        showSystemChipView.setPadding(dp(12), dp(6), dp(12), dp(6));
        showSystemChipView.setOnClickListener(v -> {
            showSystemApps = !showSystemApps;
            updateShowSystemChipStyle();
            rebuildFilteredList();
        });
        updateShowSystemChipStyle();
        chipRow.addView(showSystemChipView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        section.addView(chipRow, chipRowLp);
        updateCountChip();

        return section;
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
        footer.setPadding(0, dp(16), 0, dp(6));
        return footer;
    }

    private TextView buildSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setTextColor(getColor(R.color.accent_blue));
        tv.setPadding(dp(4), 0, dp(4), 0);
        return tv;
    }

    private interface OnToggleListener {
        void onToggled(boolean checked);
    }

    private View buildSwitchRow(String title, String desc, boolean initialValue, OnToggleListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(12), dp(12));
        row.setBackground(makeRippleDrawable(dp(20)));
        row.setClickable(true);
        row.setFocusable(false);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(getColor(R.color.text_primary));
        textCol.addView(titleView);

        TextView descView = new TextView(this);
        descView.setText(desc);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        descView.setLineSpacing(dp(1.5f), 1f);
        descView.setTextColor(getColor(R.color.text_secondary));
        textCol.addView(descView, matchWrap(dp(3)));

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(8);
        row.addView(textCol, colLp);

        GlassSwitchView toggle = new GlassSwitchView(this);
        toggle.setChecked(initialValue, false);
        toggle.setOnCheckedChangeListener((v, isChecked) -> listener.onToggled(isChecked));
        row.addView(toggle);

        row.setOnClickListener(v -> toggle.toggleWithLiquidGlass());
        return row;
    }

    private void updateShowSystemChipStyle() {
        showSystemChipView.setBackground(makeChipDrawable(showSystemApps));
        showSystemChipView.setTextColor(getColor(showSystemApps
                ? R.color.accent_blue : R.color.text_secondary));
    }

    private void updateCountChip() {
        countChipView.setText(getString(R.string.chip_blacklist_count, blacklist.size()));
    }

    private Drawable makeChipDrawable(boolean selected) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(999));
        gd.setColor(getColor(selected ? R.color.glass_chip_checked_fill : R.color.glass_chip_fill));
        gd.setStroke(dp(1), getColor(selected ? R.color.glass_chip_checked_stroke : R.color.glass_chip_stroke));
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), gd, null);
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

    private void loadInstalledApps() {
        ioExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            List<AppEntry> loaded = new ArrayList<>(installed.size());
            String selfPkg = getPackageName();
            for (ApplicationInfo ai : installed) {
                if (selfPkg.equals(ai.packageName)) continue;
                // Skip pure resource-only RRO overlay packages
                if (ai.isResourceOverlay() && !blacklist.contains(ai.packageName)) {
                    continue;
                }
                // Any preinstalled system app (including updated system apps like Launcher/Gallery/Camera)
                // is properly classified as a system app.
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
                rebuildFilteredList();
            });
        });
    }

    private void rebuildFilteredList() {
        if (!appsLoaded) return;
        filteredApps.clear();
        for (AppEntry entry : allApps) {
            boolean isExcluded = blacklist.contains(entry.packageName);
            if (!showSystemApps && entry.isSystem && !isExcluded) {
                continue;
            }
            if (!searchQuery.isEmpty()
                    && !entry.labelLower.contains(searchQuery)
                    && !entry.pkgLower.contains(searchQuery)) {
                continue;
            }
            filteredApps.add(entry);
        }

        Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(filteredApps, (a, b) -> {
            boolean ba = blacklist.contains(a.packageName);
            boolean bb = blacklist.contains(b.packageName);
            if (ba != bb) return ba ? -1 : 1;
            int cmp = collator.compare(a.label, b.label);
            if (cmp != 0) return cmp;
            return a.packageName.compareTo(b.packageName);
        });

        if (filteredApps.isEmpty()) {
            emptyOrLoadingView.setText(R.string.empty_apps);
            emptyOrLoadingView.setVisibility(View.VISIBLE);
        } else {
            emptyOrLoadingView.setVisibility(View.GONE);
        }
        adapter.notifyDataSetChanged();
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

    private final class AppListAdapter extends BaseAdapter {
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
            return filteredApps.size();
        }

        @Override
        public AppEntry getItem(int position) {
            return filteredApps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return filteredApps.get(position).packageName.hashCode();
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

            AppEntry entry = filteredApps.get(position);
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
                Prefs.setBlacklist(prefs, blacklist);
                vh.container.setBackground(makeGlassRowDrawable(nowExcluded));
                updateCountChip();
                mainHandler.postDelayed(MainActivity.this::rebuildFilteredList, 300L);
            };
            vh.toggle.setOnCheckedChangeListener(onToggle);
            vh.container.setOnClickListener(v -> vh.toggle.toggleWithLiquidGlass());

            return convertView;
        }
    }
}
