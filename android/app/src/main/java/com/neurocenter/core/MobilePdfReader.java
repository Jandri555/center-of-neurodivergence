package com.neurocenter.core;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android Bionic PDF reader: native high-resolution PdfRenderer plus
 * PdfBox-Android text extraction (works from Android 10).
 *
 * No document is automatically reopened. Pages/settings are remembered, while
 * imported documents are stored ONLY as temporary, private cache files.
 */
public final class MobilePdfReader {
    private static final long MAX_DOCUMENT_BYTES = 150L * 1024 * 1024;
    private static final String SETTINGS = "neurocenter_bionic_pdf";
    private static final String BIONIC = "bionic";
    private static final String ORIGINAL = "original";
    private static final String HYBRID = "hybrid";
    private static final int[] READING_BACK = {0xFFFFFFFF, 0xFFFBF3DF, 0xFFF1E4C8, 0xFF1E1E1E, 0xFF14202E};
    private static final int[] READING_FORE = {0xFF1F1F1F, 0xFF2E2A22, 0xFF3B2F1E, 0xFFE0E0E0, 0xFFD8E2EE};
    private static final String[] READING_KEYS = {"pdf.001", "pdf.002", "pdf.003", "pdf.004", "pdf.005"};

    private final Activity activity;
    private final Runnable pickerAction;
    private final Runnable homeAction;
    private final SharedPreferences preferences;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "neurocenter-mobile-pdf");
        thread.setDaemon(true);
        return thread;
    });

    private volatile int generation;
    private volatile int renderTicket;
    private volatile boolean disposed;
    // These three resources belong exclusively to the serial worker thread.
    private PdfRenderer renderer;
    private ParcelFileDescriptor descriptor;
    private PDDocument textDocument;
    private Path cachedDocument;

    // UI state belongs to the Android main thread.
    private int pageCount;
    private int pageIndex;
    private String documentName;
    private String documentKey;
    private String mode;
    private double zoom;
    private int strength;
    private int fontSize;
    private int widthDp;
    private float lineSpacing;
    private String fontFamily;
    private int readingTheme;
    private List<String> paragraphs = List.of();
    private LinearLayout root;
    private FrameLayout documentFrame;
    private TextView status;
    private TextView pageLabel;
    private TextView zoomLabel;
    private Button zoomMinus;
    private Button zoomPlus;
    private TextView documentTitle;
    private Button previous;
    private Button next;
    private Button bionic;
    private Button original;
    private Button hybrid;
    private ScrollView imageScroll;
    private HorizontalScrollView imageHorizontal;
    private ImageView imageView;
    private ScrollView textScroll;
    private TextView textView;
    private View placeholder;

    public MobilePdfReader(Activity activity, Runnable pickerAction, Runnable homeAction) {
        this.activity = activity;
        this.pickerAction = pickerAction;
        this.homeAction = homeAction;
        this.preferences = activity.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE);
        mode = preferences.getString("mode", BIONIC);
        if (!List.of(BIONIC, ORIGINAL, HYBRID).contains(mode)) mode = BIONIC;
        zoom = Math.max(.4, Math.min(3, readDouble("zoom", 1)));
        strength = clamp(preferences.getInt("strength", 3), 1, 5);
        fontSize = clamp(preferences.getInt("fontSize", 18), 12, 42);
        widthDp = clamp(preferences.getInt("width", 760), 260, 1200);
        lineSpacing = (float) Math.max(1, Math.min(3, readDouble("spacing", 1.6)));
        fontFamily = preferences.getString("font", "sans");
        readingTheme = clamp(preferences.getInt("readingTheme", 1), 0, 4);
        buildView();
    }

    private double readDouble(String name, double fallback) {
        try { return Double.parseDouble(preferences.getString(name, String.valueOf(fallback))); }
        catch (RuntimeException error) { return fallback; }
    }

    public View view() {
        if (root == null) buildView();
        if (root.getParent() instanceof ViewGroup parent) parent.removeView(root);
        return root;
    }

    /** Rebuilds the themed controls without closing the PDF or reopening the file. */
    public void refreshTheme() {
        if (disposed) return;
        buildView();
        if (pageCount > 0) drawPage();
    }

    public boolean hasDocument() { return pageCount > 0; }

    private void buildView() {
        AndroidThemeManager.Palette colors = AndroidThemeManager.palette(activity);
        LinearLayout layout = vertical();
        layout.setBackgroundColor(colors.background());
        layout.setPadding(dp(10), dp(10), dp(10), dp(10));
        root = layout;

        LinearLayout header = horizontal();
        Button back = button("‹", false);
        back.setContentDescription(t("android.pdf.home"));
        back.setOnClickListener(v -> homeAction.run());
        header.addView(back, new LinearLayout.LayoutParams(dp(42), dp(43)));
        documentTitle = label(t("android.pdf.title"), 18, true, colors.foreground());
        documentTitle.setSingleLine(true);
        documentTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(documentTitle, new LinearLayout.LayoutParams(0, dp(43), 1));
        Button open = button(t("android.pdf.open"), true);
        open.setOnClickListener(v -> pickerAction.run());
        header.addView(open, new LinearLayout.LayoutParams(dp(112), dp(43)));
        layout.addView(header);

        LinearLayout modes = horizontal();
        bionic = button(t("android.pdf.mode.bionic"), BIONIC.equals(mode));
        original = button(t("android.pdf.mode.original"), ORIGINAL.equals(mode));
        hybrid = button(t("android.pdf.mode.hybrid"), HYBRID.equals(mode));
        for (Button button : new Button[]{bionic, original, hybrid})
            modes.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        bionic.setOnClickListener(v -> switchMode(BIONIC));
        original.setOnClickListener(v -> switchMode(ORIGINAL));
        hybrid.setOnClickListener(v -> switchMode(HYBRID));
        layout.addView(modes);

        LinearLayout navigation = horizontal();
        previous = button("‹", false);
        previous.setContentDescription(t("android.pdf.previous"));
        previous.setOnClickListener(v -> setPage(pageIndex - 1));
        navigation.addView(previous, new LinearLayout.LayoutParams(dp(45), dp(46)));
        pageLabel = label(t("android.pdf.noPages"), 14, true, colors.foreground());
        pageLabel.setGravity(Gravity.CENTER);
        pageLabel.setOnClickListener(v -> askPage());
        navigation.addView(pageLabel, new LinearLayout.LayoutParams(0, dp(46), 1));
        next = button("›", false);
        next.setContentDescription(t("android.pdf.next"));
        next.setOnClickListener(v -> setPage(pageIndex + 1));
        navigation.addView(next, new LinearLayout.LayoutParams(dp(45), dp(46)));
        zoomMinus = button("−", false);
        zoomMinus.setContentDescription(t("android.pdf.zoomOut"));
        zoomMinus.setOnClickListener(v -> changeZoom(-.25));
        navigation.addView(zoomMinus, new LinearLayout.LayoutParams(dp(42), dp(46)));
        zoomLabel = label("", 12, true, colors.secondaryText());
        zoomLabel.setGravity(Gravity.CENTER);
        navigation.addView(zoomLabel, new LinearLayout.LayoutParams(dp(54), dp(46)));
        zoomPlus = button("+", false);
        zoomPlus.setContentDescription(t("android.pdf.zoomIn"));
        zoomPlus.setOnClickListener(v -> changeZoom(.25));
        navigation.addView(zoomPlus, new LinearLayout.LayoutParams(dp(42), dp(46)));
        layout.addView(navigation);

        LinearLayout settings = horizontal();
        status = label(t("android.pdf.empty"), 12, false, colors.secondaryText());
        settings.addView(status, new LinearLayout.LayoutParams(0, dp(36), 1));
        Button readingSettings = button("⚙", false);
        readingSettings.setContentDescription(t("android.pdf.settings"));
        readingSettings.setOnClickListener(v -> showSettings());
        settings.addView(readingSettings, new LinearLayout.LayoutParams(dp(54), dp(40)));
        layout.addView(settings);

        documentFrame = new FrameLayout(activity);
        layout.addView(documentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        imageScroll = new ScrollView(activity);
        imageScroll.setFillViewport(true);
        imageHorizontal = new HorizontalScrollView(activity);
        imageHorizontal.setFillViewport(true);
        imageView = new ImageView(activity);
        imageView.setAdjustViewBounds(true);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageHorizontal.addView(imageView);
        imageScroll.addView(imageHorizontal);
        documentFrame.addView(imageScroll, new FrameLayout.LayoutParams(-1, -1));

        textScroll = new ScrollView(activity);
        textScroll.setFillViewport(true);
        textView = label("", fontSize, false, READING_FORE[readingTheme]);
        textView.setTextIsSelectable(true);
        textScroll.addView(textView);
        documentFrame.addView(textScroll, new FrameLayout.LayoutParams(-1, -1));

        TextView empty = label(t("android.pdf.empty"), 16, false, colors.secondaryText());
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(16), dp(32), dp(16), dp(32));
        placeholder = empty;
        documentFrame.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

        updateControls();
        if (pageCount > 0) {
            documentTitle.setText(documentName);
            if (BIONIC.equals(mode) && !paragraphs.isEmpty()) renderText(paragraphs);
        }
    }

    private void updateControls() {
        if (root == null) return;
        boolean has = pageCount > 0;
        previous.setEnabled(has && pageIndex > 0);
        next.setEnabled(has && pageIndex < pageCount - 1);
        pageLabel.setText(has ? (pageIndex + 1) + " / " + pageCount : t("android.pdf.noPages"));
        zoomLabel.setText(Math.round(zoom * 100) + "%");
        boolean isBionic = BIONIC.equals(mode);
        zoomLabel.setVisibility(isBionic ? View.GONE : View.VISIBLE);
        zoomMinus.setVisibility(isBionic ? View.GONE : View.VISIBLE);
        zoomPlus.setVisibility(isBionic ? View.GONE : View.VISIBLE);
        bionic.setBackground(MobileDashboard.shape(
                BIONIC.equals(mode) ? palette().accent() : palette().secondaryButton(), dp(8)));
        original.setBackground(MobileDashboard.shape(
                ORIGINAL.equals(mode) ? palette().accent() : palette().secondaryButton(), dp(8)));
        hybrid.setBackground(MobileDashboard.shape(
                HYBRID.equals(mode) ? palette().accent() : palette().secondaryButton(), dp(8)));
        bionic.setTextColor(BIONIC.equals(mode) ? palette().accentText() : palette().secondaryButtonText());
        original.setTextColor(ORIGINAL.equals(mode) ? palette().accentText() : palette().secondaryButtonText());
        hybrid.setTextColor(HYBRID.equals(mode) ? palette().accentText() : palette().secondaryButtonText());
        placeholder.setVisibility(has ? View.GONE : View.VISIBLE);
        imageScroll.setVisibility(has && !isBionic ? View.VISIBLE : View.GONE);
        textScroll.setVisibility(has && isBionic ? View.VISIBLE : View.GONE);
        status.setText(has ? documentName : t("android.pdf.empty"));
    }

    /** Called with an ACTION_OPEN_DOCUMENT or explorer content URI. */
    public void open(Uri source, String suggestedName) {
        if (disposed) return;
        if (source == null || !"content".equalsIgnoreCase(source.getScheme())) {
            error(t("android.pdf.error.uri"));
            return;
        }
        int token = ++generation;
        ++renderTicket;
        pageCount = 0;
        paragraphs = List.of();
        documentName = suggestedName == null || suggestedName.isBlank()
                ? t("android.pdf.document") : suggestedName;
        if (documentTitle != null) documentTitle.setText(documentName);
        if (status != null) status.setText(t("android.pdf.loading"));
        if (imageView != null) imageView.setImageDrawable(null);
        if (textView != null) textView.setText("");
        updateControls();
        if (status != null) status.setText(t("android.pdf.loading"));

        worker.execute(() -> {
            closeWorkerDocument();
            if (disposed || token != generation) return;
            Path tmp = null;
            ParcelFileDescriptor fd = null;
            PdfRenderer loaded = null;
            PDDocument texts = null;
            try {
                tmp = Files.createTempFile(activity.getCacheDir().toPath(), "nc-pdf-", ".pdf");
                try (InputStream input = activity.getContentResolver().openInputStream(source);
                     OutputStream output = Files.newOutputStream(tmp)) {
                    if (input == null) throw new IOException(t("android.pdf.error.uri"));
                    byte[] data = new byte[16384];
                    long total = 0;
                    int count;
                    while ((count = input.read(data)) != -1) {
                        if (disposed || token != generation) return;
                        total += count;
                        if (total > MAX_DOCUMENT_BYTES) throw new IOException(t("android.pdf.error.size"));
                        output.write(data, 0, count);
                    }
                }
                if (Files.size(tmp) < 5) throw new IOException(t("android.pdf.error.invalid"));
                try (InputStream input = Files.newInputStream(tmp)) {
                    if (input.read() != '%' || input.read() != 'P'
                            || input.read() != 'D' || input.read() != 'F'
                            || input.read() != '-')
                        throw new IOException(t("android.pdf.error.invalid"));
                }
                fd = ParcelFileDescriptor.open(tmp.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
                loaded = new PdfRenderer(fd);
                int count = loaded.getPageCount();
                if (count < 1) throw new IOException(t("android.pdf.error.noPages"));
                // Text extraction is optional for opening the original document.
                try {
                    PDFBoxResourceLoader.init(activity.getApplicationContext());
                    texts = PDDocument.load(tmp.toFile());
                } catch (Exception | LinkageError | OutOfMemoryError textFailure) {
                    // Optional PDFBox initialization must never take down the host.
                    // Even if font resources are unavailable, Original mode still works.
                    android.util.Log.w("NeuroCenter-PDF",
                            "Optional PDF text extraction unavailable", textFailure);
                    texts = null;
                }
                if (disposed || token != generation) return;
                cachedDocument = tmp; tmp = null;
                descriptor = fd; fd = null;
                renderer = loaded; loaded = null;
                textDocument = texts; texts = null;
                int pages = count;
                String id = hash(source.toString());
                activity.runOnUiThread(() -> {
                    if (disposed || token != generation) return;
                    documentKey = id;
                    pageCount = pages;
                    pageIndex = clamp(preferences.getInt("page|" + id, 1) - 1, 0, pages - 1);
                    documentTitle.setText(documentName);
                    updateControls();
                    drawPage();
                });
            } catch (Exception | LinkageError | OutOfMemoryError failure) {
                android.util.Log.e("NeuroCenter-PDF", "Could not open PDF", failure);
                activity.runOnUiThread(() -> {
                    if (!disposed && token == generation) {
                        updateControls();
                        error(failure.getMessage() == null
                                ? t("android.pdf.error.open") : failure.getMessage());
                    }
                });
            } finally {
                if (loaded != null) loaded.close();
                if (fd != null) try { fd.close(); } catch (IOException ignored) { }
                if (texts != null) try { texts.close(); } catch (IOException ignored) { }
                if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
        });
    }

    private void drawPage() {
        if (disposed || pageCount <= 0) return;
        int ticket = ++renderTicket;
        int token = generation;
        int index = pageIndex;
        String requestedMode = mode;
        int currentStrength = strength;
        double currentZoom = zoom;
        status.setText(t("android.pdf.rendering"));
        paragraphs = List.of();
        worker.execute(() -> {
            if (disposed || ticket != renderTicket || token != generation
                    || renderer == null) return;
            try {
                if (BIONIC.equals(requestedMode)) {
                    if (textDocument == null)
                        throw new IOException(t("android.pdf.error.extract"));
                    MobilePdfText.Extraction result = MobilePdfText.extract(
                            textDocument, index, false, currentStrength);
                    activity.runOnUiThread(() -> {
                        if (!valid(token, ticket)) return;
                        try {
                            paragraphs = result.paragraphs();
                            renderText(paragraphs);
                            updateControls();
                        } catch (RuntimeException | OutOfMemoryError displayFailure) {
                            android.util.Log.e("NeuroCenter-PDF",
                                    "Could not display Bionic page", displayFailure);
                            error(t("android.pdf.error.render"));
                        }
                    });
                } else {
                    Bitmap bitmap;
                    int displayWidth;
                    int displayHeight;
                    try (PdfRenderer.Page page = renderer.openPage(index)) {
                        float pageWidth = page.getWidth();
                        float pageHeight = page.getHeight();
                        if (pageWidth < 1 || pageHeight < 1)
                            throw new IOException(t("android.pdf.error.invalid"));
                        int screen = activity.getResources().getDisplayMetrics().widthPixels;
                        displayWidth = Math.max(140, (int) Math.round((screen - dp(28)) * currentZoom));
                        displayHeight = Math.max(1, (int) Math.round(displayWidth * pageHeight / pageWidth));
                        double desiredWidth = Math.min(4096, displayWidth * 2.0);
                        double desiredHeight = desiredWidth * pageHeight / pageWidth;
                        double scale = Math.min(1, Math.sqrt(11_000_000.0
                                / Math.max(1, desiredWidth * desiredHeight)));
                        int pixelWidth = Math.max(1, (int) Math.round(desiredWidth * scale));
                        int pixelHeight = Math.max(1, (int) Math.round(desiredHeight * scale));
                        bitmap = Bitmap.createBitmap(pixelWidth, pixelHeight, Bitmap.Config.ARGB_8888);
                        bitmap.eraseColor(Color.WHITE);
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        if (HYBRID.equals(requestedMode) && textDocument != null) {
                            MobilePdfText.Extraction extracted = MobilePdfText.extract(
                                    textDocument, index, true, currentStrength);
                            MobilePdfText.embolden(bitmap, extracted.glyphs(),
                                    pageWidth, pageHeight, currentStrength);
                        }
                    }
                    int logicalWidth = displayWidth;
                    int logicalHeight = displayHeight;
                    activity.runOnUiThread(() -> {
                        if (!valid(token, ticket)) { bitmap.recycle(); return; }
                        try {
                            imageView.setImageBitmap(bitmap);
                            imageView.setLayoutParams(new FrameLayout.LayoutParams(
                                    logicalWidth, logicalHeight));
                            imageScroll.scrollTo(0, 0);
                            imageHorizontal.scrollTo(0, 0);
                            updateControls();
                        } catch (RuntimeException | OutOfMemoryError displayFailure) {
                            android.util.Log.e("NeuroCenter-PDF",
                                    "Could not display raster page", displayFailure);
                            imageView.setImageDrawable(null);
                            error(t("android.pdf.error.render"));
                        }
                    });
                }
            } catch (Exception | LinkageError | OutOfMemoryError failure) {
                android.util.Log.e("NeuroCenter-PDF", "Could not render PDF page", failure);
                activity.runOnUiThread(() -> {
                    if (valid(token, ticket)) error(
                            failure.getMessage() == null ? t("android.pdf.error.render")
                                    : failure.getMessage());
                });
            }
        });
    }

    private void renderText(List<String> value) {
        if (textView == null || disposed) return;
        textView.setText(value.isEmpty() ? t("android.pdf.error.noText")
                : MobilePdfText.styled(value, strength));
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize);
        textView.setTypeface(switch (fontFamily) {
            case "serif" -> Typeface.SERIF;
            case "mono" -> Typeface.MONOSPACE;
            default -> Typeface.SANS_SERIF;
        });
        textView.setLineSpacing(dp(2), lineSpacing);
        textView.setBackgroundColor(READING_BACK[readingTheme]);
        textView.setTextColor(READING_FORE[readingTheme]);
        int screenDp = (int) (activity.getResources().getDisplayMetrics().widthPixels
                / activity.getResources().getDisplayMetrics().density);
        int columnDp = Math.min(screenDp - 20, widthDp);
        // ScrollView extends FrameLayout: a generic ViewGroup.LayoutParams is NOT
        // accepted by FrameLayout.onMeasure and crashes on the first Bionic page.
        // Preserve the FrameLayout.LayoutParams created by textScroll.addView().
        int side = Math.max(dp(18), (activity.getResources().getDisplayMetrics().widthPixels
                - dp(columnDp)) / 2);
        textView.setPadding(side, dp(22), side, dp(48));
        textScroll.setBackgroundColor(READING_BACK[readingTheme]);
        textScroll.post(() -> textScroll.scrollTo(0, 0));
        status.setText(value.isEmpty() ? t("android.pdf.error.noText") : documentName);
    }

    private void setPage(int value) {
        if (pageCount == 0) return;
        int nextIndex = clamp(value, 0, pageCount - 1);
        if (nextIndex == pageIndex) return;
        pageIndex = nextIndex;
        if (documentKey != null) preferences.edit()
                .putInt("page|" + documentKey, pageIndex + 1).apply();
        updateControls();
        drawPage();
    }

    private void askPage() {
        if (pageCount < 1) return;
        EditText pageInput = new EditText(activity);
        pageInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pageInput.setSingleLine(true);
        pageInput.setText(String.valueOf(pageIndex + 1));
        pageInput.selectAll();
        new AlertDialog.Builder(activity, AndroidThemeManager.dialogTheme(activity))
                .setTitle(t("android.pdf.goPage"))
                .setView(pageInput)
                .setPositiveButton(t("android.pdf.go"), (dialog, button) -> {
                    try { setPage(Integer.parseInt(pageInput.getText().toString().trim()) - 1); }
                    catch (NumberFormatException ignored) { }
                })
                .setNegativeButton(t("mobile.a026"), null)
                .show();
    }

    private void switchMode(String nextMode) {
        if (mode.equals(nextMode)) return;
        mode = nextMode;
        preferences.edit().putString("mode", mode).apply();
        updateControls();
        drawPage();
    }

    private void changeZoom(double delta) {
        zoom = Math.max(.4, Math.min(3, Math.round((zoom + delta) * 100) / 100.0));
        preferences.edit().putString("zoom", String.valueOf(zoom)).apply();
        updateControls();
        if (!BIONIC.equals(mode)) drawPage();
    }

    private void showSettings() {
        String[] fonts = {"SansSerif", "Serif", "Monospace"};
        String[] codes = {"sans", "serif", "mono"};
        List<String> readingNames = new ArrayList<>();
        for (String key : READING_KEYS) readingNames.add(t(key));
        LinearLayout content = vertical();
        content.setPadding(dp(18), dp(4), dp(18), dp(8));
        Spinner font = spinner(fonts, indexOf(codes, fontFamily));
        Spinner paper = spinner(readingNames.toArray(new String[0]), readingTheme);
        SeekBar size = slider(12, 42, fontSize);
        SeekBar spacing = slider(10, 30, Math.round(lineSpacing * 10));
        SeekBar bold = slider(1, 5, strength);
        SeekBar width = slider(260, 1200, widthDp);
        addOption(content, t("android.pdf.font"), font);
        addOption(content, t("android.pdf.size"), size);
        addOption(content, t("android.pdf.spacing"), spacing);
        addOption(content, t("android.pdf.strength"), bold);
        addOption(content, t("android.pdf.width"), width);
        addOption(content, t("android.pdf.paper"), paper);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        new AlertDialog.Builder(activity, AndroidThemeManager.dialogTheme(activity))
                .setTitle(t("android.pdf.settings"))
                .setView(scroll)
                .setNegativeButton(t("mobile.a026"), null)
                .setPositiveButton(t("mobile.a025"), (dialog, which) -> {
                    fontFamily = codes[font.getSelectedItemPosition()];
                    readingTheme = paper.getSelectedItemPosition();
                    fontSize = size.getProgress() + 12;
                    lineSpacing = (spacing.getProgress() + 10) / 10f;
                    strength = bold.getProgress() + 1;
                    widthDp = width.getProgress() + 260;
                    preferences.edit().putString("font", fontFamily)
                            .putInt("readingTheme", readingTheme)
                            .putInt("fontSize", fontSize)
                            .putString("spacing", String.valueOf(lineSpacing))
                            .putInt("strength", strength)
                            .putInt("width", widthDp).apply();
                    if (BIONIC.equals(mode) && pageCount > 0) {
                        if (paragraphs.isEmpty()) drawPage();
                        else renderText(paragraphs);
                    } else if (HYBRID.equals(mode) && pageCount > 0) drawPage();
                }).show();
    }

    private Spinner spinner(String[] options, int selected) {
        android.view.ContextThemeWrapper themed = new android.view.ContextThemeWrapper(
                activity, AndroidThemeManager.dialogTheme(activity));
        Spinner spinner = new Spinner(themed);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(themed,
                android.R.layout.simple_spinner_dropdown_item, options);
        spinner.setAdapter(adapter);
        spinner.setSelection(clamp(selected, 0, options.length - 1));
        return spinner;
    }

    private SeekBar slider(int min, int max, int selected) {
        SeekBar bar = new SeekBar(activity);
        bar.setMax(max - min);
        bar.setProgress(clamp(selected, min, max) - min);
        return bar;
    }

    private void addOption(LinearLayout content, String label, View control) {
        content.addView(label(label, 14, true, palette().foreground()));
        content.addView(control, new LinearLayout.LayoutParams(-1, dp(54)));
    }

    private static int indexOf(String[] values, String wanted) {
        for (int i = 0; i < values.length; i++) if (values[i].equals(wanted)) return i;
        return 0;
    }

    private void error(String detail) {
        if (status != null) status.setText(t("android.pdf.error.title"));
        new AlertDialog.Builder(activity, AndroidThemeManager.dialogTheme(activity))
                .setTitle(t("android.pdf.error.title"))
                .setMessage(detail)
                .setPositiveButton(t("mobile.a027"), null).show();
    }

    private void closeWorkerDocument() {
        if (textDocument != null) {
            try { textDocument.close(); } catch (IOException ignored) { }
            textDocument = null;
        }
        if (renderer != null) {
            try { renderer.close(); }
            catch (RuntimeException closeFailure) {
                android.util.Log.w("NeuroCenter-PDF", "Closing PDF renderer", closeFailure);
            } finally { renderer = null; }
        }
        if (descriptor != null) {
            try { descriptor.close(); } catch (IOException ignored) { }
            descriptor = null;
        }
        if (cachedDocument != null) {
            try { Files.deleteIfExists(cachedDocument); } catch (IOException ignored) { }
            cachedDocument = null;
        }
    }

    public void dispose() {
        if (disposed) return;
        disposed = true;
        ++generation;
        ++renderTicket;
        worker.execute(this::closeWorkerDocument);
        worker.shutdown();
    }

    private static String hash(String original) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(original.getBytes(StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder(32);
            for (int i = 0; i < 16; i++)
                output.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            return output.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String t(String key) { return AndroidLang.t(activity, key); }
    private AndroidThemeManager.Palette palette() { return AndroidThemeManager.palette(activity); }
    private LinearLayout vertical() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    private LinearLayout horizontal() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private Button button(String text, boolean primary) {
        Button b = new Button(activity);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(3), 0, dp(3), 0);
        b.setTextColor(primary ? palette().accentText() : palette().secondaryButtonText());
        b.setBackground(MobileDashboard.shape(
                primary ? palette().accent() : palette().secondaryButton(), dp(8)));
        return b;
    }
    private TextView label(String value, int size, boolean bold, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextColor(color);
        v.setTextSize(size);
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
    private static int clamp(int value, int lo, int hi) {
        return Math.min(hi, Math.max(lo, value));
    }
    private boolean valid(int token, int ticket) {
        return !disposed && token == generation && ticket == renderTicket;
    }
}
