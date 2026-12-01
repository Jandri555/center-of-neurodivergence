package com.neurocenter.api;

import android.content.Context;

import java.util.Locale;

/**
 * Global language selection shared by the Android host and optional mobile apps.
 * Defaults to Android's display locale until the Android UI exposes a chooser.
 * The language is not a permission and is independent of each app's settings.
 */
public final class NeuroCenterLocale {
    public static final String PREFERENCES = "neurocenter_ui";
    public static final String LANGUAGE = "language";

    private NeuroCenterLocale() {}

    public static Locale current(Context hostContext) {
        if (hostContext == null) return Locale.getDefault(Locale.Category.DISPLAY);
        String configured = hostContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(LANGUAGE, "SYSTEM");
        if (configured != null) {
            String code = configured.trim().toUpperCase(Locale.ROOT);
            if (!"SYSTEM".equals(code) && code.matches("[A-Z]{2,3}(_[A-Z]{2})?")) {
                return Locale.forLanguageTag(code.replace('_', '-'));
            }
        }
        android.os.LocaleList locales = hostContext.getResources().getConfiguration().getLocales();
        return locales != null && !locales.isEmpty() ? locales.get(0)
                : Locale.getDefault(Locale.Category.DISPLAY);
    }

    public static String code(Context hostContext) {
        Locale locale = current(hostContext);
        String language = locale.getLanguage().toUpperCase(Locale.ROOT);
        String region = locale.getCountry().toUpperCase(Locale.ROOT);
        if (region.isEmpty()) {
            return switch (language) {
                case "ES" -> "ES_ES";
                case "EN" -> "EN_US";
                case "GL" -> "GL_ES";
                case "EO" -> "EO_EO";
                default -> language;
            };
        }
        return language + "_" + region;
    }
}
