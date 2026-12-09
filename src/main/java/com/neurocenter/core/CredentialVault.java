package com.neurocenter.core;

import java.util.Locale;

/**
 * Almacén de secretos de NeuroCenter, con un backend por sistema operativo.
 *
 * <p>Windows usa Credential Manager a través de
 * {@link WindowsCredentialVault}. Linux usa un almacén en archivo cifrado
 * con AES-256-GCM ({@link FileCredentialVault}), porque Credential Manager
 * no existe fuera de Windows y antes cualquier intento de guardar o leer
 * un secreto en Linux fallaba con {@code UnsupportedOperationException}.
 * Otros sistemas operativos no tienen backend y dan un error claro.</p>
 *
 * <p>Las apps solo ven esta clase: {@code MainWindow} y el resto del
 * código no tienen que comprobar el sistema operativo.</p>
 */
public final class CredentialVault {

    private CredentialVault() {}

    /** Nombre del backend activo: {@code "windows"} o {@code "file"}. */
    public static String backend() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "windows";
        if (os.contains("linux")) return "file";
        throw new UnsupportedOperationException(Lang.t("vault.011"));
    }

    public static void save(String appId, String key, char[] secret) {
        switch (backend()) {
            case "windows" -> WindowsCredentialVault.save(appId, key, secret);
            case "file" -> FileCredentialVault.save(appId, key, secret);
            default -> throw new UnsupportedOperationException(Lang.t("vault.011"));
        }
    }

    /**
     * Devuelve una copia nueva del secreto, o null cuando no existe.
     * Quien lo recibe debe borrar el array cuando termine.
     */
    public static char[] load(String appId, String key) {
        switch (backend()) {
            case "windows": return WindowsCredentialVault.load(appId, key);
            case "file": return FileCredentialVault.load(appId, key);
            default: throw new UnsupportedOperationException(Lang.t("vault.011"));
        }
    }

    public static void delete(String appId, String key) {
        switch (backend()) {
            case "windows" -> WindowsCredentialVault.delete(appId, key);
            case "file" -> FileCredentialVault.delete(appId, key);
            default -> throw new UnsupportedOperationException(Lang.t("vault.011"));
        }
    }
}
