package com.neurocenter.core;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.neurocenter.api.NeuroCenterLocale;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Global language catalog for NeuroCenter Android and its integrated Agenda.
 *
 * The APK bundles the SAME four lang/ files as desktop; Android-specific texts
 * are layered from mobile-lang/XX_YY.lang. The user's filesDir/lang/XX_YY.lang
 * can override either set and introduce languages without an APK rebuild.
 * Esperanto is the final fallback, never Spanish.
 */
public final class AndroidLang {
    private static final long MAX_BYTES = 1024 * 1024;
    private static volatile Catalog cached;

    private AndroidLang() {}

    public record LanguageOption(String code, String label) {
        @Override public String toString() { return label; }
    }

    private record Catalog(String language, Properties strings, Map<String, String> spanishLookup,
                           List<Map.Entry<String, String>> prefixes,
                           String missingAppPrefix, String missingAppSuffix) {}

    public static void reload() { cached = null; }

    public static Locale locale(Context context) {
        return NeuroCenterLocale.current(context);
    }

    public static String code(Context context) {
        return NeuroCenterLocale.code(context);
    }

    public static String t(Context context, String key) {
        if (key == null) return "";
        return catalog(context).strings.getProperty(key, key);
    }

    /** Literal substitution, not MessageFormat: apostrophes stay untouched. */
    public static String format(Context context, String key, Object... args) {
        String text = t(context, key);
        for (int i = 0; i < args.length; i++) {
            text = text.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return text;
    }

    /**
     * Translates legacy Android UI literals without changing task titles,
     * package IDs or user data: only strings in the explicit mobile catalog
     * are eligible. Prefix matches are restricted to template-like labels
     * ending in ": " and are used for dynamic values such as error details.
     */
    public static String tr(Context context, String originalSpanish) {
        if (originalSpanish == null || originalSpanish.isEmpty()) return originalSpanish;
        Catalog cat = catalog(context);
        // Package validators return stable language keys, not hardcoded Spanish.
        // An optional value follows a '|'; the value is data, never another key.
        String exact = cat.strings.getProperty(originalSpanish);
        if (exact != null) return exact;
        int delimiter = originalSpanish.indexOf('|');
        if (delimiter > 0) {
            String errorKey = originalSpanish.substring(0, delimiter);
            String template = cat.strings.getProperty(errorKey);
            if (template != null) {
                String[] arguments = originalSpanish.substring(delimiter + 1).split("\\\\|", -1);
                if (!template.contains("{0}")) return template + String.join("|", arguments);
                String translated = template;
                for (int i = 0; i < arguments.length; i++) {
                    translated = translated.replace("{" + i + "}", arguments[i]);
                }
                return translated;
            }
        }
        String key = cat.spanishLookup.get(originalSpanish);
        if (key != null) return cat.strings.getProperty(key, originalSpanish);
        // Errors with an application name between two translated fragments.
        if (cat.missingAppPrefix != null && cat.missingAppSuffix != null
                && originalSpanish.startsWith(cat.missingAppPrefix)
                && originalSpanish.endsWith(cat.missingAppSuffix)) {
            String name = originalSpanish.substring(cat.missingAppPrefix.length(),
                    originalSpanish.length() - cat.missingAppSuffix.length());
            return cat.strings.getProperty("mobile.external.error.missingAppPrefix", cat.missingAppPrefix)
                    + name + cat.strings.getProperty("mobile.external.error.missingAppSuffix", cat.missingAppSuffix);
        }
        for (Map.Entry<String, String> prefix : cat.prefixes) {
            if (originalSpanish.startsWith(prefix.getKey())) {
                String translated = cat.strings.getProperty(prefix.getValue(), prefix.getKey());
                return translated + originalSpanish.substring(prefix.getKey().length());
            }
        }
        return originalSpanish;
    }

    private static Catalog catalog(Context context) {
        String code = code(context);
        Catalog previous = cached;
        if (previous != null && previous.language.equals(code)) return previous;
        synchronized (AndroidLang.class) {
            previous = cached;
            if (previous != null && previous.language.equals(code)) return previous;
            Catalog loaded = load(context.getApplicationContext(), code);
            cached = loaded;
            return loaded;
        }
    }

    private static Catalog load(Context context, String language) {
        String selected = normalizedCode(language);
        String base = standardCode(selected);
        Properties texts = new Properties();
        readAssets(context, texts, "lang/EO_EO.lang");
        readAssets(context, texts, "mobile-lang/EO_EO.lang");
        readUser(context, texts, "EO_EO");

        if (!"EO_EO".equals(base)) {
            readAssets(context, texts, "lang/" + base + ".lang");
            readAssets(context, texts, "mobile-lang/" + base + ".lang");
        }
        if (!selected.equals(base)) {
            readAssets(context, texts, "lang/" + selected + ".lang");
            readAssets(context, texts, "mobile-lang/" + selected + ".lang");
        }
        if (!"EO_EO".equals(base)) readUser(context, texts, base);
        if (!"EO_EO".equals(selected) && !selected.equals(base)) readUser(context, texts, selected);
        if ("EO_EO".equals(base) && !"EO_EO".equals(selected)) readUser(context, texts, selected);

        Properties spanish = new Properties();
        readAssets(context, spanish, "mobile-lang/ES_ES.lang");
        Map<String, String> lookup = new LinkedHashMap<>();
        List<Map.Entry<String, String>> prefixes = new ArrayList<>();
        for (String key : spanish.stringPropertyNames()) {
            String literal = spanish.getProperty(key);
            lookup.putIfAbsent(literal, key);
            if (literal.endsWith(": ") && literal.length() >= 5) {
                prefixes.add(Map.entry(literal, key));
            }
        }
        prefixes.sort(Comparator.comparingInt((Map.Entry<String, String> e) -> e.getKey().length()).reversed());
        return new Catalog(selected, texts, Map.copyOf(lookup), List.copyOf(prefixes),
                spanish.getProperty("mobile.external.error.missingAppPrefix"),
                spanish.getProperty("mobile.external.error.missingAppSuffix"));
    }

    private static String normalizedCode(String code) {
        if (code == null) return "EO_EO";
        String s = code.toUpperCase(Locale.ROOT).replace('-', '_');
        return s.matches("[A-Z]{2,3}(_[A-Z]{2})?") ? s : "EO_EO";
    }

    private static String standardCode(String code) {
        return switch (code.split("_", 2)[0]) {
            case "ES" -> "ES_ES";
            case "EN" -> "EN_US";
            case "GL" -> "GL_ES";
            case "EO" -> "EO_EO";
            default -> code;
        };
    }

    private static void readAssets(Context context, Properties dest, String asset) {
        try (InputStream input = context.getAssets().open(asset)) {
            readProperties(dest, input);
        } catch (IOException | IllegalArgumentException ignored) {
            // Not every installed language needs to be bundled.
        }
    }

    private static void readUser(Context context, Properties dest, String language) {
        if (!language.matches("[A-Z]{2,3}(_[A-Z]{2})?")) return;
        Path file = context.getFilesDir().toPath().resolve("lang").resolve(language + ".lang");
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES) return;
            try (InputStream input = Files.newInputStream(file)) {
                readProperties(dest, input);
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Malformed user files never prevent NeuroCenter from starting.
        }
    }

