package com.neurocenter.core;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.graphics.Typeface;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Android counterpart of desktop BionicText, with glyph-aware hybrid rendering. */
final class MobilePdfText {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
    static final double[] STRENGTH = {0.25, 0.35, 0.50, 0.60, 0.70};

    private MobilePdfText() {}

    static Extraction extract(PDDocument document, int pageIndex, boolean collectGlyphs,
                              int strength) throws IOException {
        List<TextPosition> positions = new ArrayList<>();
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override protected void processTextPosition(TextPosition glyph) {
                if (collectGlyphs) positions.add(glyph);
                super.processTextPosition(glyph);
            }
        };
        stripper.setSortByPosition(true);
        stripper.setStartPage(pageIndex + 1);
        stripper.setEndPage(pageIndex + 1);
        String raw = stripper.getText(document);
        List<TextPosition> prefixes = collectGlyphs
                ? selectedGlyphs(positions, STRENGTH[clamp(strength, 1, 5) - 1])
                : List.of();
        return new Extraction(paragraphs(raw), prefixes);
    }

    record Extraction(List<String> paragraphs, List<TextPosition> glyphs) {}

    /** Keep desktop's paragraph reconstruction: blank lines, headings and split words. */
    static List<String> paragraphs(String raw) {
        String[] lines = (raw == null ? "" : raw).replace("\r", "").split("\n");
        int max = 0;
        for (String line : lines) max = Math.max(max, line.strip().length());
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                flush(out, current);
                continue;
            }
            if (current.length() > 0) {
                if (current.charAt(current.length() - 1) == '-'
                        && Character.isLowerCase(trimmed.codePointAt(0))) {
                    current.setLength(current.length() - 1);
                } else {
                    current.append(' ');
                }
            }
            current.append(trimmed);
            char end = trimmed.charAt(trimmed.length() - 1);
            boolean sentenceEnd = ".?!…\")»”".indexOf(end) >= 0 || end == ':';
            boolean shortLine = trimmed.length() < max * 0.70;
            boolean heading = !sentenceEnd && trimmed.length() < max * 0.45
                    && end != ',' && end != ';' && end != '-';
            if ((sentenceEnd && shortLine) || heading) flush(out, current);
        }
        flush(out, current);
        return out;
    }

    private static void flush(List<String> out, StringBuilder current) {
        if (current.length() != 0) {
            out.add(current.toString().strip());
            current.setLength(0);
        }
    }

    static SpannableStringBuilder styled(List<String> paragraphs, int strength) {
        SpannableStringBuilder styled = new SpannableStringBuilder();
        double ratio = STRENGTH[clamp(strength, 1, 5) - 1];
        for (String paragraph : paragraphs) {
            Matcher word = WORD.matcher(paragraph);
            while (word.find()) {
                int count = paragraph.codePointCount(word.start(), word.end());
                int boldPoints = Math.max(1, (int) Math.ceil(count * ratio));
                int end = paragraph.offsetByCodePoints(word.start(), Math.min(count, boldPoints));
                // Record positions before appending, and use exclusive span boundaries.
                int offset = styled.length();
                styled.append(paragraph, word.start(), word.end());
                styled.setSpan(new StyleSpan(Typeface.BOLD), offset, offset + end - word.start(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                // Append whitespace and punctuation in their original positions.
            }
            // Rebuild this paragraph with the same spans but original separators.
            // Prefix spans above use word-only text; replace with faithful paragraph below.
            if (paragraph.length() > 0) {
                // Remove the provisional word-only part and append the real paragraph.
                int provisionalStart = styled.length();
            }
        }
        return appendStyledParagraphs(paragraphs, ratio);
    }

    private static SpannableStringBuilder appendStyledParagraphs(List<String> paragraphs, double ratio) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (String paragraph : paragraphs) {
            if (out.length() > 0) out.append("\n\n");
            int offset = out.length();
            out.append(paragraph);
            Matcher matcher = WORD.matcher(paragraph);
            while (matcher.find()) {
                int points = paragraph.codePointCount(matcher.start(), matcher.end());
                int bold = Math.min(points, Math.max(1, (int) Math.ceil(points * ratio)));
                int end = paragraph.offsetByCodePoints(matcher.start(), bold);
                out.setSpan(new StyleSpan(Typeface.BOLD), offset + matcher.start(), offset + end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return out;
    }

    /** Gather prefix glyphs, distinguishing words by both spaces and PDF glyph geometry. */
    private static List<TextPosition> selectedGlyphs(List<TextPosition> positions, double ratio) {
        List<TextPosition> selected = new ArrayList<>();
        List<TextPosition> word = new ArrayList<>();
        TextPosition previous = null;
        for (TextPosition current : positions) {
            String unicode = current.getUnicode();
            if (unicode == null || unicode.isEmpty()
                    || !WORD.matcher(unicode).matches()) {
                mark(word, selected, ratio);
                word.clear();
                previous = null;
                continue;
            }
            if (!word.isEmpty() && visualBreak(previous, current)) {
                mark(word, selected, ratio);
                word.clear();
            }
            word.add(current);
            previous = current;
        }
        mark(word, selected, ratio);
        return selected;
    }

    private static boolean visualBreak(TextPosition previous, TextPosition current) {
        if (previous == null) return false;
        if (Math.abs(previous.getDir() - current.getDir()) > 1f) return true;
        float height = Math.max(previous.getHeightDir(), current.getHeightDir());
        if (Math.abs(previous.getYDirAdj() - current.getYDirAdj()) > Math.max(1f, height * .45f))
            return true;
        float gap = current.getXDirAdj() - previous.getXDirAdj() - previous.getWidthDirAdj();
        return gap > Math.max(1f, previous.getWidthOfSpace() * .45f);
    }

    private static void mark(List<TextPosition> word, List<TextPosition> selected, double ratio) {
        int total = 0;
        for (TextPosition position : word) {
            String value = position.getUnicode();
            if (value != null) total += value.codePointCount(0, value.length());
        }
        int needed = Math.max(1, (int) Math.ceil(total * ratio));
        int counted = 0;
        for (TextPosition position : word) {
            if (counted >= needed) break;
            selected.add(position);
            counted += position.getUnicode().codePointCount(0, position.getUnicode().length());
        }
    }

    /**
     * Reinforces the ORIGINAL raster glyph silhouettes, rather than drawing a
     * second font on top. Android PdfRenderer preserves embedded PDF fonts;
     * this bounded 1-pixel dilation leaves those font shapes unchanged.
     *
     * Non-horizontal text is left intact. Image-only PDFs have no glyphs
     * and remain readable in their original presentation.
     */
    static void embolden(Bitmap bitmap, List<TextPosition> glyphs,
                         float pageWidth, float pageHeight, int strength) {
        if (bitmap == null || glyphs.isEmpty() || pageWidth <= 0 || pageHeight <= 0) return;
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        float scaleX = w / pageWidth, scaleY = h / pageHeight;
        int paper = bitmap.getPixel(Math.min(5, w - 1), Math.min(5, h - 1));
        boolean darkInk = brightness(paper) >= 125;
        int radius = strength >= 4 ? 2 : 1;
        for (TextPosition glyph : glyphs) {
            if (Math.abs(glyph.getDir()) > .5f) continue;
            float x = glyph.getXDirAdj();
            float y = glyph.getYDirAdj() - glyph.getHeightDir();
            float width = glyph.getWidthDirAdj();
            float height = glyph.getHeightDir();
            if (width <= 0 || height <= 0) continue;
            int left = clamp((int) Math.floor((x - .35f) * scaleX), 0, w - 1);
            int top = clamp((int) Math.floor((y - .35f) * scaleY), 0, h - 1);
            int right = clamp((int) Math.ceil((x + width + .35f) * scaleX), 0, w);
            int bottom = clamp((int) Math.ceil((y + height + .35f) * scaleY), 0, h);
            int rw = right - left, rh = bottom - top;
            if (rw < 2 || rh < 2 || rw * (long) rh > 80_000L) continue;
            int[] original = new int[rw * rh];
            bitmap.getPixels(original, 0, rw, left, top, rw, rh);
            int[] thicker = original.clone();
            for (int iy = radius; iy < rh - radius; iy++) {
                for (int ix = radius; ix < rw - radius; ix++) {
                    int ink = original[iy * rw + ix];
                    int level = brightness(ink);
                    if (Color.alpha(ink) < 225) continue;
                    if (darkInk ? level >= 125 : level <= 135) continue;
                    for (int dx = -radius; dx <= radius; dx++) {
                        int dest = iy * rw + ix + dx;
                        int old = original[dest];
                        // Do not blur the glyph or repaint its color on photographs.
                        if (darkInk && brightness(old) <= level) continue;
                        if (!darkInk && brightness(old) >= level) continue;
                        float opacity = Math.abs(dx) == 2 ? .35f : .65f;
                        thicker[dest] = mix(old, ink, opacity);
                    }
                }
            }
            bitmap.setPixels(thicker, 0, rw, left, top, rw, rh);
        }
    }

    private static int mix(int background, int foreground, float amount) {
        float inv = 1f - amount;
        return Color.argb(255,
                Math.round(Color.red(background) * inv + Color.red(foreground) * amount),
                Math.round(Color.green(background) * inv + Color.green(foreground) * amount),
                Math.round(Color.blue(background) * inv + Color.blue(foreground) * amount));
    }

    private static int brightness(int color) {
        return (Color.red(color) * 299 + Color.green(color) * 587
                + Color.blue(color) * 114) / 1000;
    }

    private static int clamp(int value, int lo, int hi) {
        return Math.max(lo, Math.min(hi, value));
    }
}
