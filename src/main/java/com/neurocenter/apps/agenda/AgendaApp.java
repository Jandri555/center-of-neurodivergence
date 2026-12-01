package com.neurocenter.apps.agenda;

import com.neurocenter.core.Lang;
import com.neurocenter.api.NeuroApp;
import com.neurocenter.api.AppContext;
import com.neurocenter.api.services.AgendaService;
import com.neurocenter.api.plugin.ServiceRegistry;
import com.neurocenter.core.AppPaths;

import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.Timer;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Agenda con calendario mensual y tareas por día.
 * Los avisos de los eventos funcionan desde que arranca la aplicación (no hace falta abrir la agenda).
 */
public final class AgendaApp implements NeuroApp {

    private final AgendaStore store;
    private AppContext context;
    private Timer reminderTimer;
    private AgendaPanel agendaPanel;


    public AgendaApp(ServiceRegistry services) {
        store = new AgendaStore(AppPaths.appDataDir("agenda").resolve("agenda.json"));
        store.load();
        services.register(AgendaService.class, store::importExternalTasks);
    }

    @Override public String id() { return "agenda"; }
    @Override public String name() { return Lang.t("reminder.001"); }

    @Override public String description() {
        return Lang.t("reminder.002");
    }

    @Override
    public void start(AppContext ctx) {
        this.context = ctx;
        reminderTimer = new Timer(30_000, e -> checkReminders());
        reminderTimer.setInitialDelay(3_000);
        reminderTimer.start();
    }

    @Override
    public JComponent createPanel(AppContext ctx) {
        agendaPanel = new AgendaPanel(store, ctx);
        return agendaPanel;
    }

    @Override
    public void stop() {
        if (reminderTimer != null) reminderTimer.stop();
        if (agendaPanel != null) {
            agendaPanel.closeSyncSession();
            agendaPanel = null;
        }
    }

    private void checkReminders() {
        LocalDateTime now = LocalDateTime.now();
        LocalDate today = now.toLocalDate();
        List<String> notifications = new ArrayList<>();
        boolean changed = false;

        for (AgendaEntry e : store.all()) {
            if (!e.isEvent()) continue;
            LocalDate eventDate = e.localDate();
            LocalDateTime due = e.due();
            if (eventDate == null || due == null) continue;

            // 1) Aviso del día anterior: salta en cuanto llega el día anterior (o después, antes de que pase el evento)
            if (e.remindDayBefore && !e.notifiedDayBefore) {
                LocalDate dayBefore = eventDate.minusDays(1);
                if (!today.isBefore(dayBefore) && due.isAfter(now)) {
                    e.notifiedDayBefore = true;
                    changed = true;
                    String when = today.equals(dayBefore) ? Lang.t("reminder.003") : Lang.t("reminder.004") + e.date;
                    notifications.add("• " + when + Lang.t("reminder.005") + e.time + " — " + e.title + Lang.t("reminder.006"));
                }
            }

            // 2) Aviso personalizado (X minutos/horas/días antes)
            if (e.remindCustom && !e.notifiedCustom) {
                LocalDateTime trigger = e.customTrigger();
                if (trigger != null && !trigger.isAfter(now) && due.isAfter(now)) {
                    e.notifiedCustom = true;
                    changed = true;
                    String dateSuffix = today.equals(eventDate) ? "" : " (" + e.date + ")";
                    notifications.add("• " + e.time + dateSuffix + " — " + e.title
                            + " (" + formatAdvance(e.remindBeforeMinutes) + ")");
                }
            }
        }

        if (!changed || notifications.isEmpty()) return;

        // Se guardan antes de mostrar el diálogo para que no se repita el aviso mientras está abierto.
        try {
            store.save();
        } catch (UncheckedIOException ex) {
            ex.printStackTrace();
        }

        StringBuilder msg = new StringBuilder(Lang.t("reminder.007"));
        for (String line : notifications) {
            msg.append(line).append("\n");
        }
        context.requestAttention();
        JOptionPane.showMessageDialog(context.window(), msg.toString(), Lang.t("reminder.008"),
                JOptionPane.INFORMATION_MESSAGE);
    }

    private static String formatAdvance(int minutes) {
        if (minutes % 1440 == 0) {
            int days = minutes / 1440;
            return days == 1 ? Lang.t("reminder.009") : Lang.t("reminder.010") + days + Lang.t("reminder.011");
        }
        if (minutes % 60 == 0) {
            int hours = minutes / 60;
            return hours == 1 ? Lang.t("reminder.012") : Lang.t("reminder.010") + hours + Lang.t("reminder.013");
        }
        return minutes == 1 ? Lang.t("reminder.014") : Lang.t("reminder.010") + minutes + Lang.t("reminder.015");
    }
}