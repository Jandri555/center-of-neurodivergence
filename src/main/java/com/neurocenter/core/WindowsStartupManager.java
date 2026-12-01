package com.neurocenter.core;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Controls the current user's Windows logon startup entry, without admin rights.
 * Only the NeuroCenter value under HKCU Run is modified; no other startup
 * entries are touched and no background startup is registered automatically.
 */
public final class WindowsStartupManager {
    private static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String VALUE_NAME = AppInfo.NAME;
    private static final int TIMEOUT_SECONDS = 8;

    private WindowsStartupManager() {}

    public static boolean isWindows() {
        return System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT).contains("win");
    }

    /** True when launched from an installed Windows executable, not a bare JAR. */
    public static boolean hasInstalledLauncher() {
        return isWindows() && WindowsShortcutManager.applicationExecutable() != null;
    }

    /** Reads the actual Windows registration rather than a cached preference. */
    public static boolean isEnabled() throws IOException {
        if (!isWindows()) return false;
        Path executable = WindowsShortcutManager.applicationExecutable();
        if (executable == null) return false;
        return matchesRegistration(readRunValue(), executable);
    }

    /** Adds or removes the value for the current user. Changes take effect on next logon. */
    public static void setEnabled(boolean enabled) throws IOException {
        if (!isWindows()) {
            throw new IOException(Lang.t("startup.001"));
        }

        if (enabled) {
            Path executable = WindowsShortcutManager.applicationExecutable();
            if (executable == null) {
                throw new IOException(Lang.t("startup.002")
                        + Lang.t("startup.003"));
            }
            CommandResult result = runReg("add", RUN_KEY, "/v", VALUE_NAME, "/t", "REG_SZ",
                    "/d", startupCommand(executable), "/f");
            if (result.exitCode() != 0) {
                throw new IOException(Lang.t("startup.004") + result.output());
            }
            if (!isEnabled()) {
                throw new IOException(Lang.t("startup.005"));
            }
        } else {
            if (readRunValue() == null) return;
            CommandResult result = runReg("delete", RUN_KEY, "/v", VALUE_NAME, "/f");
            if (result.exitCode() != 0) {
                throw new IOException(Lang.t("startup.006") + result.output());
            }
            if (readRunValue() != null) {
                throw new IOException(Lang.t("startup.007"));
            }
        }
    }

    /** Pure helpers permit tests on Linux as well as on Windows. */
    static String startupCommand(Path executable) {
        return "\"" + executable + "\" --background";
    }

    static boolean matchesRegistration(String registered, Path executable) {
        return registered != null && registered.trim().equalsIgnoreCase(startupCommand(executable));
    }

    /** Extracts REG_SZ value data, preserving spaces inside the quoted executable. */
    static String parseRegistryOutput(String output) {
        if (output == null) return null;
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith(VALUE_NAME + " ") && !trimmed.startsWith(VALUE_NAME + "\t")) {
                continue;
            }
            int type = trimmed.indexOf("REG_SZ");
            if (type < 0) return null;
            return trimmed.substring(type + "REG_SZ".length()).trim();
        }
        return null;
    }

    private static String readRunValue() throws IOException {
        CommandResult result = runReg("query", RUN_KEY, "/v", VALUE_NAME);
        // Missing value is a normal state (reg.exe exits with 1).
        if (result.exitCode() != 0) return null;
        return parseRegistryOutput(result.output());
    }

    private static CommandResult runReg(String... args) throws IOException {
        String[] command = new String[args.length + 1];
        command[0] = "reg.exe";
        System.arraycopy(args, 0, command, 1, args.length);

        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException(Lang.t("startup.008"));
            }
            String output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset()).trim();
            return new CommandResult(process.exitValue(), output);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException(Lang.t("startup.009"), ex);
        }
    }

    private record CommandResult(int exitCode, String output) {}
}
