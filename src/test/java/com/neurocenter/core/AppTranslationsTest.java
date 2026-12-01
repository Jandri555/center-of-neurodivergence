package com.neurocenter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AppTranslationsTest {

    @TempDir Path temp;

    private Path createAppArchive(String... entries) throws IOException {
        Path file = temp.resolve("example.ncapp");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < entries.length; i += 2) {
                out.putNextEntry(new JarEntry("lang/" + entries[i] + ".lang"));
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }

    @Test
    void appLanguageFollowsCentralSelectorWithEsperantoFallback() throws Exception {
        Path jar = createAppArchive(
                "EO_EO", "hello=Saluton\nonlyEsperanto=Rezervo\n",
                "ES_ES", "hello=Hola\n",
                "EN_US", "hello=Hello\n",
                "GL_ES", "hello=Ola\n");
        Path overrides = temp.resolve("app-data/lang");

        assertEquals("Hola", AppTranslations.load(jar, overrides, "ES_ES").text("hello"));
        assertEquals("Hello", AppTranslations.load(jar, overrides, "EN_US").text("hello"));
        assertEquals("Ola", AppTranslations.load(jar, overrides, "GL_ES").text("hello"));
        assertEquals("Saluton", AppTranslations.load(jar, overrides, "EO_EO").text("hello"));
        assertEquals("Saluton", AppTranslations.load(jar, overrides, "FR_FR").text("hello"));
        assertEquals("Rezervo", AppTranslations.load(jar, overrides, "ES_ES").text("onlyEsperanto"));
        assertEquals("missing", AppTranslations.load(jar, overrides, "ES_ES").text("missing"));
    }

    @Test
    void perAppOverrideWinsWithoutModifyingCenterOrOtherApps() throws Exception {
        Path jar = createAppArchive(
                "EO_EO", "hello=Saluton\n",
                "EN_US", "hello=Hello\n",
                "EN_GB", "hello=Hello mate\n");
        Path overrides = temp.resolve("app-data/lang");
        Files.createDirectories(overrides);
        Files.writeString(overrides.resolve("EN_GB.lang"), "hello=Cheers!\n", StandardCharsets.UTF_8);

        assertEquals("Cheers!", AppTranslations.load(jar, overrides, "EN_GB").text("hello"));
        assertEquals("Hello", AppTranslations.load(jar, overrides, "EN_US").text("hello"));
        assertEquals("Saluton", AppTranslations.load(jar, overrides, "EO_EO").text("hello"));
        assertEquals("EO_EO", AppTranslations.normalizedCode("../bad"));
    }

    @Test
    void englishOnlyAppStillHasReadableFallback() throws Exception {
        Path jar = createAppArchive("EN_US", "hello=Hello\n");
        assertEquals("Hello", AppTranslations.load(jar, temp.resolve("missing"), "EO_EO").text("hello"));
        assertEquals("Hello", AppTranslations.load(jar, temp.resolve("missing"), "ES_ES").text("hello"));
    }
}
