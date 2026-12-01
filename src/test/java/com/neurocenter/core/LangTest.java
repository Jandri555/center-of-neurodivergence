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
    void bundledLanguagesUseSystemLocaleAndSpanishFallback() {
        Lang.Bundle spanish = Lang.load(Locale.forLanguageTag("es-ES"), temp);
        Lang.Bundle english = Lang.load(Locale.forLanguageTag("en-US"), temp);
        Lang.Bundle otherEnglish = Lang.load(Locale.forLanguageTag("en-GB"), temp);
        Lang.Bundle unknown = Lang.load(Locale.forLanguageTag("fr-FR"), temp);
        assertEquals("Abrir", spanish.text("window.001"));
        assertEquals("Open", english.text("window.001"));
        assertEquals("Open", otherEnglish.text("window.001"));
        assertEquals("Abrir", unknown.text("window.001"));
        assertEquals("Iniciar Neurocenter con Windows", spanish.text("window.025"));
    }

    @Test
    void appdataLanguagesOverrideBundledOnesWithoutChangingTheJar() throws Exception {
        Files.writeString(temp.resolve("FR_FR.lang"),
                "window.001=Ouvrir\nwindow.025=Démarrer avec Windows\n", StandardCharsets.UTF_8);
        Lang.Bundle french = Lang.load(Locale.forLanguageTag("fr-FR"), temp);
        assertEquals("Ouvrir", french.text("window.001"));
        assertEquals("Démarrer avec Windows", french.text("window.025"));
        assertEquals("Salir", french.text("window.002"),
                "Missing external keys fall back to bundled Spanish.");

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
    void allReferencedDesktopKeysExistInBothBundledLanguages() throws Exception {
        Properties es = properties("ES_ES");
        Properties en = properties("EN_US");
        assertFalse(es.isEmpty());
        assertEquals(es.stringPropertyNames(), en.stringPropertyNames(),
                "The bundled languages must define exactly the same keys.");

        Pattern reference = Pattern.compile("Lang\\.t\\(\"([\\w.]+)\"\\)");
        List<Path> uiClasses = List.of(
                Path.of("src/main/java/com/neurocenter/Main.java"),
                Path.of("src/main/java/com/neurocenter/core/MainWindow.java"),
                Path.of("src/main/java/com/neurocenter/core/DesktopPermissionPrompts.java"),
                Path.of("src/main/java/com/neurocenter/core/ThemeManager.java"),
                Path.of("src/main/java/com/neurocenter/core/WindowsStartupManager.java"),
                Path.of("src/main/java/com/neurocenter/apps/agenda/AgendaPanel.java"),
                Path.of("src/main/java/com/neurocenter/apps/agenda/AgendaApp.java"),
                Path.of("src/main/java/com/neurocenter/apps/pdfreader/PdfReaderPanel.java"),
                Path.of("src/main/java/com/neurocenter/apps/pdfreader/PdfReaderApp.java"));
        int translated = 0;
        for (Path classFile : uiClasses) {
            Matcher matcher = reference.matcher(Files.readString(classFile, StandardCharsets.UTF_8));
            while (matcher.find()) {
                String key = matcher.group(1);
                assertTrue(es.containsKey(key), "Missing ES_ES entry " + key + " from " + classFile);
                assertTrue(en.containsKey(key), "Missing EN_US entry " + key + " from " + classFile);
                assertFalse(es.getProperty(key).isEmpty(), "Empty Spanish text " + key);
                assertFalse(en.getProperty(key).isEmpty(), "Empty English text " + key);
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
