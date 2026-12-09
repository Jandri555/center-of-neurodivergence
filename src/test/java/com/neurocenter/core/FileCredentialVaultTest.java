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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

    private static boolean posix(Path path) throws IOException {
        return Files.getFileStore(path).supportsFileAttributeView("posix");
    }

    @Test
    void directoryIsTraversableAndFilesArePrivate(@TempDir Path dir) throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(posix(dir));
        FileCredentialVault vault = new FileCredentialVault(dir);
        vault.saveSecret(APP_ID, KEY, SECRET);
        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE),
                Files.getPosixFilePermissions(dir), "Credential directory must be 0700");
        for (String file : new String[]{"master.key", "master.lock", APP_ID + "__" + KEY + ".vault"}) {
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                    Files.getPosixFilePermissions(dir.resolve(file)),
                    file + " must be 0600");
        }
    }

    @Test
    void repairsDirectoryFromOldReleaseWithoutLosingSecrets(@TempDir Path dir) throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(posix(dir));
        FileCredentialVault vault = new FileCredentialVault(dir);
        vault.saveSecret(APP_ID, KEY, SECRET);
        // Old versions incorrectly removed the execute permission.
        Files.setPosixFilePermissions(dir,
                Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        assertArrayEquals(SECRET, new FileCredentialVault(dir).loadSecret(APP_ID, KEY));
        assertTrue(Files.getPosixFilePermissions(dir).contains(PosixFilePermission.OWNER_EXECUTE));
        assertTrue(Files.isRegularFile(dir.resolve("master.key")));
    }

    @Test
    void differentVaultInstancesShareOneMasterKeyUnderConcurrency(@TempDir Path dir) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> first = workers.submit(() -> {
                try { start.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                new FileCredentialVault(dir).saveSecret(APP_ID, "a", SECRET);
            });
            Future<?> second = workers.submit(() -> {
                try { start.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                new FileCredentialVault(dir).saveSecret(APP_ID, "b", SECRET);
            });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            FileCredentialVault verify = new FileCredentialVault(dir);
            assertArrayEquals(SECRET, verify.loadSecret(APP_ID, "a"));
            assertArrayEquals(SECRET, verify.loadSecret(APP_ID, "b"));
        } finally {
            workers.shutdownNow();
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
