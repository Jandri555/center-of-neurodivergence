package com.neurocenter.core;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Read-only host-side translation catalog of an installed .ncapp.
 * No translated text is trusted as code and no archive file descriptor
 * is sent to or opened from the isolated Java 21 process.
 */
public final class AndroidAppLang {
    private static final long MAX_BYTES = 1024 * 1024;
    private final Properties texts = new Properties();

    private AndroidAppLang() {}

    public static AndroidAppLang forApp(Context context, NcappManager.InstalledApp app) {
        AndroidAppLang result = new AndroidAppLang();
        if (app == null) return result;
        String requested = AndroidLang.code(context).toUpperCase(Locale.ROOT);
        String base = switch (requested.split("_", 2)[0]) {
            case "ES" -> "ES_ES";
            case "EN" -> "EN_US";
            case "GL" -> "GL_ES";
            case "EO" -> "EO_EO";
            default -> requested;
        };
        try (ZipFile jar = new ZipFile(app.archive())) {
            result.read(jar, "EO_EO");
            if (result.texts.isEmpty()) result.read(jar, "EN_US");
            if (!"EO_EO".equals(base)) result.read(jar, base);
            if (!requested.equals(base)) result.read(jar, requested);
        } catch (IOException ignored) {
            // An unlocalized or corrupt catalog must not block opening an app.
        }
        return result;
    }

    private void read(ZipFile jar, String code) throws IOException {
        if (!code.matches("[A-Z]{2,3}(_[A-Z]{2})?")) return;
        ZipEntry entry = jar.getEntry("lang/" + code + ".lang");
        if (entry == null || entry.isDirectory()) return;
        if (entry.getSize() > MAX_BYTES) return;
        try (InputStream input = jar.getInputStream(entry)) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (data.size() > MAX_BYTES - n) return;
                data.write(buffer, 0, n);
            }
            Properties additions = new Properties();
            try (Reader reader = new InputStreamReader(
                    new ByteArrayInputStream(data.toByteArray()), StandardCharsets.UTF_8)) {
                additions.load(reader);
            }
            texts.putAll(additions);
        } catch (IllegalArgumentException ignored) {
            // Ignore malformed translations, never classes or permissions.
        }
    }

    public String t(String key, String original) {
        if (key == null || key.isBlank()) return original;
        return texts.getProperty(key, original);
    }
}
