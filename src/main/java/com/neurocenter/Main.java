package com.neurocenter;

import com.neurocenter.core.Lang;
import com.neurocenter.core.EsperantoButtonHints;
import com.neurocenter.core.AppPaths;
import com.neurocenter.core.MainWindow;
import com.neurocenter.core.NeuroCenterSecurity;
import com.neurocenter.core.PropertiesStore;
import com.neurocenter.core.SingleInstance;
import com.neurocenter.core.ThemeManager;
import com.formdev.flatlaf.FlatLaf;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

public final class Main {

    public static void main(String[] args) {
        // Intended for a Windows Startup-folder shortcut: leave Agenda
        // running in the tray without showing the main window.
        final boolean backgroundStartup = args.length == 1
                && "--background".equalsIgnoreCase(args[0]);
        final Path requestedNcapp = args.length == 1
                && args[0].toLowerCase(Locale.ROOT).endsWith(".ncapp")
                ? Path.of(args[0]).toAbsolutePath().normalize() : null;
        // La comprobación se realiza antes de tocar carpetas o datos. Una
        // segunda ejecución solo activa la instancia existente y termina aquí.
        final SingleInstance singleInstance;
        try {
            singleInstance = SingleInstance.acquireOrActivate(
                    AppPaths.root(), requestedNcapp, !backgroundStartup);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(null,
                    Lang.t("main.001")
                            + ex.getMessage(),
                    Lang.t("main.002"), JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (singleInstance == null) return;

        // Activar la política antes de que AppLoader descubra o ejecute JAR externos.
        try {
            NeuroCenterSecurity.install();
        } catch (Exception ex) {
            singleInstance.close();
            JOptionPane.showMessageDialog(null,
                    Lang.t("main.003")
                            + ex.getMessage(),
                    Lang.t("main.002"), JOptionPane.ERROR_MESSAGE);
            return;
        }

        // Solo la instancia principal prepara carpetas y procesa tareas pendientes.
        AppPaths.ensureDirectories();

        // Modo de diagnóstico sin interfaz gráfica, utilizado por CI para verificar
        // que Java 21 activa la política y bloquea operaciones de una app simulada.
        if (args.length == 1 && "--security-self-test".equals(args[0])) {
            try {
                NeuroCenterSecurity.runSelfTest();
                System.out.println("SECURITY SELF-TEST: OK");
                singleInstance.close();
                return;
            } catch (Exception ex) {
                ex.printStackTrace(System.err);
                singleInstance.close();
                System.exit(1);
                return;
            }
        }

        Runtime.getRuntime().addShutdownHook(
                new Thread(singleInstance::close, "single-instance-shutdown"));

        PropertiesStore settings = new PropertiesStore(AppPaths.root().resolve("settings.properties"));
        // The user-selected language takes precedence over the Windows display locale.
        Lang.configure(settings.get("language", "SYSTEM"));
        String themeId = settings.get("theme", "light");

        SwingUtilities.invokeLater(() -> {
            try {
                ThemeManager.apply(themeId);
            } catch (IllegalArgumentException ex) {
                // Puede ocurrir si la preferencia procede de otro dispositivo
                // y apunta a un tema solo móvil.
                settings.put("theme", "light");
                ThemeManager.apply("light");
                if (backgroundStartup) {
                    System.err.println(Lang.t("main.004")
                            + ex.getMessage());
                } else {
                    JOptionPane.showMessageDialog(null, ex.getMessage()
                                    + Lang.t("main.005"),
                            Lang.t("main.006"), JOptionPane.ERROR_MESSAGE);
                }
            }

            // En Windows 10/11, FlatLaf dibuja la barra de título con el tema
            // de la aplicación y conserva el borde nativo para redimensionar,
            // ajustar ventanas a los bordes y usar las animaciones del sistema.
            // Activarlo antes de crear cualquier JFrame o JDialog.
            if (FlatLaf.supportsNativeWindowDecorations()) {
                JFrame.setDefaultLookAndFeelDecorated(true);
                JDialog.setDefaultLookAndFeelDecorated(true);
            }

            // Botones de los diálogos en español
            UIManager.put("OptionPane.okButtonText", Lang.t("main.007"));
            UIManager.put("OptionPane.cancelButtonText", Lang.t("main.008"));
            UIManager.put("OptionPane.yesButtonText", Lang.t("main.009"));
            UIManager.put("OptionPane.noButtonText", Lang.t("main.010"));
            // Passive English explanations over Esperanto buttons after 5 s.
            EsperantoButtonHints.install();
            MainWindow window = new MainWindow(settings, backgroundStartup);
            // Do not briefly show and hide: Windows Startup must never flash
            // a window. Fall back to the normal UI if the tray is unavailable.
            if (!backgroundStartup || !window.hasTrayIcon()) {
                window.setVisible(true);
            }
            // El controlador de activación se registra tras crear la ventana.
            // Si llegó una orden
            // durante el arranque, SingleInstance la entrega en este momento.
            singleInstance.setActivationHandler(window::activateFromAnotherLaunch);
            singleInstance.setNcappOpenHandler(window::installNcapp);
            if (requestedNcapp != null) window.installNcapp(requestedNcapp);
        });
    }
}