    /** Avoid newer InputStream methods absent on older Android runtimes. */
    private static byte[] readBounded(InputStream input) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = input.read(chunk)) != -1) {
            if (output.size() > MAX_BYTES - n)
                throw new IOException("android.lang.error.tooLarge");
            output.write(chunk, 0, n);
        }
        return output.toByteArray();
    }

    private static void readProperties(Properties dest, InputStream input) throws IOException {
        byte[] bytes = readBounded(input);
        Properties additions = new Properties();
        try (Reader reader = new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            additions.load(reader);
        }
        dest.putAll(additions);
    }

    public static List<LanguageOption> availableLanguages(Context context) {
        Set<String> codes = new LinkedHashSet<>(List.of("ES_ES", "EN_US", "GL_ES", "EO_EO"));
        Path folder = context.getFilesDir().toPath().resolve("lang");
        if (Files.isDirectory(folder)) {
            try (java.util.stream.Stream<Path> paths = Files.list(folder)) {
                paths.map(path -> path.getFileName().toString())
                        .filter(name -> name.matches("[A-Z]{2,3}(_[A-Z]{2})?\\.lang"))
                        .map(name -> name.substring(0, name.length() - 5))
                        .forEach(codes::add);
            } catch (IOException ignored) {}
        }
        List<LanguageOption> options = new ArrayList<>();
        options.add(new LanguageOption("SYSTEM", t(context, "android.lang.automatic")));
        for (String code : codes) {
            String name = switch (code) {
                case "ES_ES" -> "Español (España)";
                case "EN_US" -> "English (United States)";
                case "GL_ES" -> "Galego (Galicia)";
                case "EO_EO" -> "Esperanto";
                default -> {
                    Locale locale = Locale.forLanguageTag(code.replace('_', '-'));
                    yield locale.getDisplayName(locale);
                }
            };
            options.add(new LanguageOption(code, name + " [" + code + "]"));
        }
        return List.copyOf(options);
    }

    /** Imports a user-provided XX_YY.lang using the Android document picker. */
    public static String importLanguage(Context context, Uri document) throws IOException {
        String filename = null;
        try (Cursor cursor = context.getContentResolver().query(document,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) filename = cursor.getString(0);
        }
        if (filename == null || !filename.matches("[A-Z]{2,3}(_[A-Z]{2})?\\.lang")) {
            throw new IOException("android.lang.error.badName");
        }
        String code = filename.substring(0, filename.length() - 5);
        byte[] data;
        try (InputStream in = context.getContentResolver().openInputStream(document)) {
            if (in == null) throw new IOException("android.lang.error.open");
            data = readBounded(in);
        }
        // Validate the properties BEFORE replacing a previously valid catalog.
        readProperties(new Properties(), new ByteArrayInputStream(data));
        Path folder = context.getFilesDir().toPath().resolve("lang");
        Files.createDirectories(folder);
        Path staging = Files.createTempFile(folder, "language-", ".tmp");
        try {
            Files.write(staging, data);
            try {
                Files.move(staging, folder.resolve(filename),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException fallback) {
                Files.move(staging, folder.resolve(filename), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
        reload();
        return code;
    }
}
