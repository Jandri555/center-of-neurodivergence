package com.neurocenter.apps.agenda;

import com.neurocenter.api.AppContext;
import com.neurocenter.core.Lang;
import com.neurocenter.ui.BadgeIcon;
import com.neurocenter.ui.RoundedPanel;

import javax.swing.AbstractButton;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JProgressBar;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.Scrollable;
import javax.swing.SpinnerDateModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.font.TextAttribute;
import java.io.UncheckedIOException;
import java.text.ParseException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Agenda con dos vistas:
 *  - Calendario: mes a la izquierda y lo que hay en el día seleccionado a la derecha.
 *  - Pendientes: todas las tareas sin hacer, ordenadas por fecha límite.
 * Hay dos tipos de entrada: tareas (con fecha límite) y eventos (con fecha, hora y avisos).
 */
final class AgendaPanel extends JPanel {

    private static final Locale DISPLAY_LOCALE = Lang.displayLocale();
    private static final DateTimeFormatter DAY_TITLE =
            DateTimeFormatter.ofPattern(Lang.t("agenda.date.dayTitle"), DISPLAY_LOCALE);
    private static final DateTimeFormatter DEADLINE =
            DateTimeFormatter.ofPattern(Lang.t("agenda.date.deadline"), DISPLAY_LOCALE);
    private static final DateTimeFormatter DEADLINE_YEAR =
            DateTimeFormatter.ofPattern(Lang.t("agenda.date.deadlineYear"), DISPLAY_LOCALE);
    private static final String[] WEEKDAYS = { Lang.t("agenda.weekday.0"), Lang.t("agenda.weekday.1"), Lang.t("agenda.weekday.2"), Lang.t("agenda.weekday.3"), Lang.t("agenda.weekday.4"), Lang.t("agenda.weekday.5"), Lang.t("agenda.weekday.6") };

    private static final String VIEW_CALENDAR = "calendar";
    private static final String VIEW_PENDING = "pending";
    private static final Color OVERDUE = new Color(0xDB4B4B);

    private final AgendaStore store;
    private final AppContext ctx;
    private JButton bluetoothSyncButton;
    private JButton usbSyncButton;
    private volatile AtomicBoolean activeSession;
    private volatile com.fazecast.jSerialComm.SerialPort activeBluetoothPort;
    private volatile Thread activeSyncWorker;
    private volatile JDialog activeConnectionDialog;
    private javax.swing.Timer reconnectTimer;
    private volatile boolean autoPortScanRunning;
    private boolean autoReconnectPaused;
    private boolean shuttingDown;

    private YearMonth month = YearMonth.now();
    private LocalDate selected = LocalDate.now();
    private boolean pendingView = true; // la agenda se abre en Pendientes

    private final CardLayout viewCards = new CardLayout();
    private final JPanel views = new JPanel(viewCards);
    private final JToggleButton calendarBtn = new JToggleButton(Lang.t("agenda.001"));
    private final JToggleButton pendingBtn = new JToggleButton(Lang.t("agenda.002"));

    private final JLabel monthLabel = new JLabel("", SwingConstants.CENTER);
    private final JPanel daysGrid = new JPanel(new GridLayout(6, 7, 4, 4));
    private final JLabel dayTitle = new JLabel(" ");
    private final JLabel daySummary = new JLabel(" ");
    private final JPanel dayList = new JPanel(new GridBagLayout());

    private final JLabel pendingSummary = new JLabel(" ");
    private final JPanel pendingList = new JPanel(new GridBagLayout());

    AgendaPanel(AgendaStore store, AppContext ctx) {
        super(new BorderLayout(0, 18));
        this.store = store;
        this.ctx = ctx;
        setBorder(new EmptyBorder(24, 28, 24, 28));

        views.add(buildPendingView(), VIEW_PENDING);
        views.add(buildCalendarView(), VIEW_CALENDAR);

        add(buildTopBar(), BorderLayout.NORTH);
        add(views, BorderLayout.CENTER);
        refresh();
        // The panel is instantiated in the background with the always-on Agenda.
        // Try immediately, then retry silently every 20 s when a known port exists.
        reconnectTimer = new javax.swing.Timer(20_000, e -> tryAutoConnectBluetooth());
        reconnectTimer.setInitialDelay(0);
        reconnectTimer.start();
    }

    // ------------------------------------------------------------------ construcción

