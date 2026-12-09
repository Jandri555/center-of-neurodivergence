package com.neurocenter.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Almacén de secretos en archivo cifrado, para sistemas sin Credential
 * Manager de Windows (Linux).
 *
 * <p>Por qué existe: {@link WindowsCredentialVault} usa JNA contra Advapi32
 * y en Linux lanza {@code UnsupportedOperationException}, así que cualquier
 * app que guardara un secreto (por ejemplo, Aula Sync con las credenciales
 * de Moodle) fallaba siempre. Este almacén cifra cada secreto con
 * AES-256-GCM y lo guarda en un archivo bajo la carpeta de datos de la
 * aplicación ({@code <datos>/credentials/}).</p>
 *
 * <p>Cómo se protege la clave: se genera una clave maestra aleatoria de
 * 256 bits la primera vez y se guarda en {@code master.key} dentro de la
 * misma carpeta, con permisos de solo el propietario (0600). Los archivos
 * de secretos también se escriben con 0600 y de forma atómica.</p>
 *
 * <p>Límites de seguridad, hay que conocerlos: esto protege los secretos
 * frente a otros usuarios del equipo y frente a una lectura casual del
 * disco, pero NO es tan fuerte como Windows Credential Manager. La clave
 * maestra vive en el mismo disco que los secretos, así que otro proceso
 * que corra con el mismo usuario (o como root) podría leerla. Es el
 * compromiso aceptado para no añadir dependencias nativas (libsecret /
 * Secret Service) ni pedir una contraseña maestra al usuario. Si en el
 * futuro se quiere más protección, el paso natural es Secret Service o
 * una clave derivada de una frase del usuario.</p>
 *
 * <p>Los secretos guardados en Windows siguen en Credential Manager y
 * NO se migran: un secreto guardado en Windows no se puede leer en Linux
 * ni al revés. Cada sistema tiene su propio almacén.</p>
 */
public final class FileCredentialVault {

