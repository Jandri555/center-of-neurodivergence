package com.neurocenter.core;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Theme-aware home screen shared by Agenda and external apps. */
public final class MobileDashboard {
    private MobileDashboard() {}

    public interface Actions {
        void openAgenda();
        void openPdf();
        void openNcapp(NcappManager.InstalledApp app);
        void openNative(AndroidExternalApps.InstalledApp app);
        void pin(String id, String name);
        void install();
        void manage();
        void permissions();
    }

    public static View create(Activity activity, List<NcappManager.InstalledApp> apps,
                              List<AndroidExternalApps.InstalledApp> nativeApps, Actions actions) {
        AndroidThemeManager.Palette palette = AndroidThemeManager.palette(activity);
        int BACK = palette.background();
        int TEXT = palette.foreground();
        int SUBTLE = palette.secondaryText();
        int ACCENT = palette.accent();
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setBackground(AndroidThemeManager.wallpaper(activity));
        LinearLayout page = column(activity);
        page.setPadding(dp(activity, 20), dp(activity, 24), dp(activity, 20), dp(activity, 30));
        scroll.addView(page);

        TextView eyebrow = text(activity, AndroidLang.t(activity, "mobile.a069"), 12, true, ACCENT);
        page.addView(eyebrow);
        TextView title = text(activity, AndroidLang.t(activity, "mobile.a001"), 29, true, TEXT);
        gap(activity, page, 7);
        page.addView(title);
        gap(activity, page, 7);
        page.addView(text(activity, AndroidLang.t(activity, "mobile.a068"),
                15, false, SUBTLE));

        gap(activity, page, 24);
        LinearLayout hero = column(activity);
        hero.setPadding(dp(activity, 18), dp(activity, 17), dp(activity, 18), dp(activity, 17));
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{blend(palette.surface(), palette.accent(), 0.21f),
                        blend(palette.surface(), palette.accent(), 0.11f)});
        background.setCornerRadius(dp(activity, 20));
        hero.setBackground(background);
        hero.addView(text(activity, AndroidLang.t(activity, "mobile.a070"), 12, true, ACCENT));
        gap(activity, hero, 8);
        hero.addView(text(activity, AndroidLang.t(activity, "mobile.a071"), 24, true, TEXT));
        gap(activity, hero, 5);
        hero.addView(text(activity, AndroidLang.t(activity, "mobile.a072"),
                14, false, TEXT));
        gap(activity, hero, 14);
        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        Button openAgenda = button(activity, AndroidLang.t(activity, "mobile.a073"), true);
        openAgenda.setOnClickListener(v -> actions.openAgenda());
        controls.addView(openAgenda, new LinearLayout.LayoutParams(0, dp(activity, 43), 1f));
        gapHorizontal(activity, controls, 8);
        Button pinAgenda = button(activity, AndroidLang.t(activity, "mobile.a074"), false);
        pinAgenda.setContentDescription(AndroidLang.t(activity, "mobile.accessibility.pinAgenda"));
        pinAgenda.setOnClickListener(v -> actions.pin(MobileAppShortcuts.AGENDA_ID, AndroidLang.t(activity, "mobile.a005")));
        controls.addView(pinAgenda, new LinearLayout.LayoutParams(0, dp(activity, 43), 1f));
        hero.addView(controls);
        page.addView(hero, full(activity));

        gap(activity, page, 18);
        page.addView(text(activity, AndroidLang.t(activity, "android.pdf.builtinSection"),
                20, true, TEXT));
        gap(activity, page, 10);
        page.addView(appCard(activity, MobileAppShortcuts.PDF_ID,
                AndroidLang.t(activity, "android.pdf.title"),
                AndroidLang.t(activity, "android.pdf.subtitle"),
                actions::openPdf,
                () -> actions.pin(MobileAppShortcuts.PDF_ID,
                        AndroidLang.t(activity, "android.pdf.title")), true), full(activity));