    private JComponent buildTopBar() {
        ButtonGroup group = new ButtonGroup();
        group.add(pendingBtn);
        group.add(calendarBtn);
        styleAgendaToggle(pendingBtn);
        styleAgendaToggle(calendarBtn);
        pendingBtn.setSelected(true);
        pendingBtn.addActionListener(e -> showView(true));
        calendarBtn.addActionListener(e -> showView(false));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.add(pendingBtn);
        left.add(calendarBtn);

        JButton newTask = new JButton(Lang.t("agenda.003"));
        styleAgendaButton(newTask);
        newTask.addActionListener(e -> addEntry(AgendaEntry.TASK));
        JButton newEvent = new JButton(Lang.t("agenda.004"));
        styleAgendaButton(newEvent);
        newEvent.addActionListener(e -> addEntry(AgendaEntry.EVENT));

        bluetoothSyncButton = new JButton(Lang.t("agenda.009"));
        styleAgendaButton(bluetoothSyncButton);
        bluetoothSyncButton.setEnabled(true);
        bluetoothSyncButton.setToolTipText(Lang.t("agenda.010"));
        bluetoothSyncButton.addActionListener(e -> {
            if (activeBluetoothPort != null) disconnectBluetoothSync();
            else syncBluetooth();
        });

        usbSyncButton = new JButton(Lang.t("agenda.011"));
        styleAgendaButton(usbSyncButton);
        usbSyncButton.setEnabled(true);
        usbSyncButton.setToolTipText(Lang.t("agenda.012"));
        usbSyncButton.addActionListener(e -> syncUsb());

        JButton devicesButton = new JButton(Lang.t("agenda.devices.title"));
        styleAgendaButton(devicesButton);
        devicesButton.addActionListener(e -> showLinkedDevices());

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.add(bluetoothSyncButton);
        right.add(usbSyncButton);
        right.add(devicesButton);
        right.add(newTask);
        right.add(newEvent);

        JPanel bar = new JPanel(new BorderLayout());
        bar.add(left, BorderLayout.WEST);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private void syncBluetooth() {
        com.fazecast.jSerialComm.SerialPort[] ports = BluetoothSerialClient.availablePorts();
        if (ports.length == 0) {
            JOptionPane.showMessageDialog(ctx.window(),
                    Lang.t("agenda.015")
                            + Lang.t("agenda.016"),
                    Lang.t("agenda.017"), JOptionPane.WARNING_MESSAGE);
            return;
        }

        String remembered = BluetoothSerialClient.rememberedPortName();
        if (remembered != null) {
            for (com.fazecast.jSerialComm.SerialPort port : ports) {
                if (remembered.equalsIgnoreCase(port.getSystemPortName())) {
                    performBluetoothSync(port, false);
                    return;
                }
            }
            BluetoothSerialClient.clearRememberedPort();
        }

        String[] labels = java.util.Arrays.stream(ports)
                .map(BluetoothSerialClient::label)
                .toArray(String[]::new);
        String instructions = Lang.t("agenda.018")
                + Lang.t("agenda.019")
                + Lang.t("agenda.020")
                + Lang.t("agenda.021");
        String selected = (String) JOptionPane.showInputDialog(
                ctx.window(), instructions, Lang.t("agenda.022"),
                JOptionPane.QUESTION_MESSAGE, null, labels, labels[0]);
        if (selected == null) return;

        int portIndex = java.util.Arrays.asList(labels).indexOf(selected);
        if (portIndex < 0) return;
        performBluetoothSync(ports[portIndex], false);
    }

    /** Only a previously successful SPP port is trusted for automatic connection. */
    private void tryAutoConnectBluetooth() {
        if (shuttingDown || autoReconnectPaused || autoPortScanRunning
                || activeSession != null) return;
        String remembered = BluetoothSerialClient.rememberedPortName();
        if (remembered == null || remembered.isBlank()) return;

        autoPortScanRunning = true;
        Thread scan = new Thread(() -> {
            com.fazecast.jSerialComm.SerialPort matched = null;
            try {
                for (com.fazecast.jSerialComm.SerialPort candidate
                        : BluetoothSerialClient.availablePorts()) {
                    if (remembered.equalsIgnoreCase(candidate.getSystemPortName())) {
                        matched = candidate;
                        break;
                    }
                }
            } catch (RuntimeException ignored) {
                // Bluetooth can be unavailable at startup: retry quietly later.
            }
            com.fazecast.jSerialComm.SerialPort port = matched;
            SwingUtilities.invokeLater(() -> {
                autoPortScanRunning = false;
                if (port != null && !shuttingDown && !autoReconnectPaused
                        && activeSession == null) {
                    performBluetoothSync(port, true);
                }
            });
        }, "agenda-bluetooth-port-scan");
        scan.setDaemon(true);
        scan.start();
    }

    private void syncUsb() {
        int answer = JOptionPane.showConfirmDialog(
                ctx.window(),
                Lang.t("agenda.024")
                        + Lang.t("agenda.025")
                        + Lang.t("agenda.026")
                        + Lang.t("agenda.027")
                        + Lang.t("agenda.028")
                        + Lang.t("agenda.029"),
                Lang.t("agenda.030"),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.INFORMATION_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) return;
        performUsbSync();
    }

    private void performUsbSync() {
        if (activeSession != null) return;
        AtomicBoolean running = new AtomicBoolean(true);
        JDialog progress = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                Lang.t("agenda.031"),
                Dialog.ModalityType.MODELESS);
        JPanel panel = new JPanel(new BorderLayout(0, 12));
        panel.setBorder(new EmptyBorder(18, 22, 18, 22));
        JLabel status = new JLabel(Lang.t("agenda.032"));
        panel.add(status, BorderLayout.NORTH);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        panel.add(bar, BorderLayout.CENTER);
        JButton disconnect = new JButton(Lang.t("agenda.033"));
        disconnect.addActionListener(e -> {
            running.set(false);
            Thread worker = activeSyncWorker;
            if (worker != null) worker.interrupt();
            progress.dispose();
        });
        panel.add(disconnect, BorderLayout.SOUTH);
        progress.setContentPane(panel);
        progress.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        progress.pack();
        progress.setLocationRelativeTo(ctx.window());

        activeSession = running;
        activeConnectionDialog = progress;
        Thread worker = new Thread(() -> {
            String failure = null;
            try {
                UsbAoaClient.synchronize(
                        store,
                        running::get,
                        () -> SwingUtilities.invokeLater(() ->
                                status.setText(Lang.t("agenda.034"))),
                        this::refresh);
            } catch (Exception ex) {
                if (running.get()) {
                    failure = ex.getMessage() == null ? ex.toString() : Lang.resolveError(ex.getMessage());
                }
            } finally {
                boolean stoppedByUser = !running.get();
                running.set(false);
                final String error = failure;
                SwingUtilities.invokeLater(() -> {
                    if (activeSession == running) {
                        activeSession = null;
                        activeSyncWorker = null;
                    }
                    activeConnectionDialog = null;
                    progress.dispose();
                    refresh();
                    if (error != null && !stoppedByUser) {
                        JOptionPane.showMessageDialog(ctx.window(),
                                Lang.t("agenda.035") + error,
                                Lang.t("agenda.036"), JOptionPane.ERROR_MESSAGE);
                    }
                });
            }
        }, "agenda-usb-session");
        activeSyncWorker = worker;
        worker.setDaemon(true);
        worker.start();
        progress.setVisible(true);
    }

