package com.neurocenter.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Translation catalog for a single installed .ncapp.
 *
 * The app declares translations in lang/XX_YY.lang inside its own archive,
 * not in the host JAR. User overrides are private to that app under
 * data/apps/<appId>/lang/. The host reads the catalog, so sandboxed app code
 * does not need file-system permissions to access its own translations.
 */
final class AppTranslations {
    private static final long MAX_LANGUAGE_BYTES = 1024L * 1024L;

    private final Properties texts = new Properties();

    private AppTranslations() {}

    static AppTranslations load(Path packageFile, Path overrideDir, String languageCode) {
        AppTranslations result = new AppTranslations();
        String selected = normalizedCode(languageCode);
        String base = standardCode(selected);

        // Esperanto is the standard Neurocenter fallback. Applications may
        // supply English instead when no Esperanto file has been authored.
        result.loadPackage(packageFile, "EO_EO");
        result.loadOverride(overrideDir, "EO_EO");
        if (result.texts.isEmpty()) {
            result.loadPackage(packageFile, "EN_US");
            result.loadOverride(overrideDir, "EN_US");
        }
        // Bundled base and exact variants, followed by user overrides. An
        // exact locale variant takes precedence over the generic variant.
        if (!"EO_EO".equals(base)) result.loadPackage(packageFile, base);
        if (!selected.equals(base)) result.loadPackage(packageFile, selected);
        if (!"EO_EO".equals(base)) result.loadOverride(overrideDir, base);
        if (!selected.equals(base) || "EO_EO".equals(base)) result.loadOverride(overrideDir, selected);
        return result;
    }

    String text(String key) {
        if (key == null) return "";
        return texts.getProperty(key, key);
    }

    private void loadPackage(Path archive, String code) {
        if (archive == null || !Files.isRegularFile(archive)) return;
        try (JarFile jar = new JarFile(archive.toFile())) {
            JarEntry entry = jar.getJarEntry("lang/" + code + ".lang");
            if (entry == null || entry.isDirectory()) return;
            if (entry.getSize() > MAX_LANGUAGE_BYTES) {
                throw new IOException("Oversized language file");
            }
            try (InputStream input = jar.getInputStream(entry)) {
                readBounded(input, "lang/" + code + ".lang");
            }
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Could not read app language " + code + ": " + error.getMessage());
        }
    }

    private void loadOverride(Path folder, String code) {
        if (folder == null) return;
        Path file = folder.resolve(code + ".lang");
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_LANGUAGE_BYTES) return;
            try (InputStream input = Files.newInputStream(file)) {
                readBounded(input, file.toString());
            }
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Could not read app language override: " + error.getMessage());
        }
    }

    private void readBounded(InputStream input, String source) throws IOException {
        byte[] raw = input.readNBytes((int) MAX_LANGUAGE_BYTES + 1);
        if (raw.length > MAX_LANGUAGE_BYTES) throw new IOException("Oversized .lang: " + source);
        Properties additions = new Properties();
        try (Reader reader = new InputStreamReader(new java.io.ByteArrayInputStream(raw),
                StandardCharsets.UTF_8)) {
            additions.load(reader);
        }
        texts.putAll(additions);
    }

    static String standardCode(String code) {
        return switch (code.split("_", 2)[0]) {
            case "ES" -> "ES_ES";
            case "EN" -> "EN_US";
            case "GL" -> "GL_ES";
            case "EO" -> "EO_EO";
            default -> code;
        };
    }

    static String normalizedCode(String code) {
        if (code == null) return "EO_EO";
        String normalized = code.toUpperCase(Locale.ROOT).replace('-', '_');
        return normalized.matches("[A-Z]{2,3}(_[A-Z]{2})?") ? normalized : "EO_EO";
    }
}
