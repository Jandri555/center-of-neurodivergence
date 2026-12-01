package com.neurocenter.apps.agenda;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.app.PendingIntent;
import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.net.Uri;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.graphics.drawable.ColorDrawable;
import com.neurocenter.core.MobileDashboard;
import com.neurocenter.core.AndroidLang;
import com.neurocenter.api.NeuroCenterLocale;
import com.neurocenter.core.MobileAppShortcuts;
import com.neurocenter.core.AndroidExternalApps;

import java.io.IOException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.neurocenter.core.NcappManager;
import com.neurocenter.core.NcappPermissionStore;
import com.neurocenter.core.NcappWorkerService;
import com.neurocenter.api.INcappWorker;
import com.neurocenter.api.IJava21Probe;
import com.neurocenter.core.Java21ProbeService;
import com.neurocenter.core.NcappUiController;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import com.neurocenter.api.NeuroCenterCapabilities;

import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Primera versión móvil de Agenda. Comparte AgendaStore y el historial de
 * operaciones con la aplicación de escritorio.
 */
public final class MainActivity extends Activity {

    private AgendaStore store;
    private LinearLayout content;
    private TextView pageTitle;
    private FrameLayout hostContent;
    private View agendaScreen;
    private Button openAppsButton;
    private boolean agendaOpened;
    private boolean showingAgenda;
    private boolean calendarView;
    private YearMonth month = YearMonth.now();
    private LocalDate selectedDate = LocalDate.now();

    private static final int REQUEST_BT_PERMISSIONS = 7101;
    private static final int REQUEST_ENABLE_BT = 7102;
    private static final int REQUEST_DISCOVERABLE = 7103;
    private static final int REQUEST_NOTIFICATION_PERMISSION = 7105;
    private static final int REQUEST_NCAPP = 7310;
    private static final int REQUEST_LANGUAGE_FILE = 7311;
    private static final int DISCOVERABLE_SECONDS = 300;
    private static final String ACTION_USB_PERMISSION =
            "com.neurocenter.action.USB_ACCESSORY_PERMISSION";
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();
    private BluetoothAdapter bluetoothAdapter;
    private boolean bluetoothReceiverRegistered;

