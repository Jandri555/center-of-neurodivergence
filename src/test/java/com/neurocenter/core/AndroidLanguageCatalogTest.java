package com.neurocenter.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Ensures Android translations stay complete even when building only the desktop module. */
class AndroidLanguageCatalogTest {

    private static Properties load(Path path) throws IOException {
        Properties p = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            p.load(reader);
        }
        return p;
    }

    @Test
    void allAndroidOverlayLanguagesHaveIdenticalNonemptyKeys() throws IOException {
        List<String> codes = List.of("ES_ES", "EN_US", "GL_ES", "EO_EO");
        Properties spanish = load(Path.of("android/app/src/main/assets/mobile-lang/ES_ES.lang"));
        Set<String> expected = spanish.stringPropertyNames();
        assertTrue(expected.size() > 300, "The Android catalog must not be truncated");
        for (String code : codes) {
            Properties values = load(Path.of("android/app/src/main/assets/mobile-lang/" + code + ".lang"));
            assertEquals(expected, values.stringPropertyNames(), "Android locale " + code);
            for (String key : expected) {
                assertFalse(values.getProperty(key).isEmpty(), code + " missing text for " + key);
            }
        }
    }

    @Test
    void androidSourcesNeverReferenceMissingCatalogKeys() throws IOException {
        Properties android = load(Path.of("android/app/src/main/assets/mobile-lang/ES_ES.lang"));
        Properties shared = load(Path.of("src/main/resources/lang/ES_ES.lang"));
        int references = 0;
        try (Stream<Path> paths = Files.walk(Path.of("android/app/src/main/java"))) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                    // Explicit AndroidLang.t()/format() calls must refer to an existing key.
                    for (String method : List.of("AndroidLang.t(", "AndroidLang.format(")) {
                        int offset = 0;
                        while ((offset = line.indexOf(method, offset)) >= 0) {
                            int firstQuote = line.indexOf('"', offset + method.length());
                            int lastQuote = firstQuote < 0 ? -1 : line.indexOf('"', firstQuote + 1);
                            if (lastQuote > firstQuote) {
                                String key = line.substring(firstQuote + 1, lastQuote);
                                if (key.matches("[A-Za-z0-9._]+")) {
                                    assertTrue(android.containsKey(key) || shared.containsKey(key),
                                            "Missing key " + key + " referenced in " + path);
                                    references++;
                                }
                            }
                            offset += method.length();
                        }
                    }
                    // Stable error codes from validators are localized at the UI boundary.
                    int from = 0;
                    while ((from = line.indexOf('"', from)) >= 0) {
                        int to = line.indexOf('"', from + 1);
                        if (to < 0) break;
                        String value = line.substring(from + 1, to);
                        String key = value.endsWith("|") ? value.substring(0, value.length() - 1) : value;
                        if ((key.startsWith("mobile.") || key.startsWith("android.lang."))
                                && key.matches("[A-Za-z0-9._]+")) {
                            assertTrue(android.containsKey(key) || shared.containsKey(key),
                                    "Missing stable Android key " + key + " in " + path);
                        }
                        from = to + 1;
                    }
                }
            }
        }
        assertTrue(references > 180, "Android source reference scan unexpectedly small");
    }
}
