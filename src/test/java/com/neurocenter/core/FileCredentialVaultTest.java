package com.neurocenter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FileCredentialVaultTest {

    // Secreto solo de prueba: nunca una credencial real.
    private static final String APP_ID = "test.vault";
    private static final String KEY = "secreto-prueba";
    private static final char[] SECRET = "s3cr3to-de-prueba".toCharArray();

    @Test
    void saveAndLoadRoundTrip(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        vault.saveSecret(APP_ID, KEY, SECRET);
        char[] loaded = vault.loadSecret(APP_ID, KEY);

        assertNotNull(loaded);
        assertArrayEquals(SECRET, loaded);
        Arrays.fill(loaded, '\0');
    }

    @Test
    void overwriteReplacesSecret(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        vault.saveSecret(APP_ID, KEY, "primero".toCharArray());
        vault.saveSecret(APP_ID, KEY, "segundo".toCharArray());

        assertArrayEquals("segundo".toCharArray(), vault.loadSecret(APP_ID, KEY));
    }

    @Test
    void deleteRemovesSecret(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        vault.saveSecret(APP_ID, KEY, SECRET);
        vault.deleteSecret(APP_ID, KEY);

        assertNull(vault.loadSecret(APP_ID, KEY));
    }

    @Test
    void loadMissingSecretReturnsNull(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        assertNull(vault.loadSecret(APP_ID, "no-existe"));
    }

    @Test
    void deleteMissingSecretIsNoop(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        assertDoesNotThrow(() -> vault.deleteSecret(APP_ID, "no-existe"));
    }

    @Test
    void emptySecretIsRejected(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        assertThrows(IllegalArgumentException.class,
                () -> vault.saveSecret(APP_ID, KEY, new char[0]));
    }

    @Test
    void invalidAppIdAndKeyAreRejected(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);

        assertThrows(IllegalArgumentException.class,
                () -> vault.saveSecret("app/id", KEY, SECRET));
        assertThrows(IllegalArgumentException.class,
                () -> vault.saveSecret(APP_ID, "clave con espacios", SECRET));
    }

    @Test
    void oversizedSecretIsRejected(@TempDir Path dir) {
        FileCredentialVault vault = new FileCredentialVault(dir);
        char[] huge = new char[5 * 512 + 1];
        Arrays.fill(huge, 'x');

        assertThrows(IllegalArgumentException.class,
                () -> vault.saveSecret(APP_ID, KEY, huge));
    }

    @Test
    void storedSecretIsNotPlaintext(@TempDir Path dir) throws IOException {
        FileCredentialVault vault = new FileCredentialVault(dir);

        vault.saveSecret(APP_ID, KEY, SECRET);

        byte[] stored = Files.readAllBytes(dir.resolve(APP_ID + "__" + KEY + ".vault"));
        String storedText = new String(stored, StandardCharsets.UTF_8);
        assertFalse(storedText.contains("s3cr3to-de-prueba"),
                "El secreto no debe quedar en claro en el archivo");
    }

    @Test
    void tamperedFileFailsToLoad(@TempDir Path dir) throws IOException {
        FileCredentialVault vault = new FileCredentialVault(dir);
        vault.saveSecret(APP_ID, KEY, SECRET);

        Path file = dir.resolve(APP_ID + "__" + KEY + ".vault");
        byte[] stored = Files.readAllBytes(file);
        stored[stored.length - 1] ^= 0xFF;
        Files.write(file, stored);

        assertThrows(IllegalStateException.class, () -> vault.loadSecret(APP_ID, KEY));
    }

    @Test
    void masterKeyFileIsOwnerOnlyOnPosix(@TempDir Path dir) throws IOException {
        FileCredentialVault vault = new FileCredentialVault(dir);
        vault.saveSecret(APP_ID, KEY, SECRET);

        Path keyFile = dir.resolve("master.key");
        assertTrue(Files.isRegularFile(keyFile));
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(keyFile);
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms);
        } catch (UnsupportedOperationException e) {
            // Sistemas sin permisos POSIX: no se puede comprobar, no es un fallo.
        }
    }

    @Test
    void twoVaultsOnSameDirShareSecrets(@TempDir Path dir) {
        new FileCredentialVault(dir).saveSecret(APP_ID, KEY, SECRET);

        // Una segunda instancia (otro arranque de la app) lee el mismo secreto.
        char[] loaded = new FileCredentialVault(dir).loadSecret(APP_ID, KEY);
        assertArrayEquals(SECRET, loaded);
    }
}
