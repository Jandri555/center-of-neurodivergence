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
import android.graphics.Bitmap;
import android.widget.ImageView;
import com.neurocenter.core.MobileDashboard;
import com.neurocenter.core.AndroidThemeManager;
import com.neurocenter.core.AndroidLang;
import com.neurocenter.api.NeuroCenterLocale;
import com.neurocenter.core.MobileAppShortcuts;
import com.neurocenter.core.MobilePdfReader;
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
    private boolean pdfOpened;
    private boolean showingPdf;
    private MobilePdfReader pdfReader;
    private boolean calendarView;
    private YearMonth month = YearMonth.now();
    private LocalDate selectedDate = LocalDate.now();

    private static final int REQUEST_BT_PERMISSIONS = 7101;
    private static final int REQUEST_ENABLE_BT = 7102;
    private static final int REQUEST_DISCOVERABLE = 7103;
    private static final int REQUEST_NOTIFICATION_PERMISSION = 7105;
    private static final int REQUEST_NCAPP = 7310;
    private static final int REQUEST_LANGUAGE_FILE = 7311;
    private static final int REQUEST_THEME_FILE = 7312;
    private static final int REQUEST_PDF_FILE = 7313;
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
                        AndroidLang.t(MainActivity.this, "mobile.b001"), Toast.LENGTH_LONG).show();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            store = ((AgendaApplication) getApplication()).getAgendaStore();
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b002") + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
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

    /** Handle both .ncapp app packages and .tme themes from Android file managers. */
    private void handleNcappIntent(Intent intent) {
        if (intent == null) return;
        if (MobileAppShortcuts.ACTION_OPEN.equals(intent.getAction())) {
            String appId = intent.getStringExtra(MobileAppShortcuts.EXTRA_APP_ID);
            if (MobileAppShortcuts.AGENDA_ID.equals(appId)) {
                showAgenda();
            } else if (MobileAppShortcuts.PDF_ID.equals(appId)) {
                showPdf();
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
            if (cursor != null && cursor.moveToFirst()) {
                String displayed = cursor.getString(0);
                if (displayed != null && !displayed.isBlank()) fileName = displayed;
            }
        } catch (RuntimeException ignored) {
            // Some document providers only expose the URI path segment.
        }
        // Do not reopen the package if the activity is subsequently recreated.
        setIntent(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN));
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".ncapp")) {
            installNcapp(source);
        } else if (lowerName.endsWith(".tme")) {
            confirmThemeImport(source, fileName);
        } else if (lowerName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(intent.getType())) {
            openExternalPdf(source, fileName);
        } else {
            Toast.makeText(this, AndroidLang.t(this, "android.package.error.unsupported"),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Explicit confirmation for a theme received through ACTION_VIEW / ACTION_SEND. */
    private void confirmThemeImport(Uri source, String displayName) {
        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.theme.install"))
                .setMessage(AndroidLang.format(this, "android.theme.importConfirm", displayName))
                .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(this, "mobile.a087"),
                        (dialog, button) -> installThemeFromUri(source))
                .show();
    }

    private void installThemeFromUri(Uri source) {
        try {
            String id = AndroidThemeManager.install(this, source);
            AndroidThemeManager.select(this, id);
            Toast.makeText(this, AndroidLang.format(this, "android.theme.installed",
                    AndroidThemeManager.current(this).name()), Toast.LENGTH_LONG).show();
            refreshThemeAppearance();
        } catch (IOException | RuntimeException error) {
            showThemeError(error);
        }
    }

    private void buildHostScreen() {
        AndroidThemeManager.Palette colors = AndroidThemeManager.palette(this);
        boolean light = "light".equals(AndroidThemeManager.current(this).base());
        getWindow().setStatusBarColor(colors.toolbar());
        getWindow().setNavigationBarColor(colors.background());
        getWindow().getDecorView().setSystemUiVisibility(light
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(colors.background());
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
        toolbar.setBackgroundColor(colors.toolbar());

        TextView brand = text("N  NEUROCENTER", 16, true);
        brand.setTextColor(colors.toolbarText());
        Bitmap centerIcon = AndroidThemeManager.centerIcon(this, dp(40));
        if (centerIcon != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(centerIcon);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            toolbar.addView(image, new LinearLayout.LayoutParams(dp(38), dp(38)));
            brand.setText(" NEUROCENTER");
        }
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
        settings.setContentDescription(AndroidLang.t(this, "android.settings.title"));
        settings.setOnClickListener(v -> showSettings());
        toolbar.addView(settings, new LinearLayout.LayoutParams(dp(52), dp(42)));
        shell.addView(toolbar);
        hostContent = new FrameLayout(this);
        hostContent.setBackgroundColor(colors.background());
        shell.addView(hostContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(shell);
        showHome();
    }

    /** General settings expose both global language and the shared desktop .tme format. */
    /** Repaint the host without destroying active .ncapp processes or USB sessions. */
    private void refreshThemeAppearance() {
        boolean reopenAgenda = showingAgenda;
        boolean reopenPdf = showingPdf;
        agendaScreen = null;
        if (pdfReader != null) pdfReader.refreshTheme();
        buildHostScreen();
        if (reopenAgenda) showAgenda();
        else if (reopenPdf) showPdf();
        MobileAppShortcuts.refresh(this);
    }

    private void showSettings() {
        String[] options = {
                AndroidLang.t(this, "android.settings.language"),
                AndroidLang.t(this, "android.settings.themes")
        };
        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.settings.title"))
                .setItems(options, (dialog, selected) -> {
                    if (selected == 0) showLanguageSettings();
                    else showThemeChooser();
                })
                .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                .show();
    }

    private void showThemeChooser() {
        List<AndroidThemeManager.Theme> themes = AndroidThemeManager.available(this);
        String[] names = themes.stream().map(AndroidThemeManager.Theme::name)
                .toArray(String[]::new);
        String selectedId = AndroidThemeManager.selectedId(this);
        int selected = 0;
        for (int i = 0; i < themes.size(); i++) {
            if (themes.get(i).id().equals(selectedId)) { selected = i; break; }
        }
        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.theme.title"))
                .setSingleChoiceItems(names, selected, (dialog, index) -> {
                    dialog.dismiss();
                    try {
                        AndroidThemeManager.select(this, themes.get(index).id());
                        refreshThemeAppearance();
                    } catch (IOException error) {
                        showThemeError(error);
                    }
                })
                .setNeutralButton(AndroidLang.t(this, "android.theme.install"),
                        (dialog, button) -> selectThemeFile())
                .setPositiveButton(AndroidLang.t(this, "android.theme.uninstall"),
                        (dialog, button) -> showThemeUninstall())
                .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                .show();
    }

    private void selectThemeFile() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(picker, REQUEST_THEME_FILE);
    }

    private void showThemeUninstall() {
        List<AndroidThemeManager.Theme> installed = AndroidThemeManager.available(this).stream()
                .filter(t -> !t.builtIn()).toList();
        if (installed.isEmpty()) {
            Toast.makeText(this, AndroidLang.t(this, "android.theme.noCustom"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = installed.stream().map(AndroidThemeManager.Theme::name)
                .toArray(String[]::new);
        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.theme.uninstall"))
                .setItems(labels, (dialog, position) -> {
                    AndroidThemeManager.Theme theme = installed.get(position);
                    dialogBuilder()
                            .setTitle(AndroidLang.t(this, "android.theme.uninstall"))
                            .setMessage(AndroidLang.format(this, "android.theme.deleteConfirm", theme.name()))
                            .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                            .setPositiveButton(AndroidLang.t(this, "mobile.a089"), (d, w) -> {
                                try {
                                    AndroidThemeManager.uninstall(this, theme.id());
                                    Toast.makeText(this, AndroidLang.t(this, "android.theme.deleted"),
                                            Toast.LENGTH_SHORT).show();
                                    refreshThemeAppearance();
                                } catch (IOException error) { showThemeError(error); }
                            })
                            .show();
                })
                .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                .show();
    }

    private void showThemeError(Exception error) {
        String text = AndroidLang.tr(this, error.getMessage());
        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.theme.error.title"))
                .setMessage(text == null ? error.toString() : text)
                .setPositiveButton(AndroidLang.t(this, "mobile.a027"), null)
                .show();
    }

    /**
     * The choice is GLOBAL, stored in the same preference the mobile app
     * contexts and isolated .ncapp language capability already consult.
     */
    private void showLanguageSettings() {
        List<AndroidLang.LanguageOption> options = AndroidLang.availableLanguages(this);
        android.view.ContextThemeWrapper dialogContext = new android.view.ContextThemeWrapper(
                this, AndroidThemeManager.dialogTheme(this));
        Spinner selector = new Spinner(dialogContext);
        ArrayAdapter<AndroidLang.LanguageOption> adapter = new ArrayAdapter<>(
                dialogContext, android.R.layout.simple_spinner_dropdown_item, options);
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

        dialogBuilder()
                .setTitle(AndroidLang.t(this, "android.lang.settings"))
                .setView(form)
                .setNeutralButton(AndroidLang.t(this, "android.lang.import"),
                        (dialog, index) -> selectLanguageFile())
                .setNegativeButton(AndroidLang.t(this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(this, "mobile.a025"), (dialog, index) -> {
                    AndroidLang.LanguageOption value =
                            (AndroidLang.LanguageOption) selector.getSelectedItem();
                    if (value == null || value.code().equalsIgnoreCase(chosen)) return;
                    getSharedPreferences(NeuroCenterLocale.PREFERENCES, MODE_PRIVATE)
                            .edit().putString(NeuroCenterLocale.LANGUAGE, value.code()).commit();
                    AndroidLang.reload();
                    AndroidThemeManager.reload();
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
        showingPdf = false;
        List<NcappManager.InstalledApp> apps;
        try { apps = NcappManager.list(this); }
        catch (IOException error) {
            apps = List.of();
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b004") + AndroidLang.tr(MainActivity.this, error.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
        View home = MobileDashboard.create(this, apps, AndroidExternalApps.discover(this),
                new MobileDashboard.Actions() {
                    @Override public void openAgenda() { showAgenda(); }
                    @Override public void openPdf() { showPdf(); }
                    @Override public void openNcapp(NcappManager.InstalledApp app) { MainActivity.this.openNcapp(app); }
                    @Override public void openNative(AndroidExternalApps.InstalledApp app) {
                        try { AndroidExternalApps.launch(MainActivity.this, app); }
                        catch (RuntimeException error) {
                            Toast.makeText(MainActivity.this, AndroidLang.t(MainActivity.this, "mobile.b005") + AndroidLang.tr(MainActivity.this, error.getMessage()),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                    @Override public void pin(String id, String name) { pinToAndroidHome(id, name); }
                    @Override public void install() { selectExternalAppPackage(); }
                    @Override public void manage() { showExternalApps(); }
                    @Override public void permissions() { showExternalAppPermissions(); }
                });
        hostContent.removeAllViews();
        hostContent.addView(home);
        refreshOpenAppsLabel();
    }

    private void showAgenda() {
        if (hostContent == null) return;
        if (agendaScreen == null) agendaScreen = buildAgendaScreen();
        showingAgenda = true;
        showingPdf = false;
        agendaOpened = true;
        hostContent.removeAllViews();
        hostContent.addView(agendaScreen);
        MobileAppShortcuts.recordUse(this, MobileAppShortcuts.AGENDA_ID);
        refresh();
        updateBluetoothControls(BluetoothSyncService.isRunning());
        refreshOpenAppsLabel();
    }

    /** Built-in PDF reader, with the same ID as the Windows module. */
    private void showPdf() {
        if (hostContent == null) return;
        if (pdfReader == null) {
            pdfReader = new MobilePdfReader(this, this::selectPdfDocument, this::showHome);
        }
        showingAgenda = false;
        showingPdf = true;
        pdfOpened = true;
        hostContent.removeAllViews();
        hostContent.addView(pdfReader.view());
        MobileAppShortcuts.recordUse(this, MobileAppShortcuts.PDF_ID);
        refreshOpenAppsLabel();
    }

    private void selectPdfDocument() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("application/pdf");
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(picker, REQUEST_PDF_FILE);
        } catch (RuntimeException error) {
            Toast.makeText(this, AndroidLang.t(this, "android.pdf.error.uri"),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openExternalPdf(Uri source, String suggestedName) {
        showPdf();
        if (pdfReader == null) return;
        String display = suggestedName;
        try (Cursor cursor = getContentResolver().query(source,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null)
                display = cursor.getString(0);
        } catch (RuntimeException ignored) { }
        pdfReader.open(source, display);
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b006"),
                    Toast.LENGTH_LONG).show();
        } catch (IOException error) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b007") + AndroidLang.tr(MainActivity.this, error.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void pinToAndroidHome(String id, String name) {
        if (!MobileAppShortcuts.requestHomeShortcut(this, id, name)) {
            dialogBuilder()
                    .setTitle(AndroidLang.t(MainActivity.this, "mobile.b008"))
                    .setMessage(AndroidLang.t(MainActivity.this, "mobile.b009")
                            + AndroidLang.t(MainActivity.this, "mobile.b010"))
                    .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a027"), null).show();
        }
    }

    private void refreshOpenAppsLabel() {
        if (openAppsButton == null) return;
        int count = (agendaOpened ? 1 : 0) + (pdfOpened ? 1 : 0)
                + NcappUiController.openAppIds(this).size();
        openAppsButton.setText(AndroidLang.t(MainActivity.this, "mobile.c001") + count + AndroidLang.tr(MainActivity.this, ") ▾"));
    }

    private void showOpenAppsMenu(View anchor) {
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(10), dp(10), dp(10), dp(10));
        menu.setBackground(MobileDashboard.shape(AndroidThemeManager.palette(this).surface(), dp(14)));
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
            appendOpenAppRow(menu, AndroidLang.t(MainActivity.this, "mobile.a005"), () -> {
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
        if (pdfOpened) {
            appendOpenAppRow(menu, AndroidLang.t(this, "android.pdf.title"), () -> {
                popup.dismiss();
                showPdf();
            }, () -> {
                pdfOpened = false;
                if (pdfReader != null) { pdfReader.dispose(); pdfReader = null; }
                if (showingPdf) showHome();
                refreshOpenAppsLabel();
                popup.dismiss();
            }, false);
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
        if (!agendaOpened && !pdfOpened && openIds.isEmpty()) {
            TextView empty = text(AndroidLang.t(MainActivity.this, "mobile.a004"), 13, false);
            empty.setTextColor(AndroidThemeManager.palette(this).secondaryText());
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
                ? AndroidLang.t(MainActivity.this, "mobile.d002") + name + AndroidLang.t(MainActivity.this, "mobile.c002")
                : AndroidLang.t(MainActivity.this, "mobile.c003") + name);
        x.setOnClickListener(v -> close.run());
        row.addView(x, new LinearLayout.LayoutParams(dp(46), dp(48)));
        menu.addView(row);
    }

    @Override public void onBackPressed() {
        if (showingAgenda || showingPdf) { showHome(); return; }
        super.onBackPressed();
    }

    private View buildAgendaScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(12));
        root.setBackground(AndroidThemeManager.wallpaper(this));

        TextView heading = new TextView(this);
        heading.setText(AndroidLang.t(MainActivity.this, "mobile.a005"));
        heading.setTextColor(AndroidThemeManager.palette(this).foreground());
        heading.setTextSize(26);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(heading);

        pageTitle = new TextView(this);
        pageTitle.setTextSize(14);
        pageTitle.setTextColor(AndroidThemeManager.palette(this).foreground());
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
        Button newTask = button(AndroidLang.t(MainActivity.this, "mobile.a008"));
        newTask.setOnClickListener(v -> showEntryDialog(null, AgendaEntry.TASK));
        Button newEvent = button(AndroidLang.t(MainActivity.this, "mobile.a009"));
        newEvent.setOnClickListener(v -> showEntryDialog(null, AgendaEntry.EVENT));
        actions.addView(newTask, weight());
        actions.addView(newEvent, weight());
        root.addView(actions);

        bluetoothButton = button(AndroidLang.t(MainActivity.this, "mobile.a010"));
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

        syncStatus = text(AndroidLang.t(MainActivity.this, "mobile.a014"), 12, false);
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
                        result = AndroidLang.t(MainActivity.this, "mobile.b011") + e;
                    }
                    String message = result;
                    runOnUiThread(() -> {
                        try { unbindService(this); } catch (IllegalArgumentException ignored) {}
                        dialogBuilder()
                                .setTitle(AndroidLang.t(MainActivity.this, "mobile.d003"))
                                .setMessage(message + AndroidLang.t(MainActivity.this, "mobile.c004")
                                        + AndroidLang.t(MainActivity.this, "mobile.b013")
                                        + AndroidLang.t(MainActivity.this, "mobile.b014"))
                                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a027"), null).show();
                    });
                });
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                Toast.makeText(MainActivity.this, AndroidLang.t(MainActivity.this, "mobile.b015"), Toast.LENGTH_LONG).show();
            }
        };
        if (!bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b016"),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showExternalApps() {
        final List<NcappManager.InstalledApp> installed;
        try {
            installed = NcappManager.list(this);
        } catch (IOException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b017") + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
            return;
        }

        AlertDialog.Builder dialog = dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.a097"))
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a086"), (d, w) -> selectExternalAppPackage())
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a028"), null);
        if (installed.isEmpty()) {
            dialog.setMessage(AndroidLang.t(MainActivity.this, "mobile.a098")
                    + AndroidLang.t(MainActivity.this, "mobile.a099"));
        } else {
            String[] labels = new String[installed.size()];
            for (int i = 0; i < installed.size(); i++) {
                NcappManager.InstalledApp app = installed.get(i);
                labels[i] = app.name() + "  ·  " + AndroidLang.tr(MainActivity.this, app.version());
            }
            dialog.setItems(labels, (d, which) -> {
                NcappManager.InstalledApp app = installed.get(which);
                dialogBuilder()
                        .setTitle(app.name())
                        .setMessage(AndroidLang.t(MainActivity.this, "mobile.d004") + app.id() + AndroidLang.tr(MainActivity.this, ".ncapp\n")
                                + AndroidLang.t(MainActivity.this, "mobile.b018") + app.mobileClass()
                                + AndroidLang.t(MainActivity.this, "mobile.b019"))
                        .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a085"), (a, b) -> openNcapp(app))
                        .setNeutralButton(AndroidLang.t(MainActivity.this, "mobile.a089"), (a, b) -> uninstallNcapp(app))
                        .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a028"), null)
                        .show();
            });
        }
        dialog.show();
    }

    private void uninstallNcapp(NcappManager.InstalledApp app) {
        dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.b020") + app.name())
                .setMessage(AndroidLang.t(MainActivity.this, "mobile.a101"))
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a089"), (d, w) -> {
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
                            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b021")
                                    + AndroidLang.t(MainActivity.this, "mobile.b022"), Toast.LENGTH_LONG).show();
                            return;
                        }
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.a100"),
                                Toast.LENGTH_SHORT).show();
                    } catch (IOException ex) {
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b023") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null).show();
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
                            throw new SecurityException(AndroidLang.t(MainActivity.this, "mobile.b024"));
                        }
                        String digest = worker.sha256(archive);
                        if (!app.sha256().equals(digest)) {
                            throw new SecurityException(AndroidLang.t(MainActivity.this, "mobile.b025"));
                        }
                        outcome = "Comprobado: el proceso aislado puede leer el archivo "
                                + AndroidLang.t(MainActivity.this, "mobile.b026");
                    } catch (Exception ex) {
                        outcome = AndroidLang.t(MainActivity.this, "mobile.b027") + AndroidLang.tr(MainActivity.this, ex.getMessage());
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
                Toast.makeText(MainActivity.this, AndroidLang.t(MainActivity.this, "mobile.b028"), Toast.LENGTH_SHORT).show();
            }
        };
        try {
            boolean started = bindIsolatedService(serviceIntent, Context.BIND_AUTO_CREATE,
                    "ncapp_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                    getMainExecutor(), connection);
            if (!started) {
                Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b029"), Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b030") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showExternalAppPermissions() {
        final List<NcappManager.InstalledApp> ncapps;
        try {
            ncapps = NcappManager.list(this);
        } catch (IOException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b031") + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
            return;
        }
        final List<com.neurocenter.core.AndroidExternalApps.InstalledApp> apks =
                com.neurocenter.core.AndroidExternalApps.discover(this);
        if (ncapps.isEmpty() && apks.isEmpty()) {
            dialogBuilder().setTitle(AndroidLang.t(MainActivity.this, "mobile.a090"))
                    .setMessage(AndroidLang.t(MainActivity.this, "mobile.a102"))
                    .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a027"), null).show();
            return;
        }
        String[] labels = new String[ncapps.size() + apks.size()];
        for (int i = 0; i < ncapps.size(); i++)
            labels[i] = ncapps.get(i).name() + " (.ncapp)";
        for (int i = 0; i < apks.size(); i++)
            labels[ncapps.size() + i] = apks.get(i).name() + " (APK)";
        dialogBuilder().setTitle(AndroidLang.t(MainActivity.this, "mobile.a091"))
                .setItems(labels, (dialog, which) -> {
                    if (which < ncapps.size()) editExternalAppPermissions(ncapps.get(which));
                    else editNativeAppPermissions(apks.get(which - ncapps.size()));
                })
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null).show();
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b032") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (controls.isEmpty()) options.addView(
                text("Este APK no declara capacidades de NeuroCenter.", 15, false));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(options);
        AlertDialog dialog = dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.d005") + app.name())
                .setView(scroll).setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a025"), null).create();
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
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b033") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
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
        AlertDialog dialog = dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.d005") + app.name())
                .setView(scroll)
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a025"), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    try {
                        for (java.util.Map.Entry<String, android.widget.Spinner> item : controls.entrySet()) {
                            int choice = item.getValue().getSelectedItemPosition();
                            NcappPermissionStore.setDecision(this, app, item.getKey(),
                                    choice == 0 ? null : choice == 1);
                        }
                        dialog.dismiss();
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.a105"),
                                Toast.LENGTH_LONG).show();
                    } catch (RuntimeException ex) {
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b034") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b035") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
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
                        AndroidLang.t(MainActivity.this, "mobile.b036") + AndroidLang.tr(MainActivity.this, failure.getMessage()),
                        Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> {
                NcappManager.InstalledApp old = staged.previous();
                NcappManager.InstalledApp candidate = staged.candidate();
                boolean update = old != null;
                StringBuilder message = new StringBuilder(AndroidLang.t(MainActivity.this, "mobile.b037") + candidate.name()
                        + "\nID: " + candidate.id()
                        + AndroidLang.t(MainActivity.this, "mobile.b038") + AndroidLang.tr(MainActivity.this, candidate.version()));
                if (update) {
                    message.append(AndroidLang.t(MainActivity.this, "mobile.b039")).append(AndroidLang.tr(MainActivity.this, old.version()));
                    java.util.Set<String> newPerms =
                            new java.util.HashSet<>(candidate.declaredPermissions());
                    newPerms.removeAll(old.declaredPermissions());
                    if (!newPerms.isEmpty())
                        message.append("\n\nNuevos permisos declarados (sin conceder): ")
                                .append(String.join(", ", newPerms));
                    message.append(AndroidLang.t(MainActivity.this, "mobile.b040"));
                    message.append(AndroidLang.t(MainActivity.this, "mobile.b041"));
                    message.append(AndroidLang.t(MainActivity.this, "mobile.b042"));
                    message.append("\n\nComprueba que el nuevo paquete sea de confianza.");
                }
                dialogBuilder()
                        .setTitle(update ? AndroidLang.t(MainActivity.this, "mobile.b044") : AndroidLang.t(MainActivity.this, "mobile.b045"))
                        .setMessage(message.toString())
                        .setPositiveButton(update ? AndroidLang.t(MainActivity.this, "mobile.a088") : AndroidLang.t(MainActivity.this, "mobile.a087"), (dialog, choice) -> {
                            if (update) NcappUiController.closeForApp(this, old.id());
                            ncappExecutor.execute(() -> {
                                String outcome;
                                try {
                                    NcappManager.InstalledApp installed = NcappManager.activate(this, staged);
                                    outcome = (update ? "Actualizada " : "Instalada ")
                                            + installed.name() + " (" + AndroidLang.tr(MainActivity.this, installed.version()) + ").";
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
                                    outcome = AndroidLang.t(MainActivity.this, "mobile.b047") + AndroidLang.tr(MainActivity.this, failure.getMessage());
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
                        .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), (dialog, choice) -> NcappManager.discard(staged))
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
            addEntries(dayEntries, AndroidLang.t(MainActivity.this, "mobile.a044"));
        } else {
            List<AgendaEntry> pending = new ArrayList<>(store.pendingTasks());
            pageTitle.setText(pending.size() + (pending.size() == 1 ? AndroidLang.t(MainActivity.this, "mobile.a046") : AndroidLang.t(MainActivity.this, "mobile.a047")));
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
        card.setBackground(MobileDashboard.shape(AndroidThemeManager.palette(this).surface(), dp(12)));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(8);
        card.setLayoutParams(cardParams);

        String kind = entry.isEvent()
                ? AndroidLang.t(this, "mobile.a049") : AndroidLang.t(this, "mobile.a048");
        TextView kindLabel = text(kind + " · " + AgendaDateFormat.displayStored(entry.date,
                AndroidLang.t(this, "agenda.date.invalid"))
                + (entry.time == null || entry.time.trim().isEmpty() ? "" : " · " + entry.time), 12, true);
        card.addView(kindLabel);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        if (!entry.isEvent()) {
            CheckBox done = new CheckBox(this);
            done.setChecked(entry.done);
            done.setEnabled(AgendaDateFormat.isValidStored(entry.date));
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

        EditText title = field(AndroidLang.t(MainActivity.this, "mobile.a036"), candidate.title, InputType.TYPE_CLASS_TEXT);
        final LocalDate[] chosenDate = {candidate.localDate() == null
                ? selectedDate : candidate.localDate()};
        Button date = button("Fecha: " + AgendaDateFormat.display(chosenDate[0]));
        date.setContentDescription(AndroidLang.t(MainActivity.this, "mobile.b048"));
        date.setOnClickListener(v -> {
            LocalDate initial = chosenDate[0];
            new DatePickerDialog(this, AndroidThemeManager.dialogTheme(this),
                    (picker, year, zeroBasedMonth, day) -> {
                chosenDate[0] = AgendaDateFormat.fromPicker(year, zeroBasedMonth, day);
                date.setText(AndroidLang.t(MainActivity.this, "mobile.a038") + AgendaDateFormat.display(chosenDate[0]));
            }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth()).show();
        });

        final LocalTime[] chosenTime = {candidate.localTime()};
        DateTimeFormatter clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("es-ES"));
        Button time = button((event ? AndroidLang.t(MainActivity.this, "mobile.a039") : AndroidLang.t(MainActivity.this, "mobile.a040"))
                + (chosenTime[0] == null ? "Seleccionar" : chosenTime[0].format(clockFormat)));
        time.setOnClickListener(v -> {
            LocalTime initial = chosenTime[0] == null ? LocalTime.now() : chosenTime[0];
            new TimePickerDialog(this, AndroidThemeManager.dialogTheme(this),
                    (picker, hour, minute) -> {
                chosenTime[0] = LocalTime.of(hour, minute);
                time.setText((event ? AndroidLang.t(MainActivity.this, "mobile.a039") : AndroidLang.t(MainActivity.this, "mobile.a040")) + chosenTime[0].format(clockFormat));
            }, initial.getHour(), initial.getMinute(), true).show();
        });

        EditText notes = field("Notas", candidate.notes,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        form.addView(title);
        form.addView(date);
        form.addView(time);
        if (!event) {
            Button noDeadlineTime = button(AndroidLang.t(MainActivity.this, "mobile.a041"));
            noDeadlineTime.setOnClickListener(v -> {
                chosenTime[0] = null;
                time.setText(AndroidLang.t(MainActivity.this, "mobile.c006"));
            });
            form.addView(noDeadlineTime);
            form.addView(notes);
        }

        AlertDialog dialog = dialogBuilder()
                .setTitle(existing == null ? (event ? AndroidLang.t(MainActivity.this, "mobile.a032") : AndroidLang.t(MainActivity.this, "mobile.a033"))
                        : (event ? AndroidLang.t(MainActivity.this, "mobile.a034") : AndroidLang.t(MainActivity.this, "mobile.a035")))
                .setView(form)
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a025"), null)
                .create();

        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String cleanTitle = title.getText().toString().trim();
                if (cleanTitle.isEmpty()) throw new IllegalArgumentException(AndroidLang.t(MainActivity.this, "mobile.a050"));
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
                Toast.makeText(this, AndroidLang.tr(MainActivity.this, ex.getMessage()) == null ? AndroidLang.t(MainActivity.this, "mobile.a052") : AndroidLang.tr(MainActivity.this, ex.getMessage()),
                        Toast.LENGTH_LONG).show();
            }
        }));
        dialog.show();
    }

    private void confirmDelete(AgendaEntry entry) {
        dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.a053"))
                .setMessage(AndroidLang.t(MainActivity.this, "mobile.d010") + safe(entry.title) + AndroidLang.tr(MainActivity.this, "»?"))
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null)
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a024"), (dialog, which) -> {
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
        bluetoothButton.setText(active ? AndroidLang.t(MainActivity.this, "mobile.a011") : AndroidLang.t(MainActivity.this, "mobile.a010"));
        bluetoothButton.setEnabled(!usbSyncActive);
        if (usbButton != null) usbButton.setEnabled(!active && !usbSyncActive);
        updateLinkedDevices();
    }

    private void updateLinkedDevices() {
        if (linkedDevicesStatus == null || store == null) return;
        List<AgendaSyncJournal.PeerInfo> peers = store.linkedPeers();
        if (peers.isEmpty()) {
            linkedDevicesStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a016"));
            return;
        }

        StringBuilder status = new StringBuilder(AndroidLang.t(this, "android.devices.countPrefix"))
                .append(peers.size()).append("):");
        for (AgendaSyncJournal.PeerInfo peer : peers) {
            int pending = peer.pendingOperations;
            status.append("\n• ")
                    .append(safe(peer.deviceName))
                    .append(pending == 0
                            ? AndroidLang.t(this, "mobile.a020")
                            : " — " + pending + (pending == 1
                                    ? AndroidLang.t(this, "mobile.a021")
                                    : AndroidLang.t(this, "mobile.a022")));
        }
        linkedDevicesStatus.setText(status.toString());
    }

    private void showLinkedDevicesDialog() {
        if (store == null) return;
        List<AgendaSyncJournal.PeerInfo> peers = store.linkedPeers();
        if (peers.isEmpty()) {
            dialogBuilder()
                    .setTitle(AndroidLang.t(MainActivity.this, "mobile.a018"))
                    .setMessage(AndroidLang.t(MainActivity.this, "mobile.a019"))
                    .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a028"), null).show();
            return;
        }
        String[] labels = new String[peers.size()];
        for (int i = 0; i < peers.size(); i++) {
            AgendaSyncJournal.PeerInfo peer = peers.get(i);
            String name = peer.deviceName == null || peer.deviceName.isBlank()
                    ? peer.deviceId : peer.deviceName;
            labels[i] = name + (peer.pendingOperations == 0 ? AndroidLang.t(MainActivity.this, "mobile.a020")
                    : " — " + peer.pendingOperations + " operaciones pendientes");
        }
        dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.a018"))
                .setItems(labels, (dialog, selected) -> showLinkedDeviceDetails(peers.get(selected)))
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a028"), null)
                .show();
    }

    private void showLinkedDeviceDetails(AgendaSyncJournal.PeerInfo peer) {
        String name = peer.deviceName == null || peer.deviceName.isBlank()
                ? peer.deviceId : peer.deviceName;
        String lastSeen = peer.lastSeenAt == 0 ? AndroidLang.t(this, "android.devices.noData")
                : java.text.DateFormat.getDateTimeInstance().format(
                        new java.util.Date(peer.lastSeenAt));
        dialogBuilder()
                .setTitle(name)
                .setMessage(AndroidLang.t(MainActivity.this, "mobile.device.idPrefix") + peer.deviceId
                        + AndroidLang.t(MainActivity.this, "mobile.b050") + lastSeen
                        + AndroidLang.t(MainActivity.this, "mobile.b051") + peer.pendingOperations
                        + AndroidLang.t(MainActivity.this, "mobile.b052")
                        + AndroidLang.t(MainActivity.this, "mobile.b053"))
                .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a029"), (dialog, which) -> showLinkedDevicesDialog())
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a031"), (dialog, which) -> {
                    if (usbSyncActive || BluetoothSyncService.isRunning()) {
                        dialogBuilder()
                                .setTitle(AndroidLang.t(MainActivity.this, "mobile.d012"))
                                .setMessage(AndroidLang.t(MainActivity.this, "mobile.b054"))
                                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a027"), null).show();
                        return;
                    }
                    dialogBuilder()
                            .setTitle(AndroidLang.t(MainActivity.this, "mobile.b055"))
                            .setMessage(AndroidLang.t(MainActivity.this, "mobile.d013") + name + AndroidLang.t(MainActivity.this, "mobile.d011")
                                    + AndroidLang.t(MainActivity.this, "mobile.b056")
                                    + AndroidLang.t(MainActivity.this, "mobile.b057"))
                            .setNegativeButton(AndroidLang.t(MainActivity.this, "mobile.a026"), null)
                            .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a031"), (confirmation, index) -> {
                                try {
                                    if (store.unlinkPeer(peer.deviceId)) {
                                        updateLinkedDevices();
                                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b058"),
                                                Toast.LENGTH_LONG).show();
                                    }
                                } catch (RuntimeException error) {
                                    dialogBuilder()
                                            .setTitle(AndroidLang.t(MainActivity.this, "mobile.b059"))
                                            .setMessage(AndroidLang.tr(MainActivity.this, error.getMessage()))
                                            .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a027"), null).show();
                                }
                            }).show();
                }).show();
    }

    private void showUsbInstructions() {
        dialogBuilder()
                .setTitle(AndroidLang.t(MainActivity.this, "mobile.a054"))
                .setMessage(AndroidLang.t(MainActivity.this, "mobile.b060")
                        + AndroidLang.t(MainActivity.this, "mobile.b061")
                        + AndroidLang.t(MainActivity.this, "mobile.b062")
                        + AndroidLang.t(MainActivity.this, "mobile.b063")
                        + AndroidLang.t(MainActivity.this, "mobile.b064"))
                .setPositiveButton(AndroidLang.t(MainActivity.this, "mobile.a030"), null)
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
        syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a058"));
    }

    private void openUsbAccessory(UsbAccessory accessory) {
        if (usbSyncActive || usbAccessoryDescriptor != null) return;
        if (BluetoothSyncService.isRunning()) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b065"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (manager == null) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b066"), Toast.LENGTH_LONG).show();
            return;
        }

        ParcelFileDescriptor descriptor = manager.openAccessory(accessory);
        if (descriptor == null) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b067"), Toast.LENGTH_LONG).show();
            return;
        }

        usbAccessoryDescriptor = descriptor;
        usbSyncActive = true;
        bluetoothButton.setEnabled(false);
        usbButton.setEnabled(true);
        usbButton.setText(AndroidLang.t(MainActivity.this, "mobile.a013"));
        syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a055"));

        syncExecutor.execute(() -> {
            String failure = null;
            try {
                FileInputStream input = new FileInputStream(descriptor.getFileDescriptor());
                FileOutputStream output = new FileOutputStream(descriptor.getFileDescriptor());
                AgendaSyncProtocol.runServerSession(
                        input, output, store, this::mergeOnMainThread,
                        () -> usbSyncActive,
                        () -> runOnUiThread(() ->
                                syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a055"))));
            } catch (Exception ex) {
                failure = AndroidLang.tr(MainActivity.this, ex.getMessage()) == null ? ex.toString() : AndroidLang.tr(MainActivity.this, ex.getMessage());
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
                        usbButton.setText(AndroidLang.t(MainActivity.this, "mobile.a012"));
                    }
                    if (bluetoothButton != null) bluetoothButton.setEnabled(true);
                    if (error == null) {
                        syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a056"));
                        refresh();
                    } else {
                        syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.a057"));
                        Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b068") + error,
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b069"),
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b070"), Toast.LENGTH_LONG).show();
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b071") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION) {
            if (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this,
                        AndroidLang.t(MainActivity.this, "mobile.b072")
                                + AndroidLang.t(MainActivity.this, "mobile.b073"),
                        Toast.LENGTH_LONG).show();
            }
            continueBluetoothStart();
            return;
        }
        if (requestCode != REQUEST_BT_PERMISSIONS) return;

        boolean granted = grantResults.length > 0;
        for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (granted) requestBluetoothDiscoverability();
        else Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b074"),
                Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_ENABLE_BT) {
            if (resultCode == RESULT_OK) requestBluetoothDiscoverability();
            else Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b075"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (requestCode == REQUEST_DISCOVERABLE) {
            if (resultCode > 0) startBluetoothServer();
            else Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b076"), Toast.LENGTH_LONG).show();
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
                dialogBuilder()
                        .setTitle(AndroidLang.t(this, "android.lang.importError"))
                        .setMessage(AndroidLang.tr(MainActivity.this, error.getMessage()))
                        .setPositiveButton(AndroidLang.t(this, "mobile.a027"), null).show();
            }
        }
        if (requestCode == REQUEST_THEME_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            installThemeFromUri(data.getData());
            return;
        }
        if (requestCode == REQUEST_PDF_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            openExternalPdf(data.getData(), null);
            return;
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
            syncStatus.setText(AndroidLang.t(MainActivity.this, "mobile.b077"));
        } catch (RuntimeException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b078")
                    + AndroidLang.tr(MainActivity.this, ex.getMessage()), Toast.LENGTH_LONG).show();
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
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b079") + AndroidLang.tr(MainActivity.this, ex.getMessage()),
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
                throw new IOException(AndroidLang.t(MainActivity.this, "mobile.c008"));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(AndroidLang.t(MainActivity.this, "mobile.c009"), ex);
        }

        if (failure.get() != null) {
            throw new IOException(AndroidLang.t(MainActivity.this, "mobile.c010"), failure.get());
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
        if (pdfReader != null) { pdfReader.dispose(); pdfReader = null; }
        super.onDestroy();
    }

    private void save() {
        try {
            store.save();
        } catch (UncheckedIOException ex) {
            Toast.makeText(this, AndroidLang.t(MainActivity.this, "mobile.b080") + AndroidLang.tr(MainActivity.this, ex.getCause().getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this, AndroidThemeManager.dialogTheme(this));
    }

    private EditText field(String hint, String value, int inputType) {
        EditText field = new EditText(this);
        field.setSingleLine(inputType != (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        field.setInputType(inputType);
        field.setHint(AndroidLang.tr(this, hint));
        field.setText(value == null ? "" : value);
        AndroidThemeManager.Palette colors = AndroidThemeManager.palette(this);
        field.setTextColor(colors.foreground());
        field.setHintTextColor(colors.secondaryText());
        return field;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(AndroidLang.tr(this, label));
        button.setAllCaps(false);
        AndroidThemeManager.Palette colors = AndroidThemeManager.palette(this);
        button.setTextColor(colors.secondaryButtonText());
        button.setBackground(MobileDashboard.shape(colors.secondaryButton(), dp(9)));
        return button;
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(AndroidLang.tr(this, value));
        view.setTextSize(size);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setTextColor(AndroidThemeManager.palette(this).foreground());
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