        gap(activity, page, 26);
        LinearLayout section = row(activity);
        section.addView(text(activity, AndroidLang.t(activity, "mobile.a075"), 20, true, TEXT),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView count = text(activity, String.valueOf(apps.size() + nativeApps.size()), 14, true, ACCENT);
        count.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        section.addView(count);
        page.addView(section);
        gap(activity, page, 8);
        page.addView(text(activity, AndroidLang.t(activity, "mobile.a076"),
                13, false, SUBTLE));
        gap(activity, page, 12);

        if (apps.isEmpty() && nativeApps.isEmpty()) {
            LinearLayout empty = card(activity);
            empty.addView(text(activity, AndroidLang.t(activity, "mobile.a077"), 16, true, TEXT));
            gap(activity, empty, 7);
            empty.addView(text(activity, AndroidLang.t(activity, "mobile.a078"),
                    14, false, SUBTLE));
            page.addView(empty, full(activity));
        } else {
            java.util.ArrayList<View> tiles = new java.util.ArrayList<>();
            for (NcappManager.InstalledApp app : apps) {
                AndroidAppLang catalog = AndroidAppLang.forApp(activity, app);
                String localizedName = catalog.t("app.name", app.name());
                String detail = catalog.t("app.description", AndroidLang.tr(activity, app.version()));
                tiles.add(appCard(activity, app.id(), localizedName, detail,
                        () -> actions.openNcapp(app),
                        () -> actions.pin(app.id(), localizedName), true));
            }
            for (AndroidExternalApps.InstalledApp app : nativeApps) {
                tiles.add(appCard(activity, app.id(), app.name(), AndroidLang.t(activity, "mobile.a079"),
                        () -> actions.openNative(app), null, false));
            }
            for (int i = 0; i < tiles.size(); i += 2) {
                LinearLayout line = row(activity);
                View left = tiles.get(i);
                line.addView(left, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                gapHorizontal(activity, line, 10);
                if (i + 1 < tiles.size()) {
                    line.addView(tiles.get(i + 1), new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                } else {
                    line.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
                }
                LinearLayout.LayoutParams params = full(activity);
                params.bottomMargin = dp(activity, 10);
                page.addView(line, params);
            }
        }

        gap(activity, page, 20);
        page.addView(text(activity, AndroidLang.t(activity, "mobile.a080"), 20, true, TEXT));
        gap(activity, page, 12);
        Button install = button(activity, AndroidLang.t(activity, "mobile.a081"), true);
        install.setOnClickListener(v -> actions.install());
        page.addView(install, full(activity));
        gap(activity, page, 8);
        Button manage = button(activity, AndroidLang.t(activity, "mobile.a082"), false);
        manage.setOnClickListener(v -> actions.manage());
        page.addView(manage, full(activity));
        gap(activity, page, 8);
        Button permissions = button(activity, AndroidLang.t(activity, "mobile.a083"), false);
        permissions.setOnClickListener(v -> actions.permissions());
        page.addView(permissions, full(activity));

        gap(activity, page, 20);
        page.addView(text(activity, AndroidLang.t(activity, "mobile.a112")
                + AndroidLang.t(activity, "mobile.a113")
                + AndroidLang.t(activity, "mobile.d014"), 12, false, SUBTLE));
        return scroll;
    }

    private static View appCard(Activity activity, String appId, String name, String detail, Runnable open,
                                Runnable pin, boolean ncapp) {
        AndroidThemeManager.Palette palette = AndroidThemeManager.palette(activity);
        int TEXT = palette.foreground();
        int SUBTLE = palette.secondaryText();
        LinearLayout card = card(activity);
        card.setMinimumHeight(dp(activity, 172));
        card.setOnClickListener(v -> open.run());
        card.setClickable(true);
        card.setFocusable(true);
        Bitmap customIcon = AndroidThemeManager.appIcon(activity, appId, dp(activity, 96));
        if (customIcon != null) {
            ImageView image = new ImageView(activity);
            image.setImageBitmap(customIcon);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(image, new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)));
        } else {
            String initial = name.isBlank() ? "?" : name.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
            TextView glyph = text(activity, initial, 24, true, palette.foreground());
            glyph.setGravity(Gravity.CENTER);
            glyph.setBackground(shape(blend(palette.surface(), palette.accent(), 0.30f), dp(activity, 13)));
            card.addView(glyph, new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)));
        }
        gap(activity, card, 12);
        TextView appName = text(activity, name, 15, true, TEXT);
        appName.setText(name); // App-provided names are not translated as host labels.
        card.addView(appName);
        gap(activity, card, 4);
        TextView appDetail = text(activity, detail, 12, false, SUBTLE);
        appDetail.setText(detail);
        card.addView(appDetail);
        gap(activity, card, 12);
        LinearLayout actions = row(activity);
        Button openButton = button(activity, AndroidLang.t(activity, "mobile.a085"), true);
        openButton.setTextSize(13);
        openButton.setOnClickListener(v -> open.run());
        actions.addView(openButton, new LinearLayout.LayoutParams(0, dp(activity, 39), 1));
        if (ncapp) {
            gapHorizontal(activity, actions, 6);
            Button pinButton = button(activity, "＋", false);
            pinButton.setContentDescription(AndroidLang.format(activity, "mobile.accessibility.pinApp", name));
            pinButton.setOnClickListener(v -> pin.run());
            actions.addView(pinButton, new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 39)));
        }
        card.addView(actions);
        return card;
    }

    private static int blend(int base, int overlay, float weight) {
        float inv = 1f - weight;
        return Color.rgb(Math.round(Color.red(base) * inv + Color.red(overlay) * weight),
                Math.round(Color.green(base) * inv + Color.green(overlay) * weight),
                Math.round(Color.blue(base) * inv + Color.blue(overlay) * weight));
    }

    public static GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }
    private static Button button(Activity a, String title, boolean primary) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(AndroidLang.tr(a, title));
        b.setTextSize(14);
        AndroidThemeManager.Palette palette = AndroidThemeManager.palette(a);
        b.setTextColor(primary ? palette.accentText() : palette.secondaryButtonText());
        b.setBackground(shape(primary ? palette.accent() : palette.secondaryButton(), dp(a, 12)));
        b.setPadding(dp(a, 8), 0, dp(a, 8), 0);
        b.setMinHeight(dp(a, 42));
        b.setElevation(dp(a, 1));
        return b;
    }
    private static TextView text(Activity a, String value, int size, boolean bold, int color) {
        TextView t = new TextView(a);
        t.setText(AndroidLang.tr(a, value));
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }
    private static LinearLayout card(Activity a) {
        LinearLayout box = column(a);
        box.setPadding(dp(a, 15), dp(a, 15), dp(a, 15), dp(a, 15));
        box.setBackground(shape(AndroidThemeManager.palette(a).surface(), dp(a, 18)));
        return box;
    }
    private static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    private static LinearLayout row(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private static LinearLayout.LayoutParams full(Activity a) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    private static void gap(Activity a, LinearLayout parent, int dp) {
        parent.addView(new View(a), new LinearLayout.LayoutParams(1, dp(a, dp)));
    }
    private static void gapHorizontal(Activity a, LinearLayout parent, int dp) {
        parent.addView(new View(a), new LinearLayout.LayoutParams(dp(a, dp), 1));
    }
    private static int dp(Activity a, int value) {
        return Math.round(value * a.getResources().getDisplayMetrics().density);
    }
}
