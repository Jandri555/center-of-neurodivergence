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
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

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
    private static volatile String preferredLanguage = "SYSTEM";

    private Lang() {}

    public static String t(String key) {
        return bundle().text(key);
    }

    /** Saved preference from settings.properties; SYSTEM follows the OS locale. */
    public static synchronized void configure(String requested) {
        String code = requested == null ? "SYSTEM" : requested.trim().toUpperCase(Locale.ROOT);
        if (!"SYSTEM".equals(code) && !code.matches("[A-Z]{2,3}(_[A-Z]{2})?")) {
            code = "SYSTEM";
        }
        preferredLanguage = code;
        active = null;
    }

    public static String preference() {
        return preferredLanguage;
    }

    public static boolean isEsperantoActive() {
        return "eo".equals(bundle().displayLocale.getLanguage());
    }

    /** English equivalent of a visible Esperanto button or its tooltip. */
    public static String englishForVisible(String visibleText) {
        return isEsperantoActive() && visibleText != null
                ? bundle().englishByVisible.get(visibleText.trim()) : null;
    }

    /** Language files are loaded at launch, including user-installed .lang files. */
    public static List<LanguageOption> availableLanguages() {
        return availableLanguages(AppPaths.root().resolve("lang"));
    }

    static List<LanguageOption> availableLanguages(Path externalFolder) {
        Set<String> codes = new LinkedHashSet<>(List.of("ES_ES", "EN_US", "GL_ES", "EO_EO"));
        if (Files.isDirectory(externalFolder)) {
            try (Stream<Path> files = Files.list(externalFolder)) {
                files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                        .filter(name -> name.matches("[A-Z]{2,3}(_[A-Z]{2})?\\.lang"))
                        .map(name -> name.substring(0, name.length() - 5))
                        .forEach(codes::add);
            } catch (IOException error) {
                System.err.println("Could not list external languages: " + error.getMessage());
            }
        }
        List<LanguageOption> result = new ArrayList<>();
        result.add(new LanguageOption("SYSTEM", t("language.auto")));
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
            result.add(new LanguageOption(code, name + " [" + code + "]"));
        }
        // Put external languages after the built-in choices, in alphabetical order.
        return List.copyOf(result);
    }

    public record LanguageOption(String code, String label) {
        @Override public String toString() { return label; }
    }

    /** Locale for visible month and weekday names, including Esperanto fallback. */
    public static Locale displayLocale() {
        return bundle().displayLocale;
    }

    /**
     * Effective language supplied to all apps and plugins by NeuroCenter.
     * Language-only locales use the same canonical bundles as the host.
     */
    public static String activeLanguageCode() {
        Locale locale = displayLocale();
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

    /** Replaces {0}, {1}... without altering apostrophes in translations. */
    public static String format(String key, Object... args) {
        String result = t(key);
        for (int i = 0; i < args.length; i++) {
            result = result.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return result;
    }

    /**
     * Resolve language-neutral error codes from shared Agenda code on desktop.
     * Format: agenda.sync.error.018|expected|received. Unknown text is left intact.
     */
    public static String resolveError(String message) {
        if (message == null) return "";
        int separator = message.indexOf('|');
        String key = separator < 0 ? message : message.substring(0, separator);
        if (!key.startsWith("agenda.")) return message;
        String translated = t(key);
        if (translated.equals(key)) return message;
        if (separator < 0) return translated;
        String[] args = message.substring(separator + 1).split("\\|", -1);
        for (int i = 0; i < args.length; i++) {
            translated = translated.replace("{" + i + "}", args[i]);
        }
        return translated;
    }

    /** Tests and settings can force a reload; normal application startup is automatic. */
    public static synchronized void reload() {
        String code = preferredLanguage;
        Locale selected = "SYSTEM".equals(code)
                ? Locale.getDefault(Locale.Category.DISPLAY)
                : Locale.forLanguageTag(code.replace('_', '-'));
        active = load(selected, AppPaths.root().resolve("lang"));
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
        Properties english = readResource("EN_US");
        loadExternal(english, externalFolder, "EN_US");
        Map<String, String> translations = new LinkedHashMap<>();
        selected.stringPropertyNames().stream().sorted().forEach(key -> {
            String visibleText = selected.getProperty(key);
            String translation = english.getProperty(key);
            if (visibleText != null && translation != null && !translation.isBlank()) {
                translations.putIfAbsent(visibleText.trim(), translation.trim());
            }
        });
        return new Bundle(esperanto, selected, requested, visible, Map.copyOf(translations));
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
        final Map<String, String> englishByVisible;

        private Bundle(Properties fallback, Properties translated, String locale, Locale displayLocale,
                       Map<String, String> englishByVisible) {
            this.fallback = fallback;
            this.translated = translated;
            this.locale = locale;
            this.displayLocale = displayLocale;
            this.englishByVisible = englishByVisible;
        }

        String text(String key) {
            return translated.getProperty(key, fallback.getProperty(key, key));
        }
    }
}
