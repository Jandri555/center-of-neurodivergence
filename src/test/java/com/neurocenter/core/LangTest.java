package com.neurocenter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class LangTest {
    @TempDir Path temp;

    @Test
    void bundledLanguagesUseSystemLocaleAndEsperantoFallback() {
        Lang.Bundle spanish = Lang.load(Locale.forLanguageTag("es-ES"), temp);
        Lang.Bundle english = Lang.load(Locale.forLanguageTag("en-US"), temp);
        Lang.Bundle otherEnglish = Lang.load(Locale.forLanguageTag("en-GB"), temp);
        Lang.Bundle unknown = Lang.load(Locale.forLanguageTag("fr-FR"), temp);
        Lang.Bundle esperanto = Lang.load(Locale.forLanguageTag("eo"), temp);
        Lang.Bundle galician = Lang.load(Locale.forLanguageTag("gl-ES"), temp);
        Lang.Bundle galicianWithoutRegion = Lang.load(Locale.forLanguageTag("gl"), temp);
        assertEquals("Abrir", spanish.text("window.001"));
        assertEquals("Open", english.text("window.001"));
        assertEquals("Open", otherEnglish.text("window.001"));
        assertEquals("Malfermi", unknown.text("window.001"));
        assertEquals("Malfermi", esperanto.text("window.001"));
        assertEquals("Abrir", galician.text("window.001"));
        assertEquals("Saír", galician.text("window.002"));
        assertEquals("Saír", galicianWithoutRegion.text("window.002"));
        assertEquals("eo", unknown.displayLocale.getLanguage());
        assertEquals("gl", galician.displayLocale.getLanguage());
        assertEquals("Iniciar Neurocenter con Windows", spanish.text("window.025"));
    }

    @Test
    void appdataLanguagesOverrideBundledOnesWithoutChangingTheJar() throws Exception {
        Files.writeString(temp.resolve("FR_FR.lang"),
                "window.001=Ouvrir\nwindow.025=Démarrer avec Windows\n", StandardCharsets.UTF_8);
        Lang.Bundle french = Lang.load(Locale.forLanguageTag("fr-FR"), temp);
        assertEquals("Ouvrir", french.text("window.001"));
        assertEquals("Démarrer avec Windows", french.text("window.025"));
        assertEquals("Eliri", french.text("window.002"),
                "Missing external keys fall back to bundled Esperanto.");
        assertEquals("fr", french.displayLocale.getLanguage(),
                "An installed external language should localize calendar dates too.");
        Files.writeString(temp.resolve("EO_EO.lang"), "window.002=Elirejo\n", StandardCharsets.UTF_8);
        assertEquals("Elirejo",
                Lang.load(Locale.forLanguageTag("fr-FR"), temp).text("window.002"),
                "External Esperanto also overrides the fallback.");

        Files.writeString(temp.resolve("EN_US.lang"),
                "window.001=Open my workspace\n", StandardCharsets.UTF_8);
        assertEquals("Open my workspace",
                Lang.load(Locale.forLanguageTag("en-US"), temp).text("window.001"));
        Files.writeString(temp.resolve("EN_GB.lang"),
                "window.001=Open workspace (UK)\n", StandardCharsets.UTF_8);
        assertEquals("Open workspace (UK)",
                Lang.load(Locale.forLanguageTag("en-GB"), temp).text("window.001"));
    }

    @Test
    void manualLanguagePreferenceAndEsperantoEnglishHints() {
        try {
            Lang.configure("EO_EO");
            assertEquals("EO_EO", Lang.preference());
            assertEquals("EO_EO", Lang.activeLanguageCode());
            assertEquals("eo", Lang.displayLocale().getLanguage());
            assertEquals("Malfermi", Lang.t("window.001"));
            assertTrue(Lang.isEsperantoActive());
            assertEquals("Open", Lang.englishForVisible("Malfermi"));
            assertEquals("General settings", Lang.englishForVisible("Ĝeneralaj agordoj"));
            assertEquals(5_000, EsperantoButtonHints.HOVER_DELAY_MS);

            Lang.configure("GL_ES");
            assertEquals("GL_ES", Lang.activeLanguageCode());
            assertEquals("Saír", Lang.t("window.002"));
            assertFalse(Lang.isEsperantoActive());
            assertNull(Lang.englishForVisible("Saír"));

            Lang.configure("EN_US");
            assertEquals("EN_US", Lang.activeLanguageCode());
            assertEquals("Open", Lang.t("window.001"));
            assertFalse(Lang.isEsperantoActive());
        } finally {
            Lang.configure("SYSTEM");
        }
    }

    @Test
    void sharedAgendaErrorCodesAreLocalizedAtTheDesktopBoundary() {
        try {
            Lang.configure("ES_ES");
            assertEquals("La modalidad de sincronización cambió durante el intercambio.",
                    Lang.resolveError("agenda.sync.error.002"));
            String spanish = Lang.resolveError("agenda.sync.error.018|HELLO|ACK");
            assertTrue(spanish.contains("HELLO"));
            assertTrue(spanish.contains("ACK"));
            assertFalse(spanish.contains("{0}"));
            Lang.configure("EN_US");
            assertEquals("The synchronization mode changed during the exchange.",
                    Lang.resolveError("agenda.sync.error.002"));
            assertEquals("Expected HELLO but received ACK.",
                    Lang.resolveError("agenda.sync.error.018|HELLO|ACK"));
            assertEquals("Unrecognized runtime failure",
                    Lang.resolveError("Unrecognized runtime failure"));
        } finally {
            Lang.configure("SYSTEM");
        }
    }

    @Test
    void discoveredUserLangFilesBecomeManualLanguageChoices() throws Exception {
        Files.writeString(temp.resolve("FR_FR.lang"),
                "window.001=Ouvrir\n", StandardCharsets.UTF_8);
        var choices = Lang.availableLanguages(temp);
        assertEquals("SYSTEM", choices.get(0).code());
        assertTrue(choices.stream().anyMatch(language -> language.code().equals("ES_ES")));
        assertTrue(choices.stream().anyMatch(language -> language.code().equals("EN_US")));
        assertTrue(choices.stream().anyMatch(language -> language.code().equals("GL_ES")));
        assertTrue(choices.stream().anyMatch(language -> language.code().equals("EO_EO")));
        assertTrue(choices.stream().anyMatch(language -> language.code().equals("FR_FR")));
        assertFalse(choices.stream().anyMatch(language -> language.code().contains("..")));
    }

    @Test
    void allReferencedDesktopKeysExistInBothBundledLanguages() throws Exception {
        Properties es = properties("ES_ES");
        Properties en = properties("EN_US");
        Properties gl = properties("GL_ES");
        Properties eo = properties("EO_EO");
        assertFalse(es.isEmpty());
        for (Properties translated : List.of(en, gl, eo)) {
            assertEquals(es.stringPropertyNames(), translated.stringPropertyNames(),
                    "Every bundled language must define exactly the same keys.");
        }

        // Scan every production Java source, including validators and services,
        // so adding a new localized error cannot silently reference a missing key.
        Pattern reference = Pattern.compile("(?<![A-Za-z])Lang\\.(?:t|format)\\(\"([\\w.]+)\"");
        List<Path> uiClasses;
        try (var sources = Files.walk(Path.of("src/main/java"))) {
            uiClasses = sources.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java")).toList();
        }
        int translated = 0;
        for (Path classFile : uiClasses) {
            Matcher matcher = reference.matcher(Files.readString(classFile, StandardCharsets.UTF_8));
            while (matcher.find()) {
                String key = matcher.group(1);
                assertTrue(es.containsKey(key), "Missing ES_ES entry " + key + " from " + classFile);
                for (String language : List.of("EN_US", "GL_ES", "EO_EO")) {
                    Properties values = switch (language) {
                        case "GL_ES" -> gl;
                        case "EO_EO" -> eo;
                        default -> en;
                    };
                    assertTrue(values.containsKey(key), "Missing " + language + " entry " + key);
                    assertFalse(values.getProperty(key).isBlank(), "Empty " + language + " text " + key);
                }
                assertFalse(es.getProperty(key).isBlank(), "Empty Spanish text " + key);
                translated++;
            }
        }
        assertTrue(translated > 250, "Expected localization of all desktop screens");
    }

    private static Properties properties(String language) throws Exception {
        Properties properties = new Properties();
        try (InputStream stream = Lang.class.getResourceAsStream("/lang/" + language + ".lang")) {
            assertNotNull(stream);
            try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        }
        return properties;
    }
}
