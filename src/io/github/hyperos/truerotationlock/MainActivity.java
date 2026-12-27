package io.github.hyperos.truerotationlock;

import android.app.Activity;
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
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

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

    private SharedPreferences prefs;
    private boolean xposedActive;
    private final Set<String> blacklist = new HashSet<>();
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> filteredApps = new ArrayList<>();

    private boolean showSystemApps = false;
    private boolean appsLoaded = false;
    private String searchQuery = "";

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Drawable> iconCache = new LruCache<>(120);

    private AppListAdapter adapter;
    private TextView countChipView;
    private TextView showSystemChipView;
    private TextView emptyOrLoadingView;
    private ListView listView;
    private float density;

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

        // Ambient glass blurred mesh background
        AmbientGlassBackgroundView bgView = new AmbientGlassBackgroundView(this);
        root.addView(bgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Main smooth scrollable ListView with header & footer
        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(8));
        listView.setSelector(android.R.color.transparent);
        listView.setClipToPadding(false);
        listView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        listView.setVerticalScrollBarEnabled(false);

        listView.addHeaderView(buildHeaderView(), null, false);
        listView.addFooterView(buildFooterView(), null, false);

        adapter = new AppListAdapter();
        listView.setAdapter(adapter);

        root.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int side = dp(16);
            listView.setPadding(side, sys.top + dp(12), side, sys.bottom + dp(24));
            return insets;
        });

        loadInstalledApps();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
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

    private View buildHeaderView() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(0, 0, 0, dp(4));

        // 1. Hero glass card (app icon + title + activation badge)
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setBackgroundResource(R.drawable.bg_glass_card_elevated);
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
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        appTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        appTitle.setTextColor(getColor(R.color.text_primary));
        titleCol.addView(appTitle);

        TextView appSub = new TextView(this);
        appSub.setText(R.string.app_subtitle);
        appSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        appSub.setTextColor(getColor(R.color.text_secondary));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        titleCol.addView(appSub, subLp);

        titleRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroCard.addView(titleRow);

        // Status pill + desc
        LinearLayout statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams statusBoxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusBoxLp.topMargin = dp(14);

        TextView statusPill = new TextView(this);
        statusPill.setText(xposedActive ? R.string.status_active_title : R.string.status_inactive_title);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setTextColor(getColor(xposedActive
                ? R.color.status_active_text : R.color.status_inactive_text));
        statusPill.setBackgroundResource(xposedActive
                ? R.drawable.bg_status_pill_active : R.drawable.bg_status_pill_inactive);
        statusPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        statusBox.addView(statusPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView statusDesc = new TextView(this);
        statusDesc.setText(xposedActive ? R.string.status_active_desc : R.string.status_inactive_desc);
        statusDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusDesc.setLineSpacing(dp(2), 1f);
        statusDesc.setTextColor(getColor(R.color.text_secondary));
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sdLp.topMargin = dp(8);
        statusBox.addView(statusDesc, sdLp);

        heroCard.addView(statusBox, statusBoxLp);
        header.addView(heroCard, matchWrap(0));

        // 2. Core control section label
        header.addView(buildSectionLabel(getString(R.string.section_core)), matchWrap(dp(18)));

        // Core glass card
        LinearLayout coreCard = new LinearLayout(this);
        coreCard.setOrientation(LinearLayout.VERTICAL);
        coreCard.setBackgroundResource(R.drawable.bg_glass_card);

        // Switch 1: Master enable
        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_enable_title),
                getString(R.string.pref_enable_desc),
                Prefs.isEnabled(prefs),
                checked -> Prefs.setEnabled(prefs, checked)));

        // Subtle inner divider
        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.glass_card_inner_divider));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
        divLp.leftMargin = dp(18);
        divLp.rightMargin = dp(18);
        coreCard.addView(divider, divLp);

        // Switch 2: Include all-sensor / portrait-sensor apps
        coreCard.addView(buildSwitchRow(
                getString(R.string.pref_all_sensor_title),
                getString(R.string.pref_all_sensor_desc),
                Prefs.isIncludeAllSensor(prefs),
                checked -> Prefs.setIncludeAllSensor(prefs, checked)));

        header.addView(coreCard, matchWrap(dp(8)));

        // 3. Blacklist section header + description
        header.addView(buildSectionLabel(getString(R.string.section_blacklist)), matchWrap(dp(18)));

        TextView blDesc = new TextView(this);
        blDesc.setText(R.string.section_blacklist_desc);
        blDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        blDesc.setLineSpacing(dp(2), 1f);
        blDesc.setTextColor(getColor(R.color.text_secondary));
        blDesc.setPadding(dp(4), dp(4), dp(4), dp(10));
        header.addView(blDesc, matchWrap(0));

        // Glass search + filter bar
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackgroundResource(R.drawable.bg_glass_search);
        searchBar.setPadding(dp(14), dp(4), dp(14), dp(4));

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        siLp.rightMargin = dp(10);
        searchBar.addView(searchIcon, siLp);

        EditText searchInput = new EditText(this);
        searchInput.setHint(R.string.search_hint);
        searchInput.setHintTextColor(getColor(R.color.text_tertiary));
        searchInput.setTextColor(getColor(R.color.text_primary));
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        searchInput.setSingleLine(true);
        searchInput.setBackground(null);
        searchInput.setPadding(0, dp(10), 0, dp(10));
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

        header.addView(searchBar, matchWrap(0));

        // Chips row: Excluded count + Show system apps toggle
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowLp = matchWrap(dp(10));
        chipRowLp.bottomMargin = dp(10);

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

        header.addView(chipRow, chipRowLp);
        updateCountChip();

        // Loading / Empty status hint
        emptyOrLoadingView = new TextView(this);
        emptyOrLoadingView.setText(R.string.loading_apps);
        emptyOrLoadingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        emptyOrLoadingView.setTextColor(getColor(R.color.text_tertiary));
        emptyOrLoadingView.setGravity(Gravity.CENTER);
        emptyOrLoadingView.setPadding(dp(16), dp(24), dp(16), dp(24));
        header.addView(emptyOrLoadingView, matchWrap(0));

        return header;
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
        row.setPadding(dp(18), dp(16), dp(18), dp(16));
        row.setBackground(makeRippleDrawable(dp(22)));
        row.setClickable(true);
        row.setFocusable(true);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(getColor(R.color.text_primary));
        textCol.addView(titleView);

        TextView descView = new TextView(this);
        descView.setText(desc);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        descView.setLineSpacing(dp(2), 1f);
        descView.setTextColor(getColor(R.color.text_secondary));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(4);
        textCol.addView(descView, dlp);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.rightMargin = dp(14);
        row.addView(textCol, colLp);

        GlassSwitchView toggle = new GlassSwitchView(this);
        toggle.setChecked(initialValue, false);
        row.addView(toggle);

        row.setOnClickListener(v -> {
            boolean next = !toggle.isChecked();
            toggle.setChecked(next, true);
            listener.onToggled(next);
        });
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
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(18));
        gd.setColor(getColor(excluded ? R.color.glass_card_elevated_fill : R.color.glass_card_fill));
        gd.setStroke(dp(1), getColor(excluded ? R.color.glass_chip_checked_stroke : R.color.glass_card_stroke));
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ripple_color)), gd, null);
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
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES);
            List<AppEntry> loaded = new ArrayList<>(installed.size());
            String selfPkg = getPackageName();
            for (ApplicationInfo ai : installed) {
                if (selfPkg.equals(ai.packageName)) continue;
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                // Skip pure overlay/non-launchable system clutter unless it has a launcher or is user app
                if (isSys && pm.getLaunchIntentForPackage(ai.packageName) == null
                        && !blacklist.contains(ai.packageName)) {
                    continue;
                }
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null && cs.length() > 0 ? cs.toString() : ai.packageName;
                loaded.add(new AppEntry(ai.packageName, label, isSys));
            }
            mainHandler.post(() -> {
                allApps.clear();
                allApps.addAll(loaded);
                appsLoaded = true;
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

    private int dp(int value) {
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
                row.setPadding(dp(14), dp(12), dp(14), dp(12));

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
                LinearLayout.LayoutParams pkgLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pkgLp.topMargin = dp(2);
                infoCol.addView(pkg, pkgLp);

                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                colLp.rightMargin = dp(10);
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

            vh.container.setOnClickListener(v -> {
                boolean nowExcluded = !blacklist.contains(entry.packageName);
                if (nowExcluded) {
                    blacklist.add(entry.packageName);
                } else {
                    blacklist.remove(entry.packageName);
                }
                Prefs.setBlacklist(prefs, blacklist);
                vh.toggle.setChecked(nowExcluded, true);
                vh.container.setBackground(makeGlassRowDrawable(nowExcluded));
                updateCountChip();
                // Keep UI responsive, re-sort gently after switch animation finishes
                mainHandler.postDelayed(MainActivity.this::rebuildFilteredList, 220L);
            });

            return convertView;
        }
    }
}