    private void performBluetoothSync(com.fazecast.jSerialComm.SerialPort port,
                                      boolean automatic) {
        if (shuttingDown || activeSession != null) return;
        // A manual connection re-enables automatic recovery after disconnection.
        if (!automatic) autoReconnectPaused = false;

        AtomicBoolean running = new AtomicBoolean(true);
        activeSession = running;
        activeBluetoothPort = port;
        bluetoothSyncButton.setText(Lang.t("agenda.037"));
        bluetoothSyncButton.setEnabled(true);
        bluetoothSyncButton.setToolTipText(Lang.t("agenda.038"));

        Thread worker = new Thread(() -> {
            String failure = null;
            try {
                BluetoothSerialClient.synchronize(
                        port, store, running::get,
                        () -> SwingUtilities.invokeLater(() -> {
                            bluetoothSyncButton.setText(Lang.t("agenda.039"));
                            bluetoothSyncButton.setToolTipText(
                                    Lang.t("agenda.040"));
                        }),
                        () -> SwingUtilities.invokeLater(() -> {
                            bluetoothSyncButton.setText(Lang.t("agenda.039"));
                            bluetoothSyncButton.setToolTipText(
                                    Lang.t("agenda.041"));
                        }),
                        this::refresh);
            } catch (Exception ex) {
                if (running.get()) {
                    failure = ex.getMessage() == null ? ex.toString() : Lang.resolveError(ex.getMessage());
                }
            } finally {
                boolean stoppedByUser = !running.get();
                running.set(false);
                final String error = failure;
                SwingUtilities.invokeLater(() -> {
                    if (activeSession == running) {
                        activeSession = null;
                        activeSyncWorker = null;
                    }
                    if (activeBluetoothPort == port) activeBluetoothPort = null;
                    bluetoothSyncButton.setText(Lang.t("agenda.009"));
                    bluetoothSyncButton.setEnabled(true);
                    bluetoothSyncButton.setToolTipText(
                            Lang.t("agenda.010"));
                    refresh();
                    if (error != null && !stoppedByUser && !automatic) {
                        JOptionPane.showMessageDialog(ctx.window(),
                                Lang.t("agenda.042") + error,
                                Lang.t("agenda.043"), JOptionPane.ERROR_MESSAGE);
                    }
                });
            }
        }, "agenda-bluetooth-session");

        activeSyncWorker = worker;
        worker.setDaemon(true);
        worker.start();
    }

    private void disconnectBluetoothSync() {
        // Respect a manual disconnect; do not reconnect until the user asks
        // again or NeuroCenter is restarted.
        autoReconnectPaused = true;
        AtomicBoolean running = activeSession;
        if (running != null) running.set(false);

        com.fazecast.jSerialComm.SerialPort port = activeBluetoothPort;
        if (port != null) port.closePort();

        bluetoothSyncButton.setText(Lang.t("agenda.044"));
        bluetoothSyncButton.setEnabled(false);
        bluetoothSyncButton.setToolTipText(Lang.t("agenda.045"));
    }

    void closeSyncSession() {
        shuttingDown = true;
        if (reconnectTimer != null) reconnectTimer.stop();
        AtomicBoolean running = activeSession;
        if (running != null) running.set(false);
        com.fazecast.jSerialComm.SerialPort port = activeBluetoothPort;
        if (port != null) port.closePort();
        Thread worker = activeSyncWorker;
        if (worker != null) worker.interrupt();
        JDialog dialog = activeConnectionDialog;
        if (dialog != null) dialog.dispose();
    }

    // Hiding the Swing panel or minimising NeuroCenter does not stop the
    // Bluetooth connection. Only the full application shutdown calls stop().

    /** Mantiene los controles de Agenda planos y coherentes con la barra de Bionic PDF. */
    private static void styleAgendaButton(AbstractButton button) {
        // Botón normal: conserva el borde sutil y recupera los estados hover/pressed de FlatLaf.
        button.putClientProperty("JButton.buttonType", "roundRect");
        button.setFocusable(false);
    }

    private static void styleAgendaToggle(JToggleButton button) {
        // Las vistas son pestañas: subrayado al seleccionar y fondo al pasar el ratón.
        button.putClientProperty("JButton.buttonType", "tab");
        button.setFocusable(false);
    }

