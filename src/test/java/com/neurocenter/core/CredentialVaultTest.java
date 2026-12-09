package com.neurocenter.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * La fachada elige el backend según el sistema operativo. En Linux debe
 * usar el almacén en archivo y guardar/leer un secreto de prueba sin el
 * UnsupportedOperationException que daba antes el vault de Windows.
 */
class CredentialVaultTest {

    private static final boolean IS_LINUX =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @Test
    void linuxUsesFileBackend() {
        assumeTrue(IS_LINUX, "Solo aplicable en Linux");

        assertEquals("file", CredentialVault.backend());
    }

    @Test
    void linuxSaveAndLoadTestSecretWithoutError() {
        assumeTrue(IS_LINUX, "Solo aplicable en Linux");
        // Secreto solo de prueba: nunca una credencial real.
        String appId = "test.vault";
        String key = "prueba-fachada";
        char[] secret = "secreto-de-prueba-fachada".toCharArray();
        try {
            CredentialVault.save(appId, key, secret);
            char[] loaded = CredentialVault.load(appId, key);
            assertNotNull(loaded);
            assertArrayEquals(secret, loaded);
            Arrays.fill(loaded, '\0');
        } finally {
            CredentialVault.delete(appId, key);
            assertNull(CredentialVault.load(appId, key));
        }
    }

    @Test
    void windowsVaultStillRefusesDirectCallsOutsideWindows() {
        assumeTrue(!IS_WINDOWS, "Solo aplicable fuera de Windows");

        // El vault de Windows no cambia: llamado directamente sigue
        // rechazando fuera de Windows. Quien debe usarse es CredentialVault.
        assertThrows(UnsupportedOperationException.class,
                () -> WindowsCredentialVault.save("test.vault", "x", "y".toCharArray()));
        assertThrows(UnsupportedOperationException.class,
                () -> WindowsCredentialVault.load("test.vault", "x"));
        assertThrows(UnsupportedOperationException.class,
                () -> WindowsCredentialVault.delete("test.vault", "x"));
    }
}
