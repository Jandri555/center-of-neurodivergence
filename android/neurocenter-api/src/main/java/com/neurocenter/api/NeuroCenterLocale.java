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
        Locale requested = null;
        if (configured != null) {
            String code = configured.trim().toUpperCase(Locale.ROOT);
            if (!"SYSTEM".equals(code) && code.matches("[A-Z]{2,3}(_[A-Z]{2})?")) {
                requested = Locale.forLanguageTag(code.replace('_', '-'));
            }
        }
        if (requested == null) {
            android.os.LocaleList locales = hostContext.getResources().getConfiguration().getLocales();
            requested = locales != null && !locales.isEmpty() ? locales.get(0)
                    : Locale.getDefault(Locale.Category.DISPLAY);
        }
        String base = switch (requested.getLanguage().toLowerCase(Locale.ROOT)) {
            case "es" -> "ES_ES";
            case "en" -> "EN_US";
            case "gl" -> "GL_ES";
            case "eo" -> "EO_EO";
            default -> requested.getLanguage().toUpperCase(Locale.ROOT)
                    + (requested.getCountry().isEmpty() ? "" : "_"
                    + requested.getCountry().toUpperCase(Locale.ROOT));
        };
        String exact = requested.getLanguage().toUpperCase(Locale.ROOT)
                + (requested.getCountry().isEmpty() ? "" : "_"
                + requested.getCountry().toUpperCase(Locale.ROOT));
        if (hasLanguage(hostContext, base) || hasLanguage(hostContext, exact)) return requested;
        // An unsupported system language must not silently fall back to Spanish.
        return Locale.forLanguageTag("eo");
    }

    private static boolean hasLanguage(Context context, String code) {
        if (code == null || !code.matches("[A-Z]{2,3}(_[A-Z]{2})?")) return false;
        java.io.File external = new java.io.File(
                new java.io.File(context.getFilesDir(), "lang"), code + ".lang");
        if (external.isFile()) return true;
        try (java.io.InputStream input = context.getAssets().open("lang/" + code + ".lang")) {
            return input.read() != -1;
        } catch (java.io.IOException ignored) {
            return false;
        }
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