    private static final int MAX_SECRET_BYTES = 5 * 512;
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final byte[] MAGIC = {'N', 'C', 'V', '1'};
    private static final String MASTER_KEY_FILE = "master.key";
    private static final String MASTER_LOCK_FILE = "master.lock";
    private static final Object MASTER_KEY_MUTEX = new Object();
    private static final Set<PosixFilePermission> OWNER_ONLY =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    private static final Set<PosixFilePermission> OWNER_DIRECTORY =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE);

    private final Path storeDir;
    private byte[] masterKey;

    public FileCredentialVault(Path storeDir) {
        this.storeDir = storeDir;
    }

    /** Almacén por defecto: {@code <carpeta de datos>/credentials}. */
    public static FileCredentialVault defaultVault() {
        return new FileCredentialVault(AppPaths.root().resolve("credentials"));
    }

    public static void save(String appId, String key, char[] secret) {
        defaultVault().saveSecret(appId, key, secret);
    }

    /**
     * Devuelve una copia nueva del secreto, o null cuando no existe.
     * Quien lo recibe debe borrar el array cuando termine.
     */
    public static char[] load(String appId, String key) {
        return defaultVault().loadSecret(appId, key);
    }

    public static void delete(String appId, String key) {
        defaultVault().deleteSecret(appId, key);
    }

    public synchronized void saveSecret(String appId, String key, char[] secret) {
        if (secret == null || secret.length == 0) {
            throw new IllegalArgumentException(Lang.t("vault.001"));
        }
        String entry = entryName(appId, key);
        byte[] plain = encode(secret);
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            new SecureRandom().nextBytes(nonce);
            Cipher cipher = newCipher(Cipher.ENCRYPT_MODE, nonce);
            byte[] cipherText = cipher.doFinal(plain);

            byte[] file = new byte[MAGIC.length + NONCE_BYTES + cipherText.length];
            System.arraycopy(MAGIC, 0, file, 0, MAGIC.length);
            System.arraycopy(nonce, 0, file, MAGIC.length, NONCE_BYTES);
            System.arraycopy(cipherText, 0, file, MAGIC.length + NONCE_BYTES, cipherText.length);

            Path target = storeDir.resolve(entry);
            ensureStoreDir();
            Path temp = null;
            try {
                // Mode 0600 is applied during creation, before writing ciphertext.
                temp = createPrivateTemp(entry + ".tmp-");
                Files.write(temp, file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                restrictPermissions(temp, false);
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                restrictPermissions(target, false);
            } finally {
                if (temp != null) Files.deleteIfExists(temp);
                Arrays.fill(file, (byte) 0);
                Arrays.fill(cipherText, (byte) 0);
            }
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(Lang.t("vault.004"), e);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    public synchronized char[] loadSecret(String appId, String key) {
        String entry = entryName(appId, key);
        try {
            ensureStoreDir(); // Repair legacy directories mistakenly created with 0600.
        } catch (IOException e) {
            throw new UncheckedIOException(Lang.t("vault.005"), e);
        }
        Path target = storeDir.resolve(entry);
        if (Files.isSymbolicLink(target)) {
            throw new IllegalStateException(Lang.t("vault.005"));
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            restrictPermissions(target, false);
        } catch (IOException e) {
            throw new UncheckedIOException(Lang.t("vault.005"), e);
        }
        byte[] file;
        try {
            file = Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException(Lang.t("vault.005"), e);
        }
        try {
            if (file.length < MAGIC.length + NONCE_BYTES + 1
                    || !Arrays.equals(MAGIC, 0, MAGIC.length, file, 0, MAGIC.length)) {
                throw new IllegalStateException(Lang.t("vault.005"));
            }
            byte[] nonce = Arrays.copyOfRange(file, MAGIC.length, MAGIC.length + NONCE_BYTES);
            byte[] cipherText = Arrays.copyOfRange(file, MAGIC.length + NONCE_BYTES, file.length);
            Cipher cipher = newCipher(Cipher.DECRYPT_MODE, nonce);
            byte[] plain;
            try {
                plain = cipher.doFinal(cipherText);
            } catch (AEADBadTagException e) {
                // Archivo corrupto o manipulado: GCM no autentica el contenido.
                throw new IllegalStateException(Lang.t("vault.005"), e);
            }
            try {
                CharBuffer decoded = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(plain));
                char[] value = new char[decoded.remaining()];
                decoded.get(value);
                if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
                return value;
            } finally {
                Arrays.fill(plain, (byte) 0);
                Arrays.fill(cipherText, (byte) 0);
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(Lang.t("vault.005"), e);
        } finally {
            Arrays.fill(file, (byte) 0);
        }
    }

    public synchronized void deleteSecret(String appId, String key) {
        String entry = entryName(appId, key);
        try {
            ensureStoreDir();
            Files.deleteIfExists(storeDir.resolve(entry));
        } catch (IOException e) {
            throw new IllegalStateException(Lang.t("vault.007"), e);
        }
    }

    private Cipher newCipher(int mode, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(masterKey(), "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
        return cipher;
    }

    /**
     * Clave maestra: se crea una vez, aleatoria, y se guarda en disco con
     * permisos de solo el propietario. Se mantiene en memoria mientras
     * exista este almacén.
     */
    private byte[] masterKey() {
        synchronized (MASTER_KEY_MUTEX) {
            if (masterKey != null) return masterKey;
            try {
                ensureStoreDir();
                Path lockPath = storeDir.resolve(MASTER_LOCK_FILE);
                createPrivateLockFile(lockPath);
                // Across-process lock prevents concurrent first runs from producing
                // incompatible keys and making previously saved secrets unreadable.
                try (FileChannel channel = FileChannel.open(lockPath,
                            StandardOpenOption.READ, StandardOpenOption.WRITE);
                     FileLock ignored = channel.lock()) {
                    Path keyFile = storeDir.resolve(MASTER_KEY_FILE);
                    if (Files.isSymbolicLink(keyFile)) {
                        throw new IOException("Refusing symbolic link for master key");
                    }
                    if (Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                        if (!Files.isRegularFile(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                            throw new IOException("Master key is not a regular file");
                        }
                        restrictPermissions(keyFile, false);
                        byte[] stored = Files.readAllBytes(keyFile);
                        if (stored.length != KEY_BYTES) {
                            Arrays.fill(stored, (byte) 0);
                            throw new IllegalStateException(Lang.t("vault.005"));
                        }
                        masterKey = stored;
                        return masterKey;
                    }
                    byte[] generated = new byte[KEY_BYTES];
                    new SecureRandom().nextBytes(generated);
                    Path temp = null;
                    try {
                        temp = createPrivateTemp(MASTER_KEY_FILE + ".tmp-");
                        Files.write(temp, generated, StandardOpenOption.WRITE,
                                StandardOpenOption.TRUNCATE_EXISTING);
                        restrictPermissions(temp, false);
                        try {
                            Files.move(temp, keyFile, StandardCopyOption.ATOMIC_MOVE);
                        } catch (AtomicMoveNotSupportedException e) {
                            Files.move(temp, keyFile);
                        }
                        restrictPermissions(keyFile, false);
                    } catch (IOException e) {
                        Arrays.fill(generated, (byte) 0);
                        throw e;
                    } finally {
                        if (temp != null) Files.deleteIfExists(temp);
                    }
                    masterKey = generated;
                    return masterKey;
                }
            } catch (IOException e) {
                throw new UncheckedIOException(Lang.t("vault.004"), e);
            }
        }
    }

    private void ensureStoreDir() throws IOException {
        Files.createDirectories(storeDir);
        if (Files.isSymbolicLink(storeDir)) {
            throw new IOException("Refusing symbolic link for credential directory");
        }
        // Directories need +x in order to traverse and access their files.
        // This also repairs directories created as 0600 by previous builds.
        restrictPermissions(storeDir, true);
    }

    private Path createPrivateTemp(String prefix) throws IOException {
        if (supportsPosix(storeDir)) {
            return Files.createTempFile(storeDir, prefix, ".tmp",
                    PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        }
        if (isLinux()) throw new IOException("Cannot guarantee private POSIX file permissions");
        return Files.createTempFile(storeDir, prefix, ".tmp");
    }

    private void createPrivateLockFile(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Refusing symbolic link for lock");
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (supportsPosix(storeDir)) {
                    Files.createFile(path, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
                } else {
                    if (isLinux()) throw new IOException("Cannot create private lock file");
                    Files.createFile(path);
                }
            } catch (FileAlreadyExistsException concurrentCreation) {
                // Another process created the same lock; validate it before use.
            }
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(path)) {
            throw new IOException("Invalid credential lock file");
        }
        restrictPermissions(path, false);
    }

    private static boolean supportsPosix(Path path) throws IOException {
        return Files.getFileStore(path).supportsFileAttributeView("posix");
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    private static void restrictPermissions(Path path, boolean directory) throws IOException {
        if (supportsPosix(path)) {
            Files.setPosixFilePermissions(path, directory ? OWNER_DIRECTORY : OWNER_ONLY);
        } else if (isLinux()) {
            // On Linux never silently ignore a failure to enforce owner-only access.
            throw new IOException("POSIX file permissions unavailable for credentials");
        }
    }

    private static String entryName(String appId, String key) {
        if (appId == null || !appId.matches("[A-Za-z0-9._-]{1,120}")) {
            throw new IllegalArgumentException(Lang.t("vault.008"));
        }
        if (key == null || !key.matches("[A-Za-z0-9._-]{1,120}")) {
            throw new IllegalArgumentException(Lang.t("vault.009"));
        }
        return appId + "__" + key + ".vault";
    }

    private static byte[] encode(char[] secret) {
        ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(secret));
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new IllegalArgumentException(Lang.t("vault.002"), e);
        }
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
        if (bytes.length == 0 || bytes.length > MAX_SECRET_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            throw new IllegalArgumentException(Lang.t("vault.003"));
        }
        return bytes;
    }
}