    private final BroadcastReceiver bluetoothServiceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (BluetoothSyncService.ACTION_STATUS.equals(intent.getAction())) {
                String status = intent.getStringExtra(BluetoothSyncService.EXTRA_STATUS);
                if (status != null && syncStatus != null) syncStatus.setText(AndroidLang.tr(MainActivity.this, status));
                updateBluetoothControls(intent.getBooleanExtra(
                        BluetoothSyncService.EXTRA_ACTIVE, false));
                updateLinkedDevices();
            } else if (BluetoothSyncService.ACTION_DATA_CHANGED.equals(intent.getAction())) {
                refresh();
            }
        }
    };
    private Button bluetoothButton;
    private Button usbButton;
    private TextView syncStatus;
    private TextView linkedDevicesStatus;
    private ParcelFileDescriptor usbAccessoryDescriptor;
    private volatile boolean usbSyncActive;
    private boolean usbReceiverRegistered;
    private boolean usbPermissionPending;
    private final ExecutorService ncappExecutor = Executors.newSingleThreadExecutor();

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERMISSION.equals(intent.getAction())) return;
            usbPermissionPending = false;
            UsbAccessory accessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && accessory != null) {
                openUsbAccessory(accessory);
            } else {
                Toast.makeText(MainActivity.this,
                        AndroidLang.tr(MainActivity.this, "No se ha concedido acceso al accesorio USB."), Toast.LENGTH_LONG).show();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            store = ((AgendaApplication) getApplication()).getAgendaStore();
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo abrir la agenda: ") + ex.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        registerUsbPermissionReceiver();
        buildHostScreen();
        MobileAppShortcuts.refresh(this);
        refresh();
        updateBluetoothControls(BluetoothSyncService.isRunning());
        // The Bluetooth listener is started onResume, when Android considers
        // this Activity visible and allows foreground-service launches.
        handleNcappIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleNcappIntent(intent);
    }

    private void handleNcappIntent(Intent intent) {
        if (intent == null) return;
        if (MobileAppShortcuts.ACTION_OPEN.equals(intent.getAction())) {
            String appId = intent.getStringExtra(MobileAppShortcuts.EXTRA_APP_ID);
            if (MobileAppShortcuts.AGENDA_ID.equals(appId)) {
                showAgenda();
            } else if (appId != null) {
                openNcappById(appId);
            }
            return;
        }
        Uri source = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            source = intent.getData();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            source = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (source == null || !"content".equalsIgnoreCase(source.getScheme())) return;
        String fileName = source.getLastPathSegment();
        try (Cursor cursor = getContentResolver().query(source,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) fileName = cursor.getString(0);
        } catch (RuntimeException ignored) {
            // Algunos proveedores no ofrecen metadatos; se valida el propio paquete.
        }
        if (fileName == null
                || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".ncapp")) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Solo se pueden instalar archivos .ncapp."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        // The file is inspected first; the following dialog shows the actual
        // app ID and version and offers Install or Update as appropriate.
        installNcapp(source);
    }

    private void buildHostScreen() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(0xFF0C1424);
        // Android 15+ draws apps behind system bars by default. Keep the header
        // below the status icons and controls above the gesture navigation bar.
        if (Build.VERSION.SDK_INT >= 35) {
            shell.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.statusBars()
                                | android.view.WindowInsets.Type.navigationBars());
                view.setPadding(0, bars.top, 0, bars.bottom);
                return insets;
            });
        }
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(14), dp(10), dp(14), dp(10));
        toolbar.setBackgroundColor(0xFF111E31);

        TextView brand = text("N  NEUROCENTER", 16, true);
        brand.setTextColor(0xFFF4FAFF);
        brand.setOnClickListener(v -> showHome());
        toolbar.addView(brand, new LinearLayout.LayoutParams(0, dp(50), 1f));
        brand.setGravity(Gravity.CENTER_VERTICAL);

        Button home = button("Inicio");
        home.setOnClickListener(v -> showHome());
        toolbar.addView(home, new LinearLayout.LayoutParams(dp(78), dp(42)));
        openAppsButton = button("Abiertas ▾");
        openAppsButton.setOnClickListener(this::showOpenAppsMenu);
        toolbar.addView(openAppsButton, new LinearLayout.LayoutParams(dp(118), dp(42)));
        Button settings = button("⚙");
        settings.setContentDescription(AndroidLang.t(this, "android.lang.settings"));
        settings.setOnClickListener(v -> showLanguageSettings());
        toolbar.addView(settings, new LinearLayout.LayoutParams(dp(52), dp(42)));
        shell.addView(toolbar);
        hostContent = new FrameLayout(this);
        shell.addView(hostContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(shell);
        showHome();
    }

    /**
     * The choice is GLOBAL, stored in the same preference the mobile app
     * contexts and isolated .ncapp language capability already consult.
     */
    private void showLanguageSettings() {
        List<AndroidLang.LanguageOption> options = AndroidLang.availableLanguages(this);
        Spinner selector = new Spinner(this);
        ArrayAdapter<AndroidLang.LanguageOption> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, options);
        selector.setAdapter(adapter);
        String chosen = getSharedPreferences(NeuroCenterLocale.PREFERENCES, MODE_PRIVATE)
                .getString(NeuroCenterLocale.LANGUAGE, "SYSTEM");
        int selected = 0;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).code().equalsIgnoreCase(chosen)) { selected = i; break; }
        }
        selector.setSelection(selected);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(4));
        form.addView(text(AndroidLang.t(this, "android.lang.description"), 14, false));
        form.addView(selector);

        new AlertDialog.Builder(this)
                .setTitle(AndroidLang.t(this, "android.lang.settings"))
                .setView(form)
                .setNeutralButton(AndroidLang.t(this, "android.lang.import"),
                        (dialog, index) -> selectLanguageFile())
                .setNegativeButton(AndroidLang.tr(this, "Cancelar"), null)
                .setPositiveButton(AndroidLang.tr(this, "Guardar"), (dialog, index) -> {
                    AndroidLang.LanguageOption value =
                            (AndroidLang.LanguageOption) selector.getSelectedItem();
                    if (value == null || value.code().equalsIgnoreCase(chosen)) return;
                    getSharedPreferences(NeuroCenterLocale.PREFERENCES, MODE_PRIVATE)
                            .edit().putString(NeuroCenterLocale.LANGUAGE, value.code()).commit();
                    AndroidLang.reload();
                    if (BluetoothSyncService.isRunning()) {
                        startService(new Intent(this, BluetoothSyncService.class)
                                .setAction(BluetoothSyncService.ACTION_LANGUAGE_CHANGED));
                    }
                    // Recreate host screens and open .ncapp sessions with
                    // the newly selected locale; no Android process restart.
                    recreate();
                })
                .show();
    }

    private void selectLanguageFile() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(picker, REQUEST_LANGUAGE_FILE);
    }

    private void showHome() {
        if (hostContent == null) return;
        showingAgenda = false;
        List<NcappManager.InstalledApp> apps;
        try { apps = NcappManager.list(this); }
        catch (IOException error) {
            apps = List.of();
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudieron cargar las apps: ") + error.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
        View home = MobileDashboard.create(this, apps, AndroidExternalApps.discover(this),
                new MobileDashboard.Actions() {
                    @Override public void openAgenda() { showAgenda(); }
                    @Override public void openNcapp(NcappManager.InstalledApp app) { MainActivity.this.openNcapp(app); }
                    @Override public void openNative(AndroidExternalApps.InstalledApp app) {
                        try { AndroidExternalApps.launch(MainActivity.this, app); }
                        catch (RuntimeException error) {
                            Toast.makeText(MainActivity.this, AndroidLang.tr(MainActivity.this, "No se pudo abrir: ") + error.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                    @Override public void pin(String id, String name) { pinToAndroidHome(id, name); }
                    @Override public void install() { selectExternalAppPackage(); }
                    @Override public void manage() { showExternalApps(); }
                    @Override public void permissions() { showExternalAppPermissions(); }
                    @Override public void diagnostics() { probeJava21Runtime(); }
                });
        hostContent.removeAllViews();
        hostContent.addView(home);
        refreshOpenAppsLabel();
    }

    private void showAgenda() {
        if (hostContent == null) return;
        if (agendaScreen == null) agendaScreen = buildAgendaScreen();
        showingAgenda = true;
        agendaOpened = true;
        hostContent.removeAllViews();
        hostContent.addView(agendaScreen);
        MobileAppShortcuts.recordUse(this, MobileAppShortcuts.AGENDA_ID);
        refresh();
        updateBluetoothControls(BluetoothSyncService.isRunning());
        refreshOpenAppsLabel();
    }

    private void openNcapp(NcappManager.InstalledApp app) {
        NcappUiController.open(this, app);
        MobileAppShortcuts.recordUse(this, app.id());
        refreshOpenAppsLabel();
    }

    private void openNcappById(String appId) {
        try {
            for (NcappManager.InstalledApp installed : NcappManager.list(this)) {
                if (installed.id().equals(appId)) {
                    openNcapp(installed);
                    return;
                }
            }
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "La aplicación ya no está instalada."),
                    Toast.LENGTH_LONG).show();
        } catch (IOException error) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo abrir la app: ") + error.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void pinToAndroidHome(String id, String name) {
        if (!MobileAppShortcuts.requestHomeShortcut(this, id, name)) {
            new AlertDialog.Builder(this)
                    .setTitle(AndroidLang.tr(MainActivity.this, "Acceso directo no disponible"))
                    .setMessage(AndroidLang.tr(MainActivity.this, "El lanzador de Android no permite fijar iconos automáticamente. ")
                            + AndroidLang.tr(MainActivity.this, "Puedes mantener pulsado NeuroCenter y usar sus accesos rápidos."))
                    .setPositiveButton(AndroidLang.tr(MainActivity.this, "Aceptar"), null).show();
        }
    }

    private void refreshOpenAppsLabel() {
        if (openAppsButton == null) return;
        int count = (agendaOpened ? 1 : 0) + NcappUiController.openAppIds(this).size();
        openAppsButton.setText(AndroidLang.tr(MainActivity.this, "Abiertas (") + count + AndroidLang.tr(MainActivity.this, ") ▾"));
    }

    private void showOpenAppsMenu(View anchor) {
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(10), dp(10), dp(10), dp(10));
        menu.setBackground(MobileDashboard.shape(0xFF22304A, dp(14)));
        PopupWindow popup = new PopupWindow(menu, dp(270),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(12));

        Button home = button("⌂  Inicio");
        home.setOnClickListener(v -> { popup.dismiss(); showHome(); });
        menu.addView(home, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(45)));
        if (agendaOpened) {
            appendOpenAppRow(menu, "Agenda", () -> {
                popup.dismiss();
                showAgenda();
            }, () -> {
                // Hide only its entry in the recent-apps menu. Keep the
                // Agenda view and persistent Bluetooth service untouched.
                agendaOpened = false;
                if (showingAgenda) showHome();
                refreshOpenAppsLabel();
                popup.dismiss();
            }, true);
        }
        List<String> openIds = NcappUiController.openAppIds(this);
        for (String id : openIds) {
            String name = id;
            try {
                for (NcappManager.InstalledApp app : NcappManager.list(this)) {
                    if (app.id().equals(id)) { name = app.name(); break; }
                }
            } catch (IOException ignored) { }
            appendOpenAppRow(menu, name, () -> {
                popup.dismiss();
                NcappUiController.showForApp(this, id);
            }, () -> {
                NcappUiController.closeForApp(this, id);
                popup.dismiss();
                refreshOpenAppsLabel();
            }, false);
        }
        if (!agendaOpened && openIds.isEmpty()) {
            TextView empty = text("No hay aplicaciones abiertas.", 13, false);
            empty.setTextColor(0xFFACBED1);
            empty.setPadding(dp(8), dp(16), dp(8), dp(8));
            menu.addView(empty);
        }
        popup.showAsDropDown(anchor, 0, dp(5), Gravity.END);
    }

    private void appendOpenAppRow(LinearLayout menu, String name, Runnable activate,
                                  Runnable close, boolean hideOnly) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button switchTo = button(name);
        switchTo.setOnClickListener(v -> activate.run());
        row.addView(switchTo, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button x = button("×");
        x.setContentDescription(hideOnly
                ? AndroidLang.tr(MainActivity.this, "Quitar ") + name + AndroidLang.tr(MainActivity.this, " de recientes sin detenerla")
                : AndroidLang.tr(MainActivity.this, "Cerrar ") + name);
        x.setOnClickListener(v -> close.run());
        row.addView(x, new LinearLayout.LayoutParams(dp(46), dp(48)));
        menu.addView(row);
    }

    @Override public void onBackPressed() {
        if (showingAgenda) { showHome(); return; }
        super.onBackPressed();
    }

    private View buildAgendaScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(12));
        root.setBackgroundColor(0xFFF7F9FD);

        TextView heading = new TextView(this);
        heading.setText(AndroidLang.tr(MainActivity.this, "Agenda"));
        heading.setTextColor(0xFF12243A);
        heading.setTextSize(26);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(heading);

        pageTitle = new TextView(this);
        pageTitle.setTextSize(14);
        pageTitle.setPadding(0, dp(2), 0, dp(12));
        root.addView(pageTitle);

        LinearLayout views = new LinearLayout(this);
        views.setOrientation(LinearLayout.HORIZONTAL);
        Button pending = button("Pendientes");
        pending.setOnClickListener(v -> {
            calendarView = false;
            refresh();
        });
        Button calendar = button("Calendario");
        calendar.setOnClickListener(v -> {
            calendarView = true;
            refresh();
        });
        views.addView(pending, weight());
        views.addView(calendar, weight());
        root.addView(views);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button newTask = button("+ Tarea");
        newTask.setOnClickListener(v -> showEntryDialog(null, AgendaEntry.TASK));
        Button newEvent = button("+ Evento");
        newEvent.setOnClickListener(v -> showEntryDialog(null, AgendaEntry.EVENT));
        actions.addView(newTask, weight());
        actions.addView(newEvent, weight());
        root.addView(actions);

        bluetoothButton = button("Esperar conexión Bluetooth");
        bluetoothButton.setOnClickListener(v -> {
            if (BluetoothSyncService.isRunning()) stopBluetoothSync();
            else startBluetoothSync();
        });
        root.addView(bluetoothButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        usbButton = button("Conectar por cable USB");
        usbButton.setOnClickListener(v -> {
            if (usbAccessoryDescriptor != null) stopUsbSync();
            else showUsbInstructions();
        });
        root.addView(usbButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        syncStatus = text("Conecta por Bluetooth o por cable USB. La sincronización se preparará automáticamente.", 12, false);
        syncStatus.setPadding(0, dp(6), 0, dp(4));
        root.addView(syncStatus);

        linkedDevicesStatus = text("Equipos vinculados: ninguno", 12, false);
        linkedDevicesStatus.setPadding(0, dp(2), 0, dp(8));
        root.addView(linkedDevicesStatus);
        Button linkedDevicesButton = button("Administrar dispositivos vinculados");
        linkedDevicesButton.setOnClickListener(v -> showLinkedDevicesDialog());
        root.addView(linkedDevicesButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        updateLinkedDevices();

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(12), 0, dp(8));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }


    /** Instala un archivo Java .ncapp dentro de NeuroCenter, nunca como APK Android. */
    private void probeJava21Runtime() {
        Intent intent = new Intent(this, Java21ProbeService.class);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                ncappExecutor.execute(() -> {
                    String result;
                    try {
                        result = IJava21Probe.Stub.asInterface(binder).probeVersion();
                    } catch (Exception e) {
                        result = "Error al iniciar OpenJDK 21: " + e;
                    }
                    String message = result;
                    runOnUiThread(() -> {
                        try { unbindService(this); } catch (IllegalArgumentException ignored) {}
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(AndroidLang.tr(MainActivity.this, "OpenJDK 21 incorporado"))
                                .setMessage(message + AndroidLang.tr(MainActivity.this, "\n\nEsta prueba ejecuta únicamente clases del JRE. ")
                                        + AndroidLang.tr(MainActivity.this, "Las aplicaciones .ncapp siguen bloqueadas hasta completar ")
                                        + AndroidLang.tr(MainActivity.this, "la ejecución segura en un proceso aislado."))
                                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Aceptar"), null).show();
                    });
                });
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                Toast.makeText(MainActivity.this, AndroidLang.tr(MainActivity.this, "La JVM de prueba se cerró."), Toast.LENGTH_LONG).show();
            }
        };
        if (!bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo iniciar el servicio de prueba Java 21."),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showExternalApps() {
        final List<NcappManager.InstalledApp> installed;
        try {
            installed = NcappManager.list(this);
        } catch (IOException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudieron listar las apps: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
            return;
        }

        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Aplicaciones de NeuroCenter (.ncapp)"))
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Instalar o actualizar"), (d, w) -> selectExternalAppPackage())
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cerrar"), null);
        if (installed.isEmpty()) {
            dialog.setMessage(AndroidLang.tr(MainActivity.this, "Aún no hay aplicaciones .ncapp instaladas. ")
                    + AndroidLang.tr(MainActivity.this, "Las aplicaciones Java 21 se abren en un proceso Android aislado."));
        } else {
            String[] labels = new String[installed.size()];
            for (int i = 0; i < installed.size(); i++) {
                NcappManager.InstalledApp app = installed.get(i);
                labels[i] = app.name() + "  ·  " + app.version();
            }
            dialog.setItems(labels, (d, which) -> {
                NcappManager.InstalledApp app = installed.get(which);
                new AlertDialog.Builder(this)
                        .setTitle(app.name())
                        .setMessage(AndroidLang.tr(MainActivity.this, "Archivo Java 21: ") + app.id() + AndroidLang.tr(MainActivity.this, ".ncapp\n")
                                + AndroidLang.tr(MainActivity.this, "Clase móvil: ") + app.mobileClass()
                                + AndroidLang.tr(MainActivity.this, "\nProceso independiente sin permisos Android del centro."))
                        .setPositiveButton(AndroidLang.tr(MainActivity.this, "Abrir"), (a, b) -> openNcapp(app))
                        .setNeutralButton(AndroidLang.tr(MainActivity.this, "Desinstalar"), (a, b) -> uninstallNcapp(app))
                        .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cerrar"), null)
                        .show();
            });
        }
        dialog.show();
    }

    private void uninstallNcapp(NcappManager.InstalledApp app) {
        new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Desinstalar ") + app.name())
                .setMessage(AndroidLang.tr(MainActivity.this, "Se eliminará el paquete .ncapp y se revocarán todos sus permisos."))
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Desinstalar"), (d, w) -> {
                    try {
                        // Stop and dismiss only this app's isolated Java session.
                        // Other sessions and the built-in Agenda remain running.
                        NcappUiController.closeForApp(this, app.id());
                        NcappManager.uninstall(this, app);
                        MobileAppShortcuts.onUninstalled(this, app.id());
                        showHome();
                        refreshOpenAppsLabel();
                        try {
                            NcappPermissionStore.revoke(this, app);
                        } catch (RuntimeException revokeFailure) {
                            // The package was removed; grants are keyed by its
                            // obsolete SHA-256 and cannot authorize a new install.
                            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Aplicación eliminada. No se pudieron borrar ")
                                    + AndroidLang.tr(MainActivity.this, "todos los permisos antiguos."), Toast.LENGTH_LONG).show();
                            return;
                        }
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Aplicación desinstalada sin reiniciar NeuroCenter."),
                                Toast.LENGTH_SHORT).show();
                    } catch (IOException ex) {
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo desinstalar: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null).show();
    }

    private void verifyNcappInSandbox(NcappManager.InstalledApp app) {
        Intent serviceIntent = new Intent(this, NcappWorkerService.class);
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                ncappExecutor.execute(() -> {
                    String outcome;
                    try (ParcelFileDescriptor archive = ParcelFileDescriptor.open(
                            app.archive(), ParcelFileDescriptor.MODE_READ_ONLY)) {
                        INcappWorker worker = INcappWorker.Stub.asInterface(binder);
                        if (!worker.isIsolated()) {
                            throw new SecurityException("El proceso NO está aislado.");
                        }
                        String digest = worker.sha256(archive);
                        if (!app.sha256().equals(digest)) {
                            throw new SecurityException("La huella del archivo no coincide.");
                        }
                        outcome = "Comprobado: el proceso aislado puede leer el archivo "
                                + "recibido por Binder. No se ha ejecutado código de la app.";
                    } catch (Exception ex) {
                        outcome = AndroidLang.tr(MainActivity.this, "Error en la comprobación del aislamiento: ") + AndroidLang.tr(MainActivity.this, ex.getMessage());
                    }
                    final String message = outcome;
                    runOnUiThread(() -> {
                        try { unbindService(this); } catch (IllegalArgumentException ignored) {}
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    });
                });
            }
            @Override
            public void onServiceDisconnected(ComponentName name) {
                Toast.makeText(MainActivity.this, AndroidLang.tr(MainActivity.this, "El proceso aislado se ha cerrado."), Toast.LENGTH_SHORT).show();
            }
        };
        try {
            boolean started = bindIsolatedService(serviceIntent, Context.BIND_AUTO_CREATE,
                    "ncapp_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                    getMainExecutor(), connection);
            if (!started) {
                Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo iniciar el servicio aislado."), Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo crear el proceso aislado: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showExternalAppPermissions() {
        final List<NcappManager.InstalledApp> ncapps;
        try {
            ncapps = NcappManager.list(this);
        } catch (IOException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Error consultando apps: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
            return;
        }
        final List<com.neurocenter.core.AndroidExternalApps.InstalledApp> apks =
                com.neurocenter.core.AndroidExternalApps.discover(this);
        if (ncapps.isEmpty() && apks.isEmpty()) {
            new AlertDialog.Builder(this).setTitle(AndroidLang.tr(MainActivity.this, "Permisos de aplicaciones"))
                    .setMessage(AndroidLang.tr(MainActivity.this, "No hay aplicaciones externas instaladas."))
                    .setPositiveButton(AndroidLang.tr(MainActivity.this, "Aceptar"), null).show();
            return;
        }
        String[] labels = new String[ncapps.size() + apks.size()];
        for (int i = 0; i < ncapps.size(); i++)
            labels[i] = ncapps.get(i).name() + " (.ncapp)";
        for (int i = 0; i < apks.size(); i++)
            labels[ncapps.size() + i] = apks.get(i).name() + " (APK)";
        new AlertDialog.Builder(this).setTitle(AndroidLang.tr(MainActivity.this, "Permisos declarados"))
                .setItems(labels, (dialog, which) -> {
                    if (which < ncapps.size()) editExternalAppPermissions(ncapps.get(which));
                    else editNativeAppPermissions(apks.get(which - ncapps.size()));
                })
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null).show();
    }

    private void editNativeAppPermissions(
            com.neurocenter.core.AndroidExternalApps.InstalledApp app) {
        java.util.Set<String> declared =
                com.neurocenter.core.AndroidExternalApps.declaredCapabilities(this, app.packageName());
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(18), dp(8), dp(18), dp(8));
        java.util.Map<String, android.widget.Spinner> controls = new java.util.LinkedHashMap<>();
        try (com.neurocenter.core.NeuroCenterCapabilityStore permissions =
                     new com.neurocenter.core.NeuroCenterCapabilityStore(this)) {
            for (String permission : com.neurocenter.api.NeuroCenterCapabilities.supported()) {
                if (!declared.contains(permission)) continue;
                options.addView(text(permission, 15, false));
                android.widget.Spinner picker = new android.widget.Spinner(this);
                String[] choices = {"Preguntar", "Permitir siempre", "Denegar siempre"};
                android.widget.ArrayAdapter<String> adapter =
                        new android.widget.ArrayAdapter<>(this,
                                android.R.layout.simple_spinner_item, choices);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                picker.setAdapter(adapter);
                Boolean decision = permissions.storedDecision(
                        app.packageName(), app.signingDigest(), permission);
                picker.setSelection(decision == null ? 0 : decision ? 1 : 2);
                controls.put(permission, picker);
                options.addView(picker);
            }
        } catch (IOException | RuntimeException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudieron leer permisos: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (controls.isEmpty()) options.addView(
                text("Este APK no declara capacidades de NeuroCenter.", 15, false));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(options);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Permisos declarados · ") + app.name())
                .setView(scroll).setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null)
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Guardar"), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    try (com.neurocenter.core.NeuroCenterCapabilityStore permissions =
                                 new com.neurocenter.core.NeuroCenterCapabilityStore(this)) {
                        for (java.util.Map.Entry<String, android.widget.Spinner> item : controls.entrySet()) {
                            int index = item.getValue().getSelectedItemPosition();
                            permissions.setDecision(app.packageName(), app.signingDigest(),
                                    item.getKey(), index == 0 ? null : index == 1);
                        }
                        dialog.dismiss();
                    } catch (IOException | RuntimeException ex) {
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Error guardando permisos: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                                Toast.LENGTH_LONG).show();
                    }
                }));
        dialog.show();
    }

    private void editExternalAppPermissions(NcappManager.InstalledApp app) {
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(18), dp(8), dp(18), dp(8));
        java.util.Map<String, android.widget.Spinner> controls = new java.util.LinkedHashMap<>();
        for (String permission : com.neurocenter.api.NeuroCenterCapabilities.supported()) {
            if (!app.declaredPermissions().contains(permission)) continue;
            TextView label = text(permission, 15, false);
            options.addView(label);
            android.widget.Spinner picker = new android.widget.Spinner(this);
            String[] choices = {"Preguntar", "Permitir siempre", "Denegar siempre"};
            android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(
                    this, android.R.layout.simple_spinner_item, choices);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            picker.setAdapter(adapter);
            Boolean decision = NcappPermissionStore.decision(this, app, permission);
            picker.setSelection(decision == null ? 0 : decision ? 1 : 2);
            controls.put(permission, picker);
            options.addView(picker);
        }
        if (controls.isEmpty()) {
            options.addView(text("Esta app no declara permisos en su manifiesto.", 15, false));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(options);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Permisos declarados · ") + app.name())
                .setView(scroll)
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null)
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Guardar"), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    try {
                        for (java.util.Map.Entry<String, android.widget.Spinner> item : controls.entrySet()) {
                            int choice = item.getValue().getSelectedItemPosition();
                            NcappPermissionStore.setDecision(this, app, item.getKey(),
                                    choice == 0 ? null : choice == 1);
                        }
                        dialog.dismiss();
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Permisos guardados. El permiso no activa un servicio de plugin."),
                                Toast.LENGTH_LONG).show();
                    } catch (RuntimeException ex) {
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se guardaron los permisos: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                                Toast.LENGTH_LONG).show();
                    }
                }));
        dialog.show();
    }

    private void selectExternalAppPackage() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(picker, REQUEST_NCAPP);
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo elegir el .ncapp: ") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void installNcapp(Uri source) {
        ncappExecutor.execute(() -> {
            final NcappManager.PreparedApp staged;
            try {
                staged = NcappManager.prepare(this, source);
            } catch (Exception failure) {
                runOnUiThread(() -> Toast.makeText(this,
                        AndroidLang.tr(MainActivity.this, "No se pudo comprobar el .ncapp: ") + AndroidLang.tr(MainActivity.this, failure.getMessage()),
                        Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> {
                NcappManager.InstalledApp old = staged.previous();
                NcappManager.InstalledApp candidate = staged.candidate();
                boolean update = old != null;
                StringBuilder message = new StringBuilder("Aplicación: " + candidate.name()
                        + "\nID: " + candidate.id()
                        + "\nVersión nueva: " + candidate.version());
                if (update) {
                    message.append("\nVersión instalada: ").append(old.version());
                    java.util.Set<String> newPerms =
                            new java.util.HashSet<>(candidate.declaredPermissions());
                    newPerms.removeAll(old.declaredPermissions());
                    if (!newPerms.isEmpty())
                        message.append("\n\nNuevos permisos declarados (sin conceder): ")
                                .append(String.join(", ", newPerms));
                    message.append("\n\nSe cerrará solo esta aplicación si está abierta.");
                    message.append("\nSus datos se conservarán. Los permisos se pedirán de nuevo");
                    message.append("\nporque están vinculados al SHA-256 del paquete.");
                    message.append("\n\nComprueba que el nuevo paquete sea de confianza.");
                }
                new AlertDialog.Builder(this)
                        .setTitle(update ? AndroidLang.tr(MainActivity.this, "Actualizar aplicación .ncapp") : AndroidLang.tr(MainActivity.this, "Instalar aplicación .ncapp"))
                        .setMessage(message.toString())
                        .setPositiveButton(update ? AndroidLang.tr(MainActivity.this, "Actualizar") : AndroidLang.tr(MainActivity.this, "Instalar"), (dialog, choice) -> {
                            if (update) NcappUiController.closeForApp(this, old.id());
                            ncappExecutor.execute(() -> {
                                String outcome;
                                try {
                                    NcappManager.InstalledApp installed = NcappManager.activate(this, staged);
                                    outcome = (update ? "Actualizada " : "Instalada ")
                                            + installed.name() + " (" + installed.version() + ").";
                                    if (update) {
                                        try {
                                            // Old SHA-256 grants must not carry over.
                                            NcappPermissionStore.revoke(this, old);
                                        } catch (RuntimeException revokeFailed) {
                                            // The new hash is already denied by default, so
                                            // failure to clean obsolete entries is not an
                                            // installation failure.
                                            outcome += " Comprueba los permisos en el gestor.";
                                        }
                                    }
                                } catch (Exception failure) {
                                    outcome = AndroidLang.tr(MainActivity.this, "No se pudo instalar o actualizar: ") + AndroidLang.tr(MainActivity.this, failure.getMessage());
                                } finally {
                                    NcappManager.discard(staged);
                                }
                                final String finished = outcome;
                                runOnUiThread(() -> {
                                    MobileAppShortcuts.refresh(this);
                                    if (!showingAgenda) showHome();
                                    Toast.makeText(this, finished, Toast.LENGTH_LONG).show();
                                });
                            });
                        })
                        .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), (dialog, choice) -> NcappManager.discard(staged))
                        .setOnCancelListener(dialog -> NcappManager.discard(staged))
                        .show();
            });
        });
    }

    private void refresh() {
        if (content == null || store == null) return;
        updateLinkedDevices();
        content.removeAllViews();

        if (calendarView) {
            pageTitle.setText(month.getMonth().getDisplayName(
                    java.time.format.TextStyle.FULL, AndroidLang.locale(this))
                    + AndroidLang.t(this, "android.calendar.yearConnector") + month.getYear());
            content.addView(buildCalendar());
            TextView selectedHeading = text(
                    selectedDate.format(DateTimeFormatter.ofPattern(
                            AndroidLang.t(this, "android.calendar.longDatePattern"),
                            AndroidLang.locale(this))),
                    18, true);
            selectedHeading.setPadding(0, dp(18), 0, dp(10));
            content.addView(selectedHeading);
            List<AgendaEntry> dayEntries = new ArrayList<>(store.on(selectedDate));
            addEntries(dayEntries, "No hay nada planeado para este día.");
        } else {
            List<AgendaEntry> pending = new ArrayList<>(store.pendingTasks());
            pageTitle.setText(pending.size() + (pending.size() == 1 ? AndroidLang.tr(MainActivity.this, " tarea pendiente") : AndroidLang.tr(MainActivity.this, " tareas pendientes")));
            addEntries(pending, "No tienes tareas pendientes.");
        }
    }

    private View buildCalendar() {
        LinearLayout calendarRoot = new LinearLayout(this);
        calendarRoot.setOrientation(LinearLayout.VERTICAL);

        LinearLayout monthNav = new LinearLayout(this);
        Button previous = button("‹");
        previous.setOnClickListener(v -> {
            month = month.minusMonths(1);
            refresh();
        });
        Button next = button("›");
        next.setOnClickListener(v -> {
            month = month.plusMonths(1);
            refresh();
        });
        Button today = button("Hoy");
        today.setOnClickListener(v -> {
            selectedDate = LocalDate.now();
            month = YearMonth.from(selectedDate);
            refresh();
        });
        monthNav.addView(previous, weight());
        monthNav.addView(today, weight());
        monthNav.addView(next, weight());
        calendarRoot.addView(monthNav);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(7);
        String[] weekdays = AndroidLang.t(this, "android.calendar.weekdays").split(",", -1);
        for (String day : weekdays) {
            TextView label = text(day, 13, true);
            label.setGravity(Gravity.CENTER);
            grid.addView(label, gridCell());
        }

        LocalDate first = month.atDay(1);
        int offset = first.getDayOfWeek().getValue() - 1;
        int days = month.lengthOfMonth();
        int total = 42;
        for (int cell = 0; cell < total; cell++) {
            int dayNumber = cell - offset + 1;
            if (dayNumber < 1 || dayNumber > days) {
                TextView empty = text(" ", 14, false);
                grid.addView(empty, gridCell());
                continue;
            }

            LocalDate date = month.atDay(dayNumber);
            boolean hasEntries = !store.on(date).isEmpty();
            String label = String.valueOf(dayNumber) + (hasEntries ? " ·" : "");
            Button day = button(label);
            day.setAllCaps(false);
            day.setMinHeight(dp(42));
            if (date.equals(selectedDate)) day.setTypeface(null, android.graphics.Typeface.BOLD);
            day.setOnClickListener(v -> {
                selectedDate = date;
                refresh();
            });
            grid.addView(day, gridCell());
        }

        calendarRoot.addView(grid);
        return calendarRoot;
    }

    private void addEntries(List<AgendaEntry> entries, String emptyMessage) {
        entries.sort(Comparator
                .comparing((AgendaEntry entry) -> entry.localDate(),
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(entry -> entry.localTime(),
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(entry -> entry.title == null ? "" : entry.title.toLowerCase()));

        if (entries.isEmpty()) {
            TextView empty = text(emptyMessage, 15, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(32), 0, dp(32));
            content.addView(empty);
            return;
        }
        for (AgendaEntry entry : entries) content.addView(buildEntry(entry));
    }

    private View buildEntry(AgendaEntry entry) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackgroundColor(0xFFF0F1F4);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(8);
        card.setLayoutParams(cardParams);

        String kind = entry.isEvent()
                ? AndroidLang.tr(this, "EVENTO") : AndroidLang.tr(this, "TAREA");
        TextView kindLabel = text(kind + " · " + AgendaDateFormat.displayStored(entry.date)
                + (entry.time == null || entry.time.trim().isEmpty() ? "" : " · " + entry.time), 12, true);
        card.addView(kindLabel);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        if (!entry.isEvent()) {
            CheckBox done = new CheckBox(this);
            done.setChecked(entry.done);
            done.setOnCheckedChangeListener((button, checked) -> {
                synchronized (store) {
                    entry.done = checked;
                    save();
                }
                refresh();
            });
            main.addView(done);
        }

        TextView title = text(safe(entry.title), 17, true);
        title.setText(safe(entry.title)); // User-entered content is never translated.
        if (entry.done) title.setPaintFlags(title.getPaintFlags()
                | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
        main.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(main);

        if (entry.notes != null && !entry.notes.trim().isEmpty()) {
            TextView notes = text(entry.notes, 13, false);
            notes.setText(entry.notes); // Preserve arbitrary user notes.
            notes.setPadding(0, dp(4), 0, 0);
            card.addView(notes);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button edit = button("Editar");
        edit.setOnClickListener(v -> showEntryDialog(entry, entry.type));
        Button delete = button("Borrar");
        delete.setOnClickListener(v -> confirmDelete(entry));
        buttons.addView(edit, weight());
        buttons.addView(delete, weight());
        card.addView(buttons);
        return card;
    }

    private void showEntryDialog(AgendaEntry existing, String type) {
        boolean event = AgendaEntry.EVENT.equals(type);
        AgendaEntry candidate = existing == null ? new AgendaEntry() : existing.copy();

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);

        EditText title = field("Título", candidate.title, InputType.TYPE_CLASS_TEXT);
        final LocalDate[] chosenDate = {candidate.localDate() == null
                ? selectedDate : candidate.localDate()};
        Button date = button("Fecha: " + AgendaDateFormat.display(chosenDate[0]));
        date.setContentDescription(AndroidLang.tr(MainActivity.this, "Elegir fecha: día, mes y año"));
        date.setOnClickListener(v -> {
            LocalDate initial = chosenDate[0];
            new DatePickerDialog(this, (picker, year, zeroBasedMonth, day) -> {
                chosenDate[0] = AgendaDateFormat.fromPicker(year, zeroBasedMonth, day);
                date.setText(AndroidLang.tr(MainActivity.this, "Fecha: ") + AgendaDateFormat.display(chosenDate[0]));
            }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth()).show();
        });

        final LocalTime[] chosenTime = {candidate.localTime()};
        DateTimeFormatter clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("es-ES"));
        Button time = button((event ? "Hora: " : "Hora límite: ")
                + (chosenTime[0] == null ? "Seleccionar" : chosenTime[0].format(clockFormat)));
        time.setOnClickListener(v -> {
            LocalTime initial = chosenTime[0] == null ? LocalTime.now() : chosenTime[0];
            new TimePickerDialog(this, (picker, hour, minute) -> {
                chosenTime[0] = LocalTime.of(hour, minute);
                time.setText((event ? AndroidLang.tr(MainActivity.this, "Hora: ") : AndroidLang.tr(MainActivity.this, "Hora límite: ")) + chosenTime[0].format(clockFormat));
            }, initial.getHour(), initial.getMinute(), true).show();
        });

        EditText notes = field("Notas", candidate.notes,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        form.addView(title);
        form.addView(date);
        form.addView(time);
        if (!event) {
            Button noDeadlineTime = button("Sin hora límite");
            noDeadlineTime.setOnClickListener(v -> {
                chosenTime[0] = null;
                time.setText(AndroidLang.tr(MainActivity.this, "Hora límite: Seleccionar"));
            });
            form.addView(noDeadlineTime);
            form.addView(notes);
        }

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existing == null ? (event ? AndroidLang.tr(MainActivity.this, "Nuevo evento") : AndroidLang.tr(MainActivity.this, "Nueva tarea"))
                        : (event ? AndroidLang.tr(MainActivity.this, "Editar evento") : AndroidLang.tr(MainActivity.this, "Editar tarea")))
                .setView(form)
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null)
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Guardar"), null)
                .create();

        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String cleanTitle = title.getText().toString().trim();
                if (cleanTitle.isEmpty()) throw new IllegalArgumentException("Escribe un título.");
                LocalDate parsedDate = chosenDate[0];
                LocalTime parsedTime = chosenTime[0];
                if (event && parsedTime == null) throw new IllegalArgumentException("Los eventos necesitan una hora.");

                candidate.type = type;
                candidate.title = cleanTitle;
                candidate.date = AgendaDateFormat.store(parsedDate);
                candidate.time = parsedTime == null ? null : parsedTime.toString();

                if (event) {
                    if (existing == null) {
                        candidate.remindDayBefore = true;
                        candidate.remindCustom = false;
                        candidate.remindBeforeMinutes = 30;
                    }
                    candidate.notes = "";
                    candidate.done = false;
                    candidate.remind = false;
                    candidate.notified = false;
                    candidate.notifiedDayBefore = false;
                    candidate.notifiedCustom = false;
                } else {
                    candidate.notes = notes.getText().toString().trim();
                    candidate.remind = false;
                    candidate.notified = false;
                    candidate.remindDayBefore = false;
                    candidate.notifiedDayBefore = false;
                    candidate.remindCustom = false;
                    candidate.notifiedCustom = false;
                }

                synchronized (store) {
                    if (existing == null) {
                        store.add(candidate);
                        selectedDate = parsedDate;
                    } else {
                        store.replace(existing, candidate);
                        selectedDate = parsedDate;
                    }
                    month = YearMonth.from(selectedDate);
                    save();
                }
                dialog.dismiss();
                refresh();
            } catch (RuntimeException ex) {
                Toast.makeText(this, ex.getMessage() == null ? AndroidLang.tr(MainActivity.this, "Datos no válidos.") : ex.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        }));
        dialog.show();
    }

    private void confirmDelete(AgendaEntry entry) {
        new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Borrar entrada"))
                .setMessage(AndroidLang.tr(MainActivity.this, "¿Quieres borrar «") + safe(entry.title) + AndroidLang.tr(MainActivity.this, "»?"))
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null)
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Borrar"), (dialog, which) -> {
                    synchronized (store) {
                        store.remove(entry);
                        save();
                    }
                    refresh();
                })
                .show();
    }

    private void registerUsbPermissionReceiver() {
        if (usbReceiverRegistered) return;
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbPermissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbPermissionReceiver, filter);
        }
        usbReceiverRegistered = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothSyncService.ACTION_STATUS);
        filter.addAction(BluetoothSyncService.ACTION_DATA_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bluetoothServiceReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(bluetoothServiceReceiver, filter);
        }
        bluetoothReceiverRegistered = true;
        updateBluetoothControls(BluetoothSyncService.isRunning());
        if (BluetoothSyncService.isRunning() && syncStatus != null) {
            syncStatus.setText(AndroidLang.tr(this, BluetoothSyncService.currentStatus()));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // El servicio Bluetooth puede haber aplicado operaciones mientras la
        // Activity no estaba visible y su BroadcastReceiver no estaba registrado.
        // Recarga siempre la agenda persistida al volver a primer plano.
        refresh();
        updateBluetoothControls(BluetoothSyncService.isRunning());
        if (!showingAgenda) showHome();
        else refreshOpenAppsLabel();
        tryAutoStartAgendaBluetooth();
        inspectUsbAccessory();
    }

    @Override
    protected void onStop() {
        if (bluetoothReceiverRegistered) {
            unregisterReceiver(bluetoothServiceReceiver);
            bluetoothReceiverRegistered = false;
        }
        super.onStop();
    }

    private void updateBluetoothControls(boolean active) {
        if (bluetoothButton == null) return;
        bluetoothButton.setText(active ? AndroidLang.tr(MainActivity.this, "Desconectar Bluetooth") : AndroidLang.tr(MainActivity.this, "Esperar conexión Bluetooth"));
        bluetoothButton.setEnabled(!usbSyncActive);
        if (usbButton != null) usbButton.setEnabled(!active && !usbSyncActive);
        updateLinkedDevices();
    }

    private void updateLinkedDevices() {
        if (linkedDevicesStatus == null || store == null) return;
        List<AgendaSyncJournal.PeerInfo> peers = store.linkedPeers();
        if (peers.isEmpty()) {
            linkedDevicesStatus.setText(AndroidLang.tr(MainActivity.this, "Equipos vinculados: ninguno todavía."));
            return;
        }

        StringBuilder status = new StringBuilder(AndroidLang.t(this, "android.devices.countPrefix"))
                .append(peers.size()).append("):");
        for (AgendaSyncJournal.PeerInfo peer : peers) {
            int pending = peer.pendingOperations;
            status.append("\n• ")
                    .append(safe(peer.deviceName))
                    .append(pending == 0
                            ? AndroidLang.tr(this, " — al día")
                            : " — " + pending + (pending == 1
                                    ? AndroidLang.tr(this, " operación pendiente")
                                    : AndroidLang.tr(this, " operaciones pendientes")));
        }
        linkedDevicesStatus.setText(status.toString());
    }

    private void showLinkedDevicesDialog() {
        if (store == null) return;
        List<AgendaSyncJournal.PeerInfo> peers = store.linkedPeers();
        if (peers.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(AndroidLang.tr(MainActivity.this, "Dispositivos vinculados"))
                    .setMessage(AndroidLang.tr(MainActivity.this, "Todavía no hay ordenadores vinculados. Se añadirán automáticamente tras su primera sincronización."))
                    .setPositiveButton(AndroidLang.tr(MainActivity.this, "Cerrar"), null).show();
            return;
        }
        String[] labels = new String[peers.size()];
        for (int i = 0; i < peers.size(); i++) {
            AgendaSyncJournal.PeerInfo peer = peers.get(i);
            String name = peer.deviceName == null || peer.deviceName.isBlank()
                    ? peer.deviceId : peer.deviceName;
            labels[i] = name + (peer.pendingOperations == 0 ? " — al día"
                    : " — " + peer.pendingOperations + " operaciones pendientes");
        }
        new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Dispositivos vinculados"))
                .setItems(labels, (dialog, selected) -> showLinkedDeviceDetails(peers.get(selected)))
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cerrar"), null)
                .show();
    }

    private void showLinkedDeviceDetails(AgendaSyncJournal.PeerInfo peer) {
        String name = peer.deviceName == null || peer.deviceName.isBlank()
                ? peer.deviceId : peer.deviceName;
        String lastSeen = peer.lastSeenAt == 0 ? AndroidLang.t(this, "android.devices.noData")
                : java.text.DateFormat.getDateTimeInstance().format(
                        new java.util.Date(peer.lastSeenAt));
        new AlertDialog.Builder(this)
                .setTitle(name)
                .setMessage(AndroidLang.tr(MainActivity.this, "ID: ") + peer.deviceId
                        + AndroidLang.tr(MainActivity.this, "\nÚltima sincronización: ") + lastSeen
                        + AndroidLang.tr(MainActivity.this, "\nOperaciones pendientes: ") + peer.pendingOperations
                        + AndroidLang.tr(MainActivity.this, "\n\nDesvincular solo elimina el registro de sincronización. ")
                        + AndroidLang.tr(MainActivity.this, "No borra las tareas ni los eventos."))
                .setNegativeButton(AndroidLang.tr(MainActivity.this, "Volver"), (dialog, which) -> showLinkedDevicesDialog())
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Desvincular"), (dialog, which) -> {
                    if (usbSyncActive || BluetoothSyncService.isRunning()) {
                        new AlertDialog.Builder(this)
                                .setTitle(AndroidLang.tr(MainActivity.this, "Desconecta primero"))
                                .setMessage(AndroidLang.tr(MainActivity.this, "Cierra la conexión USB o detén el servicio Bluetooth antes de desvincular un ordenador."))
                                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Aceptar"), null).show();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(AndroidLang.tr(MainActivity.this, "Confirmar desvinculación"))
                            .setMessage(AndroidLang.tr(MainActivity.this, "¿Desvincular «") + name + AndroidLang.tr(MainActivity.this, "»?\n\n")
                                    + AndroidLang.tr(MainActivity.this, "Se olvidarán sus confirmaciones pendientes y el historial podrá limpiarse. ")
                                    + AndroidLang.tr(MainActivity.this, "La agenda actual no se borrará. Si se conecta otra vez, se vinculará como un PC nuevo."))
                            .setNegativeButton(AndroidLang.tr(MainActivity.this, "Cancelar"), null)
                            .setPositiveButton(AndroidLang.tr(MainActivity.this, "Desvincular"), (confirmation, index) -> {
                                try {
                                    if (store.unlinkPeer(peer.deviceId)) {
                                        updateLinkedDevices();
                                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Dispositivo desvinculado. Los datos se conservan."),
                                                Toast.LENGTH_LONG).show();
                                    }
                                } catch (RuntimeException error) {
                                    new AlertDialog.Builder(this)
                                            .setTitle(AndroidLang.tr(MainActivity.this, "Error al desvincular"))
                                            .setMessage(error.getMessage())
                                            .setPositiveButton(AndroidLang.tr(MainActivity.this, "Aceptar"), null).show();
                                }
                            }).show();
                }).show();
    }

    private void showUsbInstructions() {
        new AlertDialog.Builder(this)
                .setTitle(AndroidLang.tr(MainActivity.this, "Sincronización por cable USB"))
                .setMessage(AndroidLang.tr(MainActivity.this, "Conecta el móvil al ordenador con un cable de datos. En el ordenador, ")
                        + AndroidLang.tr(MainActivity.this, "abre la Agenda y pulsa «Sincronizar USB».\n\n")
                        + AndroidLang.tr(MainActivity.this, "El ordenador cambiará el teléfono al modo Android Open Accessory. ")
                        + AndroidLang.tr(MainActivity.this, "Cuando Android pregunte qué aplicación debe gestionar el accesorio, ")
                        + AndroidLang.tr(MainActivity.this, "selecciona Agenda. Mantén esta pantalla abierta hasta que termine."))
                .setPositiveButton(AndroidLang.tr(MainActivity.this, "Entendido"), null)
                .show();
        inspectUsbAccessory();
    }

    private void inspectUsbAccessory() {
        if (isFinishing() || usbSyncActive || usbPermissionPending || usbAccessoryDescriptor != null) return;
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (manager == null) return;
        UsbAccessory[] accessories = manager.getAccessoryList();
        if (accessories == null || accessories.length == 0) return;

        UsbAccessory accessory = accessories[0];
        if (manager.hasPermission(accessory)) {
            openUsbAccessory(accessory);
            return;
        }

        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent pendingIntent = PendingIntent.getBroadcast(this, 0, permissionIntent, flags);
        usbPermissionPending = true;
        manager.requestPermission(accessory, pendingIntent);
        syncStatus.setText(AndroidLang.tr(MainActivity.this, "Esperando autorización para acceder al accesorio USB…"));
    }

    private void openUsbAccessory(UsbAccessory accessory) {
        if (usbSyncActive || usbAccessoryDescriptor != null) return;
        if (BluetoothSyncService.isRunning()) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Cierra primero la sesión Bluetooth para usar USB."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (manager == null) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "El servicio USB no está disponible."), Toast.LENGTH_LONG).show();
            return;
        }

        ParcelFileDescriptor descriptor = manager.openAccessory(accessory);
        if (descriptor == null) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo abrir el accesorio USB."), Toast.LENGTH_LONG).show();
            return;
        }

        usbAccessoryDescriptor = descriptor;
        usbSyncActive = true;
        bluetoothButton.setEnabled(false);
        usbButton.setEnabled(true);
        usbButton.setText(AndroidLang.tr(MainActivity.this, "Desconectar USB"));
        syncStatus.setText(AndroidLang.tr(MainActivity.this, "Conectado por USB. Los cambios se sincronizan automáticamente."));

        syncExecutor.execute(() -> {
            String failure = null;
            try {
                FileInputStream input = new FileInputStream(descriptor.getFileDescriptor());
                FileOutputStream output = new FileOutputStream(descriptor.getFileDescriptor());
                AgendaSyncProtocol.runServerSession(
                        input, output, store, this::mergeOnMainThread,
                        () -> usbSyncActive,
                        () -> runOnUiThread(() ->
                                syncStatus.setText(AndroidLang.tr(MainActivity.this, "Conectado por USB. Los cambios se sincronizan automáticamente."))));
            } catch (Exception ex) {
                failure = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            } finally {
                try {
                    descriptor.close();
                } catch (IOException ignored) {
                    // El descriptor se cierra aunque se pierda el cable.
                }
                if (usbAccessoryDescriptor == descriptor) usbAccessoryDescriptor = null;
                boolean stoppedByUser = !usbSyncActive;
                usbSyncActive = false;
                final String error = stoppedByUser ? null : failure;
                runOnUiThread(() -> {
                    if (usbButton != null) {
                        usbButton.setEnabled(true);
                        usbButton.setText(AndroidLang.tr(MainActivity.this, "Conectar por cable USB"));
                    }
                    if (bluetoothButton != null) bluetoothButton.setEnabled(true);
                    if (error == null) {
                        syncStatus.setText(AndroidLang.tr(MainActivity.this, "Conexión USB cerrada."));
                        refresh();
                    } else {
                        syncStatus.setText(AndroidLang.tr(MainActivity.this, "No se pudo completar la sincronización USB."));
                        Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Error de sincronización USB: ") + error,
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private static final String SYNC_PREFS = "agenda_background_sync";
    private static final String AUTO_BT_ENABLED = "bluetooth.autoStart";

    /**
     * Launch the foreground listener silently after a prior setup. Android
     * requires Bluetooth grants first; this path must never request permissions
     * or a discoverability dialog during the Home screen startup.
     */
    private void tryAutoStartAgendaBluetooth() {
        if (store == null || !store.isSyncEnabled() || BluetoothSyncService.isRunning()
                || usbSyncActive || usbAccessoryDescriptor != null
                || !getSharedPreferences(SYNC_PREFS, MODE_PRIVATE)
                        .getBoolean(AUTO_BT_ENABLED, true)) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                            != PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                            != PackageManager.PERMISSION_GRANTED)) return;

        BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        try {
            if (adapter == null || !adapter.isEnabled()) return;
            Intent service = new Intent(this, BluetoothSyncService.class)
                    .setAction(BluetoothSyncService.ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service);
            } else {
                startService(service);
            }
        } catch (SecurityException | IllegalStateException error) {
            android.util.Log.w("AgendaSync", "No se pudo reanudar Bluetooth automáticamente", error);
        }
    }

    private void startBluetoothSync() {
        if (usbSyncActive || usbAccessoryDescriptor != null) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Cierra primero la sesión USB para usar Bluetooth."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATION_PERMISSION);
            return;
        }
        continueBluetoothStart();
    }

    private void continueBluetoothStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] required = {
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
            };
            List<String> missing = new ArrayList<>();
            for (String permission : required) {
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    missing.add(permission);
                }
            }
            if (!missing.isEmpty()) {
                requestPermissions(missing.toArray(new String[0]), REQUEST_BT_PERMISSIONS);
                return;
            }
        }
        requestBluetoothDiscoverability();
    }

    private void requestBluetoothDiscoverability() {
        BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        bluetoothAdapter = manager == null ? null : manager.getAdapter();
        if (bluetoothAdapter == null) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Este dispositivo no tiene Bluetooth."), Toast.LENGTH_LONG).show();
            return;
        }

        try {
            if (!bluetoothAdapter.isEnabled()) {
                startActivityForResult(
                        new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE_BT);
                return;
            }
            Intent discoverable = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            discoverable.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS);
            startActivityForResult(discoverable, REQUEST_DISCOVERABLE);
        } catch (SecurityException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Falta permiso para usar Bluetooth: ") + ex.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION) {
            if (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this,
                        AndroidLang.tr(MainActivity.this, "La sincronización seguirá funcionando, pero Android puede ocultar su notificación. ")
                                + AndroidLang.tr(MainActivity.this, "Podrás desconectar desde Agenda."),
                        Toast.LENGTH_LONG).show();
            }
            continueBluetoothStart();
            return;
        }
        if (requestCode != REQUEST_BT_PERMISSIONS) return;

        boolean granted = grantResults.length > 0;
        for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (granted) requestBluetoothDiscoverability();
        else Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Necesito permiso para anunciar y aceptar la conexión Bluetooth."),
                Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_ENABLE_BT) {
            if (resultCode == RESULT_OK) requestBluetoothDiscoverability();
            else Toast.makeText(this, AndroidLang.tr(MainActivity.this, "Bluetooth no se ha activado."), Toast.LENGTH_SHORT).show();
            return;
        }
        if (requestCode == REQUEST_DISCOVERABLE) {
            if (resultCode > 0) startBluetoothServer();
            else Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se ha permitido que el móvil sea visible."), Toast.LENGTH_LONG).show();
            return;
        }
        if (requestCode == REQUEST_NCAPP && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            installNcapp(data.getData());
            return;
        }
        if (requestCode == REQUEST_LANGUAGE_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            try {
                String imported = AndroidLang.importLanguage(this, data.getData());
                Toast.makeText(this, AndroidLang.format(this, "android.lang.imported", imported),
                        Toast.LENGTH_LONG).show();
                showLanguageSettings();
            } catch (IOException error) {
                new AlertDialog.Builder(this)
                        .setTitle(AndroidLang.t(this, "android.lang.importError"))
                        .setMessage(error.getMessage())
                        .setPositiveButton(AndroidLang.tr(this, "Aceptar"), null).show();
            }
        }
    }

    private void startBluetoothServer() {
        getSharedPreferences(SYNC_PREFS, MODE_PRIVATE).edit()
                .putBoolean(AUTO_BT_ENABLED, true).apply();
        Intent serviceIntent = new Intent(this, BluetoothSyncService.class)
                .setAction(BluetoothSyncService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
            updateBluetoothControls(true);
            syncStatus.setText(AndroidLang.tr(MainActivity.this, "Iniciando el servicio Bluetooth…"));
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo iniciar el servicio Bluetooth: ")
                    + ex.getMessage(), Toast.LENGTH_LONG).show();
            updateBluetoothControls(false);
        }
    }

    private void stopBluetoothSync() {
        // Respect deliberate disconnection when NeuroCenter is opened again.
        getSharedPreferences(SYNC_PREFS, MODE_PRIVATE).edit()
                .putBoolean(AUTO_BT_ENABLED, false).apply();
        Intent serviceIntent = new Intent(this, BluetoothSyncService.class)
                .setAction(BluetoothSyncService.ACTION_STOP);
        startService(serviceIntent);
    }

    private void stopUsbSync() {
        ParcelFileDescriptor descriptor = usbAccessoryDescriptor;
        if (descriptor == null) return;
        usbSyncActive = false;
        try {
            descriptor.close();
        } catch (IOException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo cerrar USB: ") + ex.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** El protocolo se ejecuta en segundo plano, pero la lista se modifica en el hilo de UI. */
    private void mergeOnMainThread(List<AgendaOperation> operations) throws IOException {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        runOnUiThread(() -> {
            try {
                store.mergeOperations(operations);
                refresh();
            } catch (RuntimeException ex) {
                failure.set(ex);
            } finally {
                finished.countDown();
            }
        });

        try {
            if (!finished.await(30, TimeUnit.SECONDS)) {
                throw new IOException("La interfaz tardó demasiado en aplicar los cambios recibidos.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Se interrumpió la aplicación de los cambios recibidos.", ex);
        }

        if (failure.get() != null) {
            throw new IOException("No se pudo aplicar el historial recibido.", failure.get());
        }
    }

    @Override
    protected void onDestroy() {
        usbSyncActive = false;
        ParcelFileDescriptor descriptor = usbAccessoryDescriptor;
        if (descriptor != null) {
            try {
                descriptor.close();
            } catch (IOException ignored) {
                // La actividad está finalizando.
            }
        }
        if (usbReceiverRegistered) {
            unregisterReceiver(usbPermissionReceiver);
            usbReceiverRegistered = false;
        }
        syncExecutor.shutdownNow();
        ncappExecutor.shutdownNow();
        NcappUiController.closeAll(this);
        super.onDestroy();
    }

    private void save() {
        try {
            store.save();
        } catch (UncheckedIOException ex) {
            Toast.makeText(this, AndroidLang.tr(MainActivity.this, "No se pudo guardar la agenda: ") + ex.getCause().getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private EditText field(String hint, String value, int inputType) {
        EditText field = new EditText(this);
        field.setSingleLine(inputType != (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        field.setInputType(inputType);
        field.setHint(AndroidLang.tr(this, hint));
        field.setText(value == null ? AndroidLang.tr(MainActivity.this, "") : value);
        return field;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(AndroidLang.tr(this, label));
        button.setAllCaps(false);
        return button;
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(AndroidLang.tr(this, value));
        view.setTextSize(size);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private GridLayout.LayoutParams gridCell() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(44);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(1), dp(1), dp(1), dp(1));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
