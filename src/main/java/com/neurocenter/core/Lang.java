package com.neurocenter.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

/**
 * Localización de la interfaz de escritorio.
 *
 * Archivos integrados: /lang/EO_EO.lang, ES_ES.lang, EN_US.lang y GL_ES.lang.
 * Traducciones externas: <AppPaths.root()>/lang/XX_YY.lang.
 * El idioma se obtiene de la configuración regional de visualización del SO.
 * No modifica ajustes regionales ni migra formatos de datos de Agenda.
 */
public final class Lang {
    private static volatile Bundle active;

    private Lang() {}

    public static String t(String key) {
        return bundle().text(key);
    }

    /** Locale for visible month and weekday names, including Esperanto fallback. */
    public static Locale displayLocale() {
        return bundle().displayLocale;
    }

    /** Replaces {0}, {1}... without altering apostrophes in translations. */
    public static String format(String key, Object... args) {
        String result = t(key);
        for (int i = 0; i < args.length; i++) {
            result = result.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return result;
    }

    /** Tests and settings can force a reload; normal application startup is automatic. */
    public static synchronized void reload() {
        active = load(Locale.getDefault(Locale.Category.DISPLAY), AppPaths.root().resolve("lang"));
    }

    private static Bundle bundle() {
        Bundle local = active;
        if (local != null) return local;
        synchronized (Lang.class) {
            if (active == null) reload();
            return active;
        }
    }

    static Bundle load(Locale locale, Path externalFolder) {
        Properties esperanto = readResource("EO_EO");
        loadExternal(esperanto, externalFolder, "EO_EO");
        Properties selected = new Properties();
        selected.putAll(esperanto);

        String language = locale.getLanguage().toLowerCase(Locale.ROOT);
        String region = locale.getCountry().toUpperCase(Locale.ROOT);
        String requested = language.toUpperCase(Locale.ROOT) + (region.isEmpty() ? "" : "_" + region);
        String standard = switch (language) {
            case "es" -> "ES_ES";
            case "en" -> "EN_US";
            case "eo" -> "EO_EO";
            case "gl" -> "GL_ES";
            default -> requested;
        };
        // A language-only locale uses its canonical bundled variant first;
        // locale-specific external files always take precedence.
        if (!"EO_EO".equals(standard)) selected.putAll(readResource(standard));
        if (!standard.equals(requested)) selected.putAll(readResource(requested));

        // External translations can extend or override bundled translations.
        if (!standard.equals(requested)) loadExternal(selected, externalFolder, standard);
        loadExternal(selected, externalFolder, requested);

        boolean supportedLocale = "EO_EO".equals(standard)
                || !readResource(standard).isEmpty()
                || !readResource(requested).isEmpty()
                || Files.isRegularFile(externalFolder.resolve(standard + ".lang"))
                || Files.isRegularFile(externalFolder.resolve(requested + ".lang"));
        Locale visible = supportedLocale ? locale : Locale.forLanguageTag("eo");
        return new Bundle(esperanto, selected, requested, visible);
    }

    private static Properties readResource(String languageId) {
        Properties result = new Properties();
        try (InputStream input = Lang.class.getResourceAsStream("/lang/" + languageId + ".lang")) {
            if (input != null) {
                try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    result.load(reader);
                }
            }
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("No se pudo leer el idioma integrado " + languageId + ": " + error);
        }
        return result;
    }

    private static void loadExternal(Properties values, Path folder, String languageId) {
        // Only a valid locale identifier is permitted; never join arbitrary input to paths.
        if (!languageId.matches("[A-Z]{2,3}(_[A-Z]{2})?")) return;
        Path file = folder.resolve(languageId + ".lang");
        if (!Files.isRegularFile(file)) return;
        Properties additions = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            additions.load(reader);
            values.putAll(additions);
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("No se pudo leer el idioma externo " + file + ": " + error);
        }
    }

    static final class Bundle {
        private final Properties fallback;
        private final Properties translated;
        final String locale;
        final Locale displayLocale;

        private Bundle(Properties fallback, Properties translated, String locale, Locale displayLocale) {
            this.fallback = fallback;
            this.translated = translated;
            this.locale = locale;
            this.displayLocale = displayLocale;
        }

        String text(String key) {
            return translated.getProperty(key, fallback.getProperty(key, key));
        }
    }
}