    /**
     * Device management belongs to Agenda, not to the app launcher. Removing a
     * peer only forgets its acknowledgement, never any local task or event.
     */
    private void showLinkedDevices() {
        List<AgendaSyncJournal.PeerInfo> peers = store.linkedPeers();
        if (peers.isEmpty()) {
            JOptionPane.showMessageDialog(ctx.window(),
                    Lang.t("agenda.devices.empty"),
                    Lang.t("agenda.devices.title"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        String[] options = new String[peers.size()];
        for (int i = 0; i < peers.size(); i++) {
            AgendaSyncJournal.PeerInfo peer = peers.get(i);
            String name = peer.deviceName == null || peer.deviceName.isBlank()
                    ? peer.deviceId : peer.deviceName;
            String pending = peer.pendingOperations == 0
                    ? Lang.t("agenda.devices.upToDate")
                    : Lang.format("agenda.devices.pending", peer.pendingOperations);
            options[i] = name + " (" + peer.deviceId.substring(0,
                    Math.min(8, peer.deviceId.length())) + ") — " + pending;
        }
        String choice = (String) JOptionPane.showInputDialog(
                ctx.window(), Lang.t("agenda.devices.choose"),
                Lang.t("agenda.devices.title"), JOptionPane.QUESTION_MESSAGE,
                null, options, options[0]);
        if (choice == null) return;

        int index = java.util.Arrays.asList(options).indexOf(choice);
        if (index < 0) return;
        if (activeSession != null) {
            JOptionPane.showMessageDialog(ctx.window(),
                    Lang.t("agenda.devices.disconnect"),
                    Lang.t("agenda.devices.title"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        AgendaSyncJournal.PeerInfo peer = peers.get(index);
        String name = peer.deviceName == null || peer.deviceName.isBlank()
                ? peer.deviceId : peer.deviceName;
        int confirm = JOptionPane.showConfirmDialog(ctx.window(),
                Lang.format("agenda.devices.confirm", name),
                Lang.t("agenda.devices.title"),
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (confirm != JOptionPane.YES_OPTION) return;
        try {
            if (store.unlinkPeer(peer.deviceId)) {
                JOptionPane.showMessageDialog(ctx.window(),
                        Lang.format("agenda.devices.unlinked", name),
                        Lang.t("agenda.devices.title"), JOptionPane.INFORMATION_MESSAGE);
            }
        } catch (RuntimeException error) {
            JOptionPane.showMessageDialog(ctx.window(),
                    Lang.format("agenda.devices.error", Lang.resolveError(error.getMessage())),
                    Lang.t("agenda.devices.title"), JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showView(boolean pending) {
        pendingView = pending;
        viewCards.show(views, pending ? VIEW_PENDING : VIEW_CALENDAR);
    }

    private JComponent buildCalendarView() {
        JPanel view = new JPanel(new BorderLayout(28, 0));
        view.add(buildCalendarSide(), BorderLayout.WEST);
        view.add(buildDaySide(), BorderLayout.CENTER);
        return view;
    }

    private JComponent buildCalendarSide() {
        JButton prev = new JButton("◀");
        JButton next = new JButton("▶");
        styleAgendaButton(prev);
        styleAgendaButton(next);
        prev.addActionListener(e -> { month = month.minusMonths(1); refresh(); });
        next.addActionListener(e -> { month = month.plusMonths(1); refresh(); });
        monthLabel.setFont(monthLabel.getFont().deriveFont(Font.BOLD, 17f));

        JPanel nav = new JPanel(new BorderLayout(8, 0));
        nav.add(prev, BorderLayout.WEST);
        nav.add(monthLabel, BorderLayout.CENTER);
        nav.add(next, BorderLayout.EAST);

        JPanel weekdays = new JPanel(new GridLayout(1, 7, 4, 4));
        for (String d : WEEKDAYS) {
            JLabel l = new JLabel(d, SwingConstants.CENTER);
            l.setForeground(muted());
            weekdays.add(l);
        }

        daysGrid.setPreferredSize(new Dimension(340, 6 * 46 + 5 * 4));

        JPanel grid = new JPanel(new BorderLayout(0, 6));
        grid.add(weekdays, BorderLayout.NORTH);
        grid.add(daysGrid, BorderLayout.CENTER);

        JButton today = new JButton(Lang.t("agenda.056"));
        styleAgendaButton(today);
        today.addActionListener(e -> {
            selected = LocalDate.now();
            month = YearMonth.from(selected);
            refresh();
        });

        JPanel side = new JPanel(new BorderLayout(0, 12));
        side.add(nav, BorderLayout.NORTH);
        side.add(grid, BorderLayout.CENTER);
        side.add(today, BorderLayout.SOUTH);

        JPanel outer = new JPanel(new BorderLayout());
        outer.add(side, BorderLayout.NORTH);
        return outer;
    }

    private JComponent buildDaySide() {
        dayTitle.setFont(dayTitle.getFont().deriveFont(Font.BOLD, 20f));
        JPanel titles = new JPanel(new GridLayout(2, 1, 0, 2));
        titles.add(dayTitle);
        titles.add(daySummary);
        return scrollingSide(titles, dayList);
    }

    private JComponent buildPendingView() {
        JLabel title = new JLabel(Lang.t("agenda.057"));
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        JPanel titles = new JPanel(new GridLayout(2, 1, 0, 2));
        titles.add(title);
        titles.add(pendingSummary);
        return scrollingSide(titles, pendingList);
    }

    /** Cabecera fija arriba y, debajo, una lista con scroll vertical que se adapta al ancho. */
    private static JComponent scrollingSide(JComponent head, JPanel list) {
        JPanel holder = new WidthTrackingPanel();
        holder.setOpaque(false);
        list.setOpaque(false);
        holder.add(list, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);

        JPanel side = new JPanel(new BorderLayout(0, 16));
        side.setOpaque(false);
        side.add(head, BorderLayout.NORTH);
        side.add(scroll, BorderLayout.CENTER);
        return side;
    }

    // ------------------------------------------------------------------ refresco

    private void refresh() {
        rebuildCalendar();
        rebuildDay();
        rebuildPending();
    }

    private void rebuildCalendar() {
        monthLabel.setText(capitalize(month.getMonth().getDisplayName(TextStyle.FULL, DISPLAY_LOCALE)) + " " + month.getYear());
        daysGrid.removeAll();

        Set<LocalDate> busy = store.all().stream()
                .map(AgendaEntry::localDate)
                .filter(Objects::nonNull)
                .filter(d -> YearMonth.from(d).equals(month))
                .collect(Collectors.toSet());

        int offset = month.atDay(1).getDayOfWeek().getValue() - 1; // la semana empieza en lunes
        for (int i = 0; i < offset; i++) daysGrid.add(new JLabel());

        LocalDate today = LocalDate.now();
        for (int d = 1; d <= month.lengthOfMonth(); d++) {
            LocalDate date = month.atDay(d);
            daysGrid.add(dayButton(date, date.equals(selected), date.equals(today), busy.contains(date)));
        }
        while (daysGrid.getComponentCount() < 42) daysGrid.add(new JLabel());

        daysGrid.revalidate();
        daysGrid.repaint();
    }

    private JButton dayButton(LocalDate date, boolean isSelected, boolean isToday, boolean hasEntries) {
        String number = isToday ? "<b>" + date.getDayOfMonth() + "</b>" : String.valueOf(date.getDayOfMonth());
        String dot = hasEntries ? "&#8226;" : "&nbsp;";
        JButton b = new JButton("<html><center>" + number + "<br>" + dot + "</center></html>");
        b.setMargin(new Insets(2, 2, 2, 2));
        b.setFocusable(false);
        if (isSelected) {
            b.putClientProperty("FlatLaf.style", "background: " + hex(RoundedPanel.accent()) + "; foreground: #FFFFFF");
        } else if (isToday) {
            b.setForeground(RoundedPanel.accent());
        }
        b.addActionListener(e -> {
            selected = date;
            rebuildCalendar();
            rebuildDay();
        });
        return b;
    }

    private void rebuildDay() {
        dayTitle.setText(capitalize(DAY_TITLE.format(selected)));
        List<AgendaEntry> list = store.on(selected);
        long pending = list.stream().filter(e -> !e.isEvent() && !e.done).count();
        long done = list.stream().filter(e -> !e.isEvent() && e.done).count();
        long events = list.stream().filter(AgendaEntry::isEvent).count();

        List<String> parts = new ArrayList<>();
        if (pending > 0) parts.add(plural(pending, Lang.t("agenda.058"), Lang.t("agenda.059")));
        if (done > 0) parts.add(plural(done, Lang.t("agenda.060"), Lang.t("agenda.061")));
        if (events > 0) parts.add(plural(events, Lang.t("agenda.062"), Lang.t("agenda.063")));
        daySummary.setText(parts.isEmpty() ? Lang.t("agenda.064") : String.join(", ", parts));
        daySummary.setForeground(muted());

        fillList(dayList, list, false, Lang.t("agenda.065"));
    }

    private void rebuildPending() {
        List<AgendaEntry> pending = store.pendingTasks();
        LocalDateTime now = LocalDateTime.now();
        long overdue = pending.stream().filter(e -> e.isOverdue(now)).count();

        pendingBtn.setText(pending.isEmpty() ? Lang.t("agenda.002") : Lang.t("agenda.066") + pending.size() + ")");
        if (pending.isEmpty()) {
            pendingSummary.setText(Lang.t("agenda.067"));
        } else {
            pendingSummary.setText(plural(pending.size(), Lang.t("agenda.068"), Lang.t("agenda.069"))
                    + (overdue > 0 ? ", " + plural(overdue, Lang.t("agenda.070"), Lang.t("agenda.071")) : ""));
        }
        pendingSummary.setForeground(overdue > 0 ? OVERDUE : muted());

        fillList(pendingList, pending, true, Lang.t("agenda.072"));
    }

    private void fillList(JPanel panel, List<AgendaEntry> entries, boolean withDeadline, String emptyText) {
        panel.removeAll();
        if (entries.isEmpty()) {
            JLabel empty = new JLabel(emptyText, SwingConstants.CENTER);
            empty.setForeground(muted());
            empty.setBorder(new EmptyBorder(48, 0, 0, 0));
            panel.add(empty, rowConstraints(0));
        }
        int y = 0;
        for (AgendaEntry e : entries) panel.add(buildRow(e, withDeadline), rowConstraints(y++));
        panel.revalidate();
        panel.repaint();
    }

    /**
     * Una fila de la lista. En la vista de pendientes ({@code withDeadline}) se muestra la fecha límite
     * a la derecha; en la vista del día, la hora va delante del título.
     */
    private JComponent buildRow(AgendaEntry e, boolean withDeadline) {
        RoundedPanel row = new RoundedPanel(new BorderLayout(10, 0));
        row.setBorder(new EmptyBorder(10, 12, 10, 12));

        // Las tareas se marcan como hechas; los eventos no tienen casilla.
        JComponent lead;
        if (e.isEvent()) {
            JLabel tag = new JLabel(new BadgeIcon("E", Lang.t("agenda.062"), 20));
            tag.setToolTipText(Lang.t("agenda.073"));
            lead = tag;
        } else {
            JCheckBox done = new JCheckBox();
            done.setOpaque(false);
            done.setSelected(e.done);
            done.setToolTipText(Lang.t("agenda.074"));
            done.addActionListener(ev -> {
                e.done = done.isSelected();
                persist();
                refresh();
            });
            lead = done;
        }

        String time = !withDeadline && e.localTime() != null ? e.time + "   " : "";
        JLabel title = new JLabel(time + e.title);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        title.setMinimumSize(new Dimension(0, title.getPreferredSize().height));
        if (e.done) {
            Map<TextAttribute, Object> attrs = new HashMap<>(title.getFont().getAttributes());
            attrs.put(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON);
            title.setFont(title.getFont().deriveFont(attrs));
            title.setForeground(muted());
        }

        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(title);

        String sub = subtitle(e, withDeadline);
        if (!sub.isEmpty()) {
            JLabel subLabel = new JLabel(sub);
            subLabel.setForeground(muted());
            subLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            subLabel.setMinimumSize(new Dimension(0, subLabel.getPreferredSize().height));
            text.add(subLabel);
        }
        if (e.notes != null && !e.notes.isBlank()) {
            row.setToolTipText("<html>" + esc(e.notes).replace("\n", "<br>") + "</html>");
        }

        JButton edit = new JButton(Lang.t("agenda.075"));
        styleAgendaButton(edit);
        edit.addActionListener(ev -> editEntry(e));
        JButton delete = new JButton(Lang.t("agenda.076"));
        styleAgendaButton(delete);
        delete.addActionListener(ev -> deleteEntry(e));

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        if (withDeadline) actions.add(deadlineBox(e));
        actions.add(edit);
        actions.add(delete);

        row.add(lead, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        row.add(actions, BorderLayout.EAST);
        row.setMinimumSize(new Dimension(0, row.getPreferredSize().height));
        return row;
    }

    private static String subtitle(AgendaEntry e, boolean withDeadline) {
        if (e.isEvent()) {
            List<String> reminders = new ArrayList<>();
            if (e.remindDayBefore) reminders.add(Lang.t("agenda.077"));
            if (e.remindCustom && e.remindBeforeMinutes > 0) {
                reminders.add(formatAdvance(e.remindBeforeMinutes));
            }
            if (reminders.isEmpty()) return Lang.t("agenda.073");
            return Lang.t("agenda.078") + String.join(", ", reminders);
        }
        List<String> parts = new ArrayList<>();
        if (!withDeadline) parts.add(Lang.t("agenda.079"));
        String firstLine = e.notes == null ? "" : e.notes.strip().lines().findFirst().orElse("");
        if (!firstLine.isEmpty()) parts.add(firstLine);
        return String.join(". ", parts);
    }

    private static String formatAdvance(int minutes) {
        if (minutes % 1440 == 0) {
            long days = minutes / 1440;
            return plural(days, Lang.t("agenda.080"), Lang.t("agenda.081"));
        }
        if (minutes % 60 == 0) {
            long hours = minutes / 60;
            return plural(hours, Lang.t("agenda.082"), Lang.t("agenda.083"));
        }
        return minutes + Lang.t("agenda.084");
    }

    /** Fecha límite y cuánto falta, a la derecha de cada tarea pendiente. Las vencidas van en rojo. */
    private JComponent deadlineBox(AgendaEntry e) {
        LocalDateTime now = LocalDateTime.now();
        boolean overdue = e.isOverdue(now);

        JLabel date = new JLabel(deadlineText(e, now.toLocalDate()), SwingConstants.RIGHT);
        date.setFont(date.getFont().deriveFont(Font.BOLD));

        JLabel relative = new JLabel(relativeText(e, now), SwingConstants.RIGHT);
        relative.setForeground(overdue ? OVERDUE : muted());
        if (overdue) date.setForeground(OVERDUE);

        JPanel box = new JPanel(new GridLayout(2, 1, 0, 2));
        box.setOpaque(false);
        box.add(date);
        box.add(relative);
        return box;
    }

    private static String deadlineText(AgendaEntry e, LocalDate today) {
        LocalDate d = e.localDate();
        if (d == null) return Lang.t("agenda.085");
        String text = capitalize((d.getYear() == today.getYear() ? DEADLINE : DEADLINE_YEAR).format(d));
        return e.localTime() != null ? text + ", " + e.time : text;
    }

    private static String relativeText(AgendaEntry e, LocalDateTime now) {
        LocalDate d = e.localDate();
        if (d == null) return " ";
        long days = ChronoUnit.DAYS.between(now.toLocalDate(), d);
        if (days < 0) return Lang.t("agenda.086") + plural(-days, Lang.t("agenda.087"), Lang.t("agenda.088"));
        if (days == 0) return e.isOverdue(now) ? Lang.t("agenda.089") : Lang.t("agenda.090");
        if (days == 1) return Lang.t("agenda.091");
        if (days <= 30) return Lang.t("agenda.092") + days + Lang.t("agenda.093");
        return " ";
    }

    // ------------------------------------------------------------------ acciones

    private void addEntry(String type) {
        AgendaEntry e = askEntry(null, type);
        if (e == null) return;
        store.add(e);
        persist();
        jumpTo(e);
        refresh();
    }

    private void editEntry(AgendaEntry e) {
        AgendaEntry updated = askEntry(e, e.type);
        if (updated == null) return;
        store.replace(e, updated);
        persist();
        jumpTo(updated);
        refresh();
    }

    private void deleteEntry(AgendaEntry e) {
        int r = JOptionPane.showConfirmDialog(ctx.window(), Lang.t("agenda.094") + e.title + "»?",
                e.isEvent() ? Lang.t("agenda.095") : Lang.t("agenda.096"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return;
        store.remove(e);
        persist();
        refresh();
    }

    private void jumpTo(AgendaEntry e) {
        LocalDate d = e.localDate();
        if (d != null) {
            selected = d;
            month = YearMonth.from(d);
        }
    }

    private void persist() {
        try {
            store.save();
        } catch (UncheckedIOException ex) {
            JOptionPane.showMessageDialog(ctx.window(),
                    Lang.t("agenda.097") + Lang.resolveError(ex.getCause().getMessage()),
                    Lang.t("agenda.098"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Muestra el diálogo de tarea o de evento. Si {@code existing} no es null se modifica esa misma entrada.
     * Devuelve la entrada, o null si el usuario cancela.
     */
    private AgendaEntry askEntry(AgendaEntry existing, String type) {
        boolean event = AgendaEntry.EVENT.equals(type);
        LocalDate date0 = existing != null && existing.localDate() != null
                ? existing.localDate()
                : (pendingView ? LocalDate.now() : selected);
        LocalTime time0 = existing != null && existing.localTime() != null
                ? existing.localTime()
                : LocalTime.now().plusHours(1).truncatedTo(ChronoUnit.HOURS);

        JTextField title = new JTextField(existing == null ? "" : existing.title, 26);

        JSpinner dateSpinner = new JSpinner(new SpinnerDateModel(toDate(date0), null, null, Calendar.DAY_OF_MONTH));
        dateSpinner.setEditor(new JSpinner.DateEditor(dateSpinner, "dd/MM/yyyy"));

        // Hora: obligatoria en un evento, opcional en una tarea
        JCheckBox withTime = new JCheckBox(Lang.t("agenda.099"), existing != null && existing.localTime() != null);
        JSpinner hour = new JSpinner(new SpinnerNumberModel(time0.getHour(), 0, 23, 1));
        JSpinner minute = new JSpinner(new SpinnerNumberModel(time0.getMinute(), 0, 59, 5));
        hour.setEditor(new JSpinner.NumberEditor(hour, "00"));
        minute.setEditor(new JSpinner.NumberEditor(minute, "00"));

        // Avisos (solo para eventos):
        // Por defecto, al crear un evento nuevo viene marcada la opción de avisar el día anterior
        boolean defaultDayBefore = existing == null ? true : existing.remindDayBefore;
        JCheckBox remindDayBefore = new JCheckBox(Lang.t("agenda.100"), defaultDayBefore);

        boolean defaultCustom = existing != null && existing.remindCustom;
        int initMins = (existing != null && existing.remindBeforeMinutes > 0) ? existing.remindBeforeMinutes : 30;
        int initVal;
        int initUnitIdx; // 0 = minutos, 1 = horas, 2 = días
        if (initMins % 1440 == 0) {
            initVal = initMins / 1440;
            initUnitIdx = 2;
        } else if (initMins % 60 == 0) {
            initVal = initMins / 60;
            initUnitIdx = 1;
        } else {
            initVal = initMins;
            initUnitIdx = 0;
        }

        JCheckBox remindCustom = new JCheckBox(Lang.t("agenda.101"), defaultCustom);
        JSpinner customAmount = new JSpinner(new SpinnerNumberModel(Math.max(1, initVal), 1, 999, 1));
        JComboBox<String> customUnit = new JComboBox<>(new String[] { Lang.t("agenda.102"), Lang.t("agenda.103"), Lang.t("agenda.088") });
        customUnit.setSelectedIndex(initUnitIdx);

        JTextArea notes = new JTextArea(existing == null || existing.notes == null ? "" : existing.notes, 4, 26);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);

        Runnable syncTime = () -> {
            boolean t = event || withTime.isSelected();
            hour.setEnabled(t);
            minute.setEnabled(t);
        };
        withTime.addActionListener(ev -> syncTime.run());
        syncTime.run();

        Runnable syncCustomRemind = () -> {
            boolean c = remindCustom.isSelected();
            customAmount.setEnabled(c);
            customUnit.setEnabled(c);
        };
        remindCustom.addActionListener(ev -> syncCustomRemind.run());
        syncCustomRemind.run();

        JPanel timeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        if (!event) timeRow.add(withTime);
        timeRow.add(hour);
        timeRow.add(new JLabel(":"));
        timeRow.add(minute);

        JPanel customRemindRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        customRemindRow.add(remindCustom);
        customRemindRow.add(customAmount);
        customRemindRow.add(customUnit);

        JPanel form = new JPanel(new GridBagLayout());
        int row = 0;
        addFormRow(form, row++, Lang.t("agenda.104"), title);
        addFormRow(form, row++, event ? Lang.t("agenda.105") : Lang.t("agenda.079"), dateSpinner);
        addFormRow(form, row++, event ? Lang.t("agenda.106") : Lang.t("agenda.107"), timeRow);
        if (event) {
            addFormRow(form, row++, Lang.t("agenda.108"), remindDayBefore);
            addFormRow(form, row++, "", customRemindRow);
        } else {
            addFormRow(form, row++, Lang.t("agenda.109"), new JScrollPane(notes));
        }
        focusOnShow(title);

        String dialogTitle = existing != null
                ? (event ? Lang.t("agenda.110") : Lang.t("agenda.111"))
                : (event ? Lang.t("agenda.004") : Lang.t("agenda.003"));

        while (true) {
            int r = JOptionPane.showConfirmDialog(ctx.window(), form, dialogTitle,
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (r != JOptionPane.OK_OPTION) return null;

            String ttl = title.getText().strip();
            if (ttl.isEmpty()) {
                JOptionPane.showMessageDialog(ctx.window(),
                        event ? Lang.t("agenda.113") : Lang.t("agenda.114"),
                        Lang.t("agenda.115"), JOptionPane.WARNING_MESSAGE);
                continue;
            }

            for (JSpinner s : new JSpinner[] { dateSpinner, hour, minute, customAmount }) {
                try {
                    s.commitEdit();
                } catch (ParseException ignored) {
                    // se queda con el último valor válido
                }
            }

            AgendaEntry e = existing != null ? existing.copy() : new AgendaEntry();
            boolean hasTime = event || withTime.isSelected();
            e.type = type;
            e.title = ttl;
            e.date = AgendaDateFormat.store(fromDate((Date) dateSpinner.getValue()));
            e.time = hasTime
                    ? LocalTime.of(((Number) hour.getValue()).intValue(), ((Number) minute.getValue()).intValue()).toString()
                    : null;

            if (event) {
                e.notes = "";
                e.done = false;
                e.remind = false;
                e.notified = false;

                e.remindDayBefore = remindDayBefore.isSelected();
                e.remindCustom = remindCustom.isSelected();

                int amount = ((Number) customAmount.getValue()).intValue();
                int unitIdx = customUnit.getSelectedIndex();
                int multiplier = (unitIdx == 2) ? 1440 : (unitIdx == 1 ? 60 : 1);
                e.remindBeforeMinutes = amount * multiplier;

                LocalDateTime now = LocalDateTime.now();
                LocalDateTime due = e.due();

                // Si el evento aún está en el futuro, dejamos activos los avisos configurados;
                // si el evento ya pasó, los marcamos como notificados para no dispararlos retroactivamente.
                boolean eventInFuture = due != null && due.isAfter(now);
                e.notifiedDayBefore = !e.remindDayBefore || !eventInFuture;
                e.notifiedCustom = !e.remindCustom || !eventInFuture;
            } else {
                e.notes = notes.getText().strip();
                e.remind = false;
                e.notified = false;
                e.remindDayBefore = false;
                e.notifiedDayBefore = false;
                e.remindCustom = false;
                e.notifiedCustom = false;
            }
            return e;
        }
    }

    // ------------------------------------------------------------------ utilidades

    private static void addFormRow(JPanel form, int row, String label, JComponent field) {
        GridBagConstraints l = new GridBagConstraints();
        l.gridx = 0;
        l.gridy = row;
        l.anchor = GridBagConstraints.NORTHWEST;
        l.insets = new Insets(6, 0, 6, 12);
        form.add(new JLabel(label), l);

        GridBagConstraints f = new GridBagConstraints();
        f.gridx = 1;
        f.gridy = row;
        f.weightx = 1;
        f.fill = GridBagConstraints.HORIZONTAL;
        f.anchor = GridBagConstraints.NORTHWEST;
        f.insets = new Insets(4, 0, 4, 0);
        form.add(field, f);
    }

    private static GridBagConstraints rowConstraints(int y) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = y;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 8, 0);
        return c;
    }

    private static void focusOnShow(JComponent c) {
        c.addAncestorListener(new AncestorListener() {
            @Override public void ancestorAdded(AncestorEvent e) {
                SwingUtilities.invokeLater(c::requestFocusInWindow);
                c.removeAncestorListener(this);
            }
            @Override public void ancestorRemoved(AncestorEvent e) {}
            @Override public void ancestorMoved(AncestorEvent e) {}
        });
    }

    private static Date toDate(LocalDate d) {
        return Date.from(d.atStartOfDay(ZoneId.systemDefault()).toInstant());
    }

    private static LocalDate fromDate(Date d) {
        return d.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
    }

    private static Color muted() {
        Color c = UIManager.getColor("Label.disabledForeground");
        return c != null ? c : Color.GRAY;
    }

    private static String hex(Color c) {
        return String.format("#%06X", c.getRGB() & 0xFFFFFF);
    }

    private static String plural(long n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(DISPLAY_LOCALE) + s.substring(1);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Panel que se adapta al ancho visible del JScrollPane (así los textos largos se recortan en lugar de desbordar). */
    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        WidthTrackingPanel() { super(new BorderLayout()); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(16, visible.height - 32);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}