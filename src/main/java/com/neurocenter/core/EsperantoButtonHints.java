package com.neurocenter.core;

import javax.swing.AbstractButton;
import javax.swing.JToolTip;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.GraphicsConfiguration;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseEvent;

/**
 * When the desktop UI is in Esperanto, hovering over a button for 5 seconds
 * shows its English equivalent just ABOVE the button. Does not intercept clicks,
 * change labels, or add listeners to external application classes.
 */
public final class EsperantoButtonHints implements AWTEventListener {
    static final int HOVER_DELAY_MS = 5_000;

    private static EsperantoButtonHints installed;

    private final Timer timer;
    private AbstractButton hovered;
    private Popup popup;

    private EsperantoButtonHints() {
        timer = new Timer(HOVER_DELAY_MS, event -> showEnglishHint());
        timer.setRepeats(false);
    }

    /** Installs one passive Swing mouse observer for the entire desktop UI. */
    public static synchronized void install() {
        if (installed != null) return;
        EsperantoButtonHints listener = new EsperantoButtonHints();
        try {
            Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.MOUSE_EVENT_MASK);
            installed = listener;
        } catch (SecurityException ex) {
            System.err.println("Could not enable Esperanto translation hints: " + ex.getMessage());
        }
    }

    @Override public void eventDispatched(AWTEvent event) {
        if (!(event instanceof MouseEvent mouse) || !(mouse.getSource() instanceof Component component)) {
            return;
        }
        int id = mouse.getID();
        if (id == MouseEvent.MOUSE_ENTERED && component instanceof AbstractButton button) {
            start(button);
        } else if (id == MouseEvent.MOUSE_EXITED && component == hovered) {
            cancel();
        } else if (id == MouseEvent.MOUSE_PRESSED && component == hovered) {
            cancel();
        } else if (id == MouseEvent.MOUSE_RELEASED && component instanceof AbstractButton button) {
            start(button);
        }
    }

    private void start(AbstractButton button) {
        cancel();
        if (!Lang.isEsperantoActive() || !button.isShowing()) return;
        hovered = button;
        timer.restart();
    }

    private void cancel() {
        timer.stop();
        hovered = null;
        if (popup != null) {
            popup.hide();
            popup = null;
        }
    }

    private void showEnglishHint() {
        AbstractButton button = hovered;
        if (button == null || !button.isShowing() || !Lang.isEsperantoActive()) return;

        String english = Lang.englishForVisible(button.getText());
        if (english == null || english.isBlank()) {
            english = Lang.englishForVisible(button.getToolTipText());
        }
        if ((english == null || english.isBlank())
                && button.getClientProperty("neurocenter.englishHint") instanceof String fallback) {
            english = fallback;
        }
        if (english == null || english.isBlank()) return;

        JToolTip hint = button.createToolTip();
        hint.setTipText(english);
        java.awt.Dimension size = hint.getPreferredSize();
        Point origin;
        try {
            origin = button.getLocationOnScreen();
        } catch (IllegalStateException ex) {
            return; // Window closed while the hover timer was running.
        }

        GraphicsConfiguration gc = button.getGraphicsConfiguration();
        Rectangle screen = gc.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(gc);
        int left = screen.x + insets.left;
        int right = screen.x + screen.width - insets.right;
        int top = screen.y + insets.top;
        int x = Math.max(left, Math.min(origin.x + (button.getWidth() - size.width) / 2,
                right - size.width));
        int y = origin.y - size.height - 6;
        if (y < top) y = origin.y + button.getHeight() + 6;

        popup = PopupFactory.getSharedInstance().getPopup(button, hint, x, y);
        popup.show();
    }
}
