package com.neurocenter.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WindowsStartupManagerTest {
    private static final Path INSTALLED_EXE = Path.of(
            "C:\\Users\\Usuario\\AppData\\Local\\Center of Neurodivergence\\Center of Neurodivergence.exe");

    @Test
    void startupCommandQuotesSpacesAndAddsBackgroundFlag() {
        assertEquals("\\\"" + INSTALLED_EXE + "\\\" --background",
                WindowsStartupManager.startupCommand(INSTALLED_EXE));
        assertTrue(WindowsStartupManager.matchesRegistration(
                WindowsStartupManager.startupCommand(INSTALLED_EXE), INSTALLED_EXE));
        assertFalse(WindowsStartupManager.matchesRegistration(
                "\\\"" + INSTALLED_EXE + "\\\"", INSTALLED_EXE),
                "La entrada antigua sin --background no debe figurar como activa.");
    }

    @Test
    void readsRegistryValueWithoutDestroyingQuotedSpaces() {
        String expected = WindowsStartupManager.startupCommand(INSTALLED_EXE);
        String output = "HKEY_CURRENT_USER\\\\Software\\\\Microsoft\\\\Windows\\\\CurrentVersion\\\\Run\\n"
                + "    Center of Neurodivergence    REG_SZ    " + expected + "\\n";
        assertEquals(expected, WindowsStartupManager.parseRegistryOutput(output));
    }

    @Test
    void ignoresOtherRegistryValuesAndStaleInstallPaths() {
        assertNull(WindowsStartupManager.parseRegistryOutput(
                "HKEY_CURRENT_USER\\\\Software\\\\Microsoft\\\\Windows\\\\CurrentVersion\\\\Run\\n"
                + "    Another Program    REG_SZ    something\\n"));
        assertFalse(WindowsStartupManager.matchesRegistration(
                "\\\"C:\\OldInstall\\Center of Neurodivergence.exe\\\" --background", INSTALLED_EXE));
    }
}
