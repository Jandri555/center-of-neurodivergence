package com.neurocenter.core;

import com.neurocenter.api.NeuroCenterCapabilities;
import com.neurocenter.core.AndroidLang;

import android.app.Activity;
import android.app.AlertDialog;
  import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.os.ParcelFileDescriptor;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.neurocenter.api.INcappWorker;
import com.neurocenter.apps.agenda.NcappHostServices;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Convierte JSON declarado por una .ncapp en controles Android normales,
 * sin permitir que la clase Java acceda a Views ni al proceso principal.
 */
public final class NcappUiController {
    private static final Map<Activity, List<Session>> ACTIVE = new WeakHashMap<>();
    private static final String LOG_TAG = "NeuroCenter-NCAPP";

    private NcappUiController() {}

    public static void open(Activity activity, NcappManager.InstalledApp app) {
        if (showForApp(activity, app.id())) return;
        Session session = new Session(activity, app);
        synchronized (ACTIVE) {
            ACTIVE.computeIfAbsent(activity, ignored -> new ArrayList<>()).add(session);
        }
        session.start();
    }

    /** Hidden .ncapp sessions remain running until explicitly closed, as on desktop. */
    public static List<String> openAppIds(Activity activity) {
        synchronized (ACTIVE) {
            List<Session> sessions = ACTIVE.get(activity);
            if (sessions == null) return List.of();
            List<String> ids = new ArrayList<>();
            for (Session session : sessions) {
                if (!session.closed && !ids.contains(session.app.id())) ids.add(session.app.id());
            }
            return List.copyOf(ids);
        }
    }

    public static boolean showForApp(Activity activity, String id) {
        synchronized (ACTIVE) {
            List<Session> sessions = ACTIVE.get(activity);
            if (sessions == null) return false;
            for (Session session : sessions) {
                if (!session.closed && session.app.id().equals(id)) {
                    activity.runOnUiThread(() -> session.dialog.show());
                    return true;
                }
            }
        }
        return false;
    }

    /** Close only an app's isolated sessions before replacing its archive. */
    public static void closeForApp(Activity activity, String appId) {
        List<Session> matches = new ArrayList<>();
        synchronized (ACTIVE) {
            List<Session> sessions = ACTIVE.get(activity);
            if (sessions != null) {
                for (Session session : sessions)
                    if (session.app.id().equals(appId)) matches.add(session);
            }
        }
        for (Session session : matches) {
            session.close();
            session.dialog.dismiss();
        }
    }

    public static void closeAll(Activity activity) {
        List<Session> sessions;
        synchronized (ACTIVE) {
            sessions = ACTIVE.remove(activity);
        }
        if (sessions != null) for (Session session : new ArrayList<>(sessions)) session.close();
    }

    private static final class Session {
        private final Activity activity;
        private final NcappManager.InstalledApp app;
        private final AndroidAppLang appLanguage;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private Runnable watchdog;
        private final LinearLayout panel;
        private final AlertDialog dialog;
        private ServiceConnection connection;
        private INcappWorker worker;
        private boolean bound;
        private volatile boolean closed;
        private volatile boolean failed;
        private volatile int isolatedPid;
        private volatile String phase = "mobile.b084";
        private final long createdAt = System.currentTimeMillis();
        private int remainingHostRequests = 8;
        private NcappCrashDiagnostics crashCapture;
        private String failureSummary;
        private TextView failureView;

        Session(Activity activity, NcappManager.InstalledApp app) {
            this.activity = activity;
            this.app = app;
            this.appLanguage = AndroidAppLang.forApp(activity, app);
            panel = new LinearLayout(activity);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackgroundColor(AndroidThemeManager.palette(activity).panel());
            panel.setPadding(dp(16), dp(12), dp(16), dp(12));
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(panel);
            dialog = new AlertDialog.Builder(activity, AndroidThemeManager.dialogTheme(activity))
                    .setTitle(appLanguage.t("app.name", app.name()))
                    .setView(scroll)
                    .setPositiveButton(AndroidLang.t(activity, "mobile.b083"), (d, w) -> close())
                    .setNeutralButton(AndroidLang.t(activity, "mobile.b082"), (d, w) -> { /* Keep the isolated session running. */ })
                    .create();
            // Android back/outside tap minimizes rather than killing this Java session.
        }

        void start() {
            showText(AndroidLang.t(activity, "mobile.b085"));
            dialog.show();
            armTimeout(20000, AndroidLang.t(activity, "mobile.c014")
                    + AndroidLang.t(activity, "mobile.d015")
                    + AndroidLang.t(activity, "mobile.c015"));
            Intent intent = new Intent(activity, NcappWorkerService.class);
            connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                    if (closed || failed) return;
                    Log.i(LOG_TAG, AndroidLang.t(activity, "mobile.c016") + name.flattenToShortString());
                    worker = INcappWorker.Stub.asInterface(binder);
                    armTimeout(180000, AndroidLang.t(activity, "mobile.c017")
                            + AndroidLang.t(activity, "mobile.c018"));
                    showText(AndroidLang.t(activity, "mobile.b086"));
                    executor.execute(Session.this::launch);
                }

                @Override public void onServiceDisconnected(ComponentName name) {
                    worker = null;
                    error(AndroidLang.t(activity, "mobile.c019")
                            + AndroidLang.t(activity, "mobile.c020"));
                }

                @Override public void onNullBinding(ComponentName name) {
                    error(AndroidLang.t(activity, "mobile.c021"));
                }

                @Override public void onBindingDied(ComponentName name) {
                    error(AndroidLang.t(activity, "mobile.c022"));
                }
            };
            try {
                bound = activity.bindIsolatedService(intent, Context.BIND_AUTO_CREATE,
                        "ncapp_" + UUID.randomUUID().toString().replace("-", ""),
                        activity.getMainExecutor(), connection);
                if (!bound) error(AndroidLang.t(activity, "mobile.c023"));
            } catch (RuntimeException ex) {
                error(AndroidLang.t(activity, "mobile.c024") + failureDetail(ex));
            }
        }

        void launch() {
            try {
                showText(AndroidLang.t(activity, "mobile.b087"));
                NcappManager.InstalledApp current = NcappManager.inspect(app.archive());
                if (!current.id().equals(app.id())
                        || !current.mobileClass().equals(app.mobileClass())
                        || !current.sha256().equals(app.sha256())) {
                    throw new SecurityException(AndroidLang.t(activity, "mobile.c025"));
                }
                if (worker == null || !worker.isIsolated()) {
                    throw new SecurityException(AndroidLang.t(activity, "mobile.c026"));
                }
                isolatedPid = worker.processPid();
                Log.i(LOG_TAG, "Worker aislado PID=" + isolatedPid + " para " + app.id());
                showText(AndroidLang.t(activity, "mobile.b088"));
                String ping = worker.diagnosticPing();
                Log.i(LOG_TAG, AndroidLang.t(activity, "mobile.c027") + ping);
                if (!ping.startsWith("OK:")) {
                    error(AndroidLang.t(activity, "mobile.c028") + ping);
                    return;
                }
                showText(AndroidLang.t(activity, "mobile.b089"));
                // Separate open() calls create separate kernel file
                // descriptions. Never reuse a consumed SHA-256 stream for
                // execution: dup() would share the read offset across Binder.
                showText(AndroidLang.t(activity, "mobile.b090"));
                String jarCheck;
                try (ParcelFileDescriptor diagnosticArchive = ParcelFileDescriptor.open(
                        app.archive(), ParcelFileDescriptor.MODE_READ_ONLY)) {
                    Log.i(LOG_TAG, "DIAG 1: enviando FD exclusivo de verificación, PID="
                            + isolatedPid);
                    jarCheck = worker.checkArchive(diagnosticArchive, app.sha256());
                }
                Log.i(LOG_TAG, "DIAG 1: " + jarCheck);
                if (!jarCheck.startsWith("OK:")) {
                    error(AndroidLang.t(activity, "mobile.c029") + jarCheck);
                    return;
                }
                try (ParcelFileDescriptor archive = ParcelFileDescriptor.open(
                             app.archive(), ParcelFileDescriptor.MODE_READ_ONLY)) {
                    showText(AndroidLang.t(activity, "mobile.b091"));
                    Log.i(LOG_TAG, "DIAG 2: comprobando datos JIMAGE del paquete");
                    String moduleCheck = worker.checkModules();
                    Log.i(LOG_TAG, "DIAG 2: " + moduleCheck);
                    if (!moduleCheck.startsWith("OK:")) {
                        error(AndroidLang.t(activity, "mobile.c030") + moduleCheck);
                        return;
                    }
                    showText(AndroidLang.t(activity, "mobile.b092"));
                    String nativeCheck = worker.checkNativeLibrary(
                            activity.getApplicationInfo().nativeLibraryDir);
                    Log.i(LOG_TAG, "DIAG 3: " + nativeCheck);
                    if (!nativeCheck.startsWith("OK:")) {
                        error(AndroidLang.t(activity, "mobile.c031") + nativeCheck);
                        return;
                    }
                    showText(AndroidLang.t(activity, "mobile.b093"));
                    showText(AndroidLang.t(activity, "mobile.b094"));
                    if (NcappCrashDiagnostics.enabled()) {
                        try {
                            crashCapture = NcappCrashDiagnostics.open(
                                    () -> mainHandler.post(this::refreshFailure));
                        } catch (IOException unavailable) {
                            Log.w(LOG_TAG, AndroidLang.t(activity, "mobile.c032"), unavailable);
                        }
                    }
                    String output;
                    try {
                        output = worker.launchApp(archive, app.mobileClass(),
                                app.sha256(), activity.getApplicationInfo().nativeLibraryDir,
                                crashCapture == null ? null : crashCapture.sink());
                    } finally {
                        if (crashCapture != null) crashCapture.closeSender();
                    }
                    disarmTimeout();
                    present(output);
                }
            } catch (Exception ex) {
                error(AndroidLang.t(activity, "mobile.c033") + failureDetail(ex));
            }
        }

        void action(String id) {
            if (closed || failed || worker == null) return;
            showText(AndroidLang.t(activity, "mobile.d016") + id + "»…");
            executor.execute(() -> {
                remainingHostRequests = 8;
                try {
                    present(worker.dispatchAction(id));
                } catch (Exception ex) {
                    error(AndroidLang.t(activity, "mobile.c034") + failureDetail(ex));
                }
            });
        }

        void present(String json) {
            if (closed || failed) return;
            if (json == null || json.startsWith("NCAPP_ERROR:")) {
                error(json == null ? AndroidLang.t(activity, "mobile.b095") : json);
                return;
            }
            try {
                if (json.length() > 32768) throw new IllegalArgumentException(AndroidLang.t(activity, "mobile.d017"));
                JSONObject screen = new JSONObject(json);
                JSONObject hostRequest = screen.optJSONObject("hostRequest");
                if (hostRequest != null) {
                    if (--remainingHostRequests < 0) {
                        throw new SecurityException(AndroidLang.t(activity, "mobile.d018"));
                    }
                    String capability = hostRequest.getString("capability");
                    if (!"agenda.read".equals(capability) && !"agenda.write".equals(capability)
                            && !NeuroCenterCapabilities.UI_LANGUAGE.equals(capability)) {
                        throw new SecurityException(AndroidLang.t(activity, "mobile.c035")
                                + capability);
                    }
                    String requestJson = hostRequest.toString();
                    if (NeuroCenterCapabilities.UI_LANGUAGE.equals(capability)) {
                        // Reading the host display language is not a dangerous
                        // capability and must not require manifest permissions.
                        executeHostRequest(capability, requestJson);
                        return;
                    }
                    if (!app.declaredPermissions().contains(capability)) {
                        deliverDenied(capability, AndroidLang.t(activity, "mobile.b096"));
                        return;
                    }
                    Boolean remembered = NcappPermissionStore.decision(activity, app, capability);
                    if (remembered != null) {
                        if (remembered) executeHostRequest(capability, requestJson);
                        else deliverDenied(capability, AndroidLang.t(activity, "mobile.b097"));
                    } else {
                        askForPermission(capability, requestJson);
                    }
                    return;
                }
                remainingHostRequests = 8;
                String title = appLanguage.t(screen.optString("titleKey"),
                        screen.optString("title", app.name()));
                String message = appLanguage.t(screen.optString("textKey"),
                        screen.optString("text", ""));
                if (title.length() > 180 || message.length() > 10000) {
                    throw new IllegalArgumentException(AndroidLang.t(activity, "mobile.b098"));
                }
                JSONArray actions = screen.optJSONArray("actions");
                if (actions != null && actions.length() > 12) {
                    throw new IllegalArgumentException(AndroidLang.t(activity, "mobile.b099"));
                }
                List<String[]> buttons = new ArrayList<>();
                if (actions != null) {
                    for (int i = 0; i < actions.length(); i++) {
                        JSONObject item = actions.getJSONObject(i);
                        String id = item.getString("id");
                        String label = appLanguage.t(item.optString("labelKey"),
                                item.optString("label", ""));
                        if (!id.matches("[A-Za-z0-9._-]{1,64}") || label.isBlank()
                                || label.length() > 100) {
                            throw new IllegalArgumentException(AndroidLang.t(activity, "mobile.b100"));
                        }
                        buttons.add(new String[]{id, label});
                    }
                }
                activity.runOnUiThread(() -> {
                    if (closed || failed) return;
                    dialog.setTitle(title);
                    panel.removeAllViews();
                    TextView copy = new TextView(activity);
                    copy.setText(message);
                    copy.setTextSize(16);
                    copy.setTextColor(AndroidThemeManager.palette(activity).foreground());
                    panel.addView(copy);
                    for (String[] item : buttons) {
                        Button button = new Button(activity);
                        button.setText(item[1]);
                        button.setAllCaps(false);
                        AndroidThemeManager.Palette colors = AndroidThemeManager.palette(activity);
                        button.setTextColor(colors.secondaryButtonText());
                        button.setBackground(MobileDashboard.shape(colors.secondaryButton(), dp(9)));
                        button.setOnClickListener(v -> action(item[0]));
                        panel.addView(button);
                    }
                });
            } catch (Exception ex) {
                error(AndroidLang.t(activity, "mobile.ncapp.ui.invalidUiPrefix") + failureDetail(ex));
            }
        }

        /** Request UI is owned exclusively by the host's Android Activity. */
        void askForPermission(String capability, String requestJson) {
            activity.runOnUiThread(() -> {
                if (closed || failed) return;
                final String[] choices = {
                        AndroidLang.t(activity, "mobile.a093"),
                        AndroidLang.t(activity, "mobile.a094"),
                        AndroidLang.t(activity, "mobile.a095"),
                        AndroidLang.t(activity, "mobile.a096")};
                String friendly = AndroidLang.tr(activity, switch (capability) {
                    case "agenda.read" -> AndroidLang.t(activity, "mobile.a108");
                    case "agenda.write" -> AndroidLang.t(activity, "mobile.a109");
                    case "network.connect" -> AndroidLang.t(activity, "mobile.a110");
                    case "credentials.access" -> AndroidLang.t(activity, "mobile.a111");
                    default -> capability;
                });
                new AlertDialog.Builder(activity, AndroidThemeManager.dialogTheme(activity))
                        .setTitle(AndroidLang.t(activity, "mobile.a107") + app.name())
                        .setMessage(AndroidLang.t(activity, "mobile.c036") + app.name() + AndroidLang.t(activity, "mobile.c037")
                                + friendly + AndroidLang.tr(activity, " (") + capability + AndroidLang.tr(activity, ")\n\n")
                                + AndroidLang.t(activity, "mobile.b101"))
                        .setItems(choices, (d, selection) -> {
                            try {
                                if (selection == 2 || selection == 3) {
                                    NcappPermissionStore.setDecision(activity, app, capability,
                                            selection == 2);
                                }
                                if (selection == 0 || selection == 2)
                                    executeHostRequest(capability, requestJson);
                                else
                                    deliverDenied(capability, AndroidLang.t(activity, "mobile.b102"));
                            } catch (Exception failure) {
                                deliverDenied(capability, AndroidLang.t(activity, "mobile.b103"));
                            }
                        })
                        .setOnCancelListener(d ->
                                deliverDenied(capability, AndroidLang.t(activity, "mobile.b104")))
                        .show();
            });
        }

        void executeHostRequest(String capability, String requestJson) {
            executor.execute(() -> {
                try {
                    if (closed || worker == null) return;
                    String result = NcappHostServices.handle(activity, app, requestJson, true);
                    present(worker.deliverHostResponse(capability, result));
                } catch (Exception failure) {
                    error(AndroidLang.t(activity, "mobile.c038") + failureDetail(failure));
                }
            });
        }

        void deliverDenied(String capability, String reason) {
            executor.execute(() -> {
                try {
                    if (closed || worker == null) return;
                    String response = new JSONObject().put("ok", false).put("error", reason).toString();
                    present(worker.deliverHostResponse(capability, response));
                } catch (Exception failure) {
                    error(AndroidLang.t(activity, "mobile.b105") + failureDetail(failure));
                }
            });
        }

        private String failureDetail(Throwable failure) {
            String detail = failure.getMessage();
            return AndroidLang.tr(activity, detail == null ? failure.toString() : detail);
        }

        void showText(String message) {
            phase = message;
            String localized = AndroidLang.tr(activity, message);
            activity.runOnUiThread(() -> {
                if (closed || failed) return;
                panel.removeAllViews();
                TextView copy = new TextView(activity);
                copy.setText(localized);
                copy.setTextSize(16);
                copy.setTextColor(AndroidThemeManager.palette(activity).foreground());
                panel.addView(copy);
            });
        }

        /** Even when HotSpot calls exit(), kernel pipe bytes survive. */
        void error(String message) {
            String report = "NeuroCenter Android " + com.neurocenter.BuildConfig.VERSION_NAME
                    + AndroidLang.t(activity, "mobile.report.package") + app.id()
                    + AndroidLang.t(activity, "mobile.report.pid")
                    + (isolatedPid > 0 ? isolatedPid : AndroidLang.t(activity, "mobile.report.disconnected"))
                    + AndroidLang.t(activity, "mobile.report.phase") + AndroidLang.tr(activity, phase)
                    + AndroidLang.t(activity, "mobile.report.error") + AndroidLang.tr(activity, message);
            Log.e(LOG_TAG, "Fallo .ncapp: " + report);
            activity.runOnUiThread(() -> {
                if (closed || failed) return;
                failed = true;
                failureSummary = report;
                clearWatchdog();
                // Preserve binding long enough to read original exit info.
                executor.shutdownNow();
                panel.removeAllViews();
                failureView = new TextView(activity);
                failureView.setTextSize(14);
                failureView.setTextColor(AndroidThemeManager.palette(activity).foreground());
                panel.addView(failureView);
                if (NcappCrashDiagnostics.enabled()) {
                    NcappCrashDiagnostics.addActions(
                            activity, panel, this::completeReport);
                }
                refreshFailure();
                mainHandler.postDelayed(this::refreshFailure, 1500);
                mainHandler.postDelayed(() -> {
                    if (!closed) releaseConnection();
                }, 4500);
            });
        }

        private String completeReport() {
            return NcappCrashDiagnostics.report(activity, failureSummary,
                    isolatedPid, createdAt, crashCapture);
        }

        private void refreshFailure() {
            if (closed || !failed || failureView == null) return;
            String report = completeReport();
            if (NcappCrashDiagnostics.enabled() && report.length() > 16000) {
                report = report.substring(0, 1200)
                        + AndroidLang.t(activity, "mobile.report.truncated")
                        + report.substring(report.length() - 13500);
            }
            failureView.setText(report);
        }

        void armTimeout(long millis, String message) {
            activity.runOnUiThread(() -> {
                if (closed || failed) return;
                clearWatchdog();
                watchdog = () -> error(message);
                mainHandler.postDelayed(watchdog, millis);
            });
        }

        void disarmTimeout() {
            activity.runOnUiThread(this::clearWatchdog);
        }

        private void clearWatchdog() {
            if (watchdog != null) {
                mainHandler.removeCallbacks(watchdog);
                watchdog = null;
            }
        }

        private void releaseConnection() {
            worker = null;
            if (bound && connection != null) {
                bound = false;
                try { activity.unbindService(connection); }
                catch (IllegalArgumentException ignored) { }
            }
        }

        void close() {
            if (closed) return;
            closed = true;
            clearWatchdog();
            executor.shutdownNow();
            releaseConnection();
            if (crashCapture != null) {
                crashCapture.close();
                crashCapture = null;
            }
            synchronized (ACTIVE) {
                List<Session> sessions = ACTIVE.get(activity);
                if (sessions != null) {
                    sessions.remove(this);
                    if (sessions.isEmpty()) ACTIVE.remove(activity);
                }
            }
            activity.runOnUiThread(() -> { if (dialog.isShowing()) dialog.dismiss(); });
        }

        private int dp(int value) {
            return Math.round(value * activity.getResources().getDisplayMetrics().density);
        }
    }
}
