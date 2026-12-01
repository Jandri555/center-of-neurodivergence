package com.neurocenter.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.database.Cursor;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Android implementation of the desktop .tme contract.
 * Uses the SAME theme.json fields: base, compatibility, colors, background,
 * centerIcon and appIcons. Untrusted packages are just data, never code.
 */
public final class AndroidThemeManager {
    private static final Gson JSON = new Gson();
    private static final long MAX_PACKAGE = 20L * 1024 * 1024;
    private static final int MAX_ENTRIES = 200;
    private static final int MAX_MANIFEST = 128 * 1024;
    private static final String SETTINGS = "neurocenter_theme";
    private static final String SELECTED = "selected_theme";
    private static volatile Theme cached;
    private static volatile String cachedId;

    private AndroidThemeManager() {}

    public record Background(Path image, int darkening, int transparency) {}

    public record Theme(String id, String name, String author, String version,
                        String base, Path directory, JsonObject colors,
                        JsonObject appIcons, Path centerIcon, Background background) {
        public boolean builtIn() { return directory == null; }
        @Override public String toString() { return name; }
    }

    /** Semantic Android colors mapped from desktop FlatLaf theme.json roles. */
    public record Palette(int background, int surface, int foreground, int secondaryText,
                          int accent, int accentText, int secondaryButton,
                          int secondaryButtonText, int toolbar, int toolbarText,
                          int panel, int border) {}

    public static String selectedId(Context context) {
        return context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
                .getString(SELECTED, "dark");
    }

    public static synchronized void reload() {
        cached = null;
        cachedId = null;
    }

    public static synchronized Theme current(Context context) {
        String id = selectedId(context);
        if (cached != null && id.equals(cachedId)) return cached;
        Theme result = builtin(context, "dark");
        if ("light".equals(id)) result = builtin(context, "light");
        else if (!"dark".equals(id)) {
            try {
                Path dir = AppPaths.themesDir(context).resolve(id).normalize();
                if (!dir.getParent().equals(AppPaths.themesDir(context))
                        || !Files.isDirectory(dir)) throw new IOException("Missing selected theme");
                result = parse(dir, true);
            } catch (IOException | RuntimeException ignored) {
                // A removed or damaged theme cannot stop application startup.
                context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
                        .edit().putString(SELECTED, "dark").apply();
                id = "dark";
            }
        }
        cached = result;
        cachedId = id;
        return result;
    }

    public static void select(Context context, String id) throws IOException {
        boolean exists = available(context).stream().anyMatch(t -> t.id().equals(id));
        if (!exists) throw new IOException(AndroidLang.t(context, "android.theme.error.notInstalled"));
        context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
                .edit().putString(SELECTED, id).apply();
        reload();
    }

    public static List<Theme> available(Context context) {
        List<Theme> themes = new ArrayList<>();
        themes.add(builtin(context, "light"));
        themes.add(builtin(context, "dark"));
        try {
            Path root = AppPaths.themesDir(context);
            Files.createDirectories(root);
            try (var dirs = Files.list(root)) {
                for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                    try {
                        Theme theme = parse(dir, true);
                        if (!theme.builtIn()) themes.add(theme);
                    } catch (IOException | RuntimeException ignored) {
                        // Ignore broken or desktop-only installed packages.
                    }
                }
            }
        } catch (IOException ignored) { }
        return List.copyOf(themes);
    }

    private static Theme builtin(Context context, String id) {
        String labelKey = "light".equals(id) ? "android.theme.light" : "android.theme.dark";
        return new Theme(id, AndroidLang.t(context, labelKey),
                "Center of Neurodivergence", "1.0", id,
                null, new JsonObject(), new JsonObject(), null, null);
    }

    /** Match host dialogs to the selected light/dark base, including external apps. */
    public static int dialogTheme(Context context) {
        return "dark".equals(current(context).base())
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    public static Palette palette(Context context) {
        Theme theme = current(context);
        boolean dark = "dark".equals(theme.base());
        JsonObject c = theme.colors();
        int background = color(c, "background", dark ? 0xFF181818 : Color.WHITE);
        int surface = color(c, "surface", dark ? 0xFF202020 : Color.WHITE);
        int foreground = color(c, "foreground", dark ? 0xFFF3F4F6 : 0xFF18212C);
        int text = color(c, "text", foreground);
        int accent = color(c, "primary", dark ? 0xFF6BD5E4 : 0xFF246E83);
        int primaryText = color(c, "buttonDefaultText", contrast(accent));
        int button = color(c, "button", dark ? 0xFF292929 : 0xFFE9EDF2);
        int buttonText = color(c, "buttonText", text);
        int toolbar = color(c, "titleBar", background);
        int toolbarText = color(c, "titleBarText", text);
        int panel = color(c, "dialog", surface);
        int border = color(c, "border", dark ? 0xFF454545 : 0xFFD8DFE8);
        int secondary = color(c, "secondaryText", dark ? 0xFFB7BEC9 : 0xFF576273);
        return new Palette(background, surface, text, secondary,
                accent, primaryText, button, buttonText, toolbar, toolbarText,
                panel, border);
    }

    private static int contrast(int color) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        return (r * 299 + g * 587 + b * 114) / 1000 >= 145
                ? 0xFF111827 : Color.WHITE;
    }

    private static int color(JsonObject json, String key, int fallback) {
        String raw = string(json, key);
        if (raw == null) return fallback;
        try { return Color.parseColor(raw.trim()) | 0xFF000000; }
        catch (IllegalArgumentException ex) { return fallback; }
    }

    public static Drawable wallpaper(Context context) {
        Theme theme = current(context);
        Palette p = palette(context);
        if (theme.background() == null) return new android.graphics.drawable.ColorDrawable(p.background());
        Bitmap bitmap = loadImage(theme.background().image(), 2048);
        if (bitmap == null) return new android.graphics.drawable.ColorDrawable(p.background());
        return new WallpaperDrawable(bitmap, p.surface(),
                theme.background().darkening(), theme.background().transparency());
    }

    /** Icon overrides are applied to app cards and Android home shortcuts. */
    public static Bitmap appIcon(Context context, String appId, int pixels) {
        Theme theme = current(context);
        if (theme.builtIn() || appId == null) return null;
        String resource = string(theme.appIcons(), appId);
        if (resource == null) return null;
        Path file = resource(theme.directory(), resource);
        return file == null ? null : loadImage(file, Math.max(96, pixels));
    }

    public static Bitmap centerIcon(Context context, int pixels) {
        Theme theme = current(context);
        return theme.centerIcon() == null ? null
                : loadImage(theme.centerIcon(), Math.max(96, pixels));
    }

    private static Bitmap loadImage(Path path, int maxWidth) {
        if (path == null) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path.toString(), bounds);
            if (bounds.outWidth < 1 || bounds.outHeight < 1
                    || bounds.outWidth > 16384 || bounds.outHeight > 16384
                    || (long) bounds.outWidth * bounds.outHeight > 40_000_000L) return null;
            BitmapFactory.Options decoded = new BitmapFactory.Options();
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / sample > maxWidth) sample *= 2;
            decoded.inSampleSize = sample;
            return BitmapFactory.decodeFile(path.toString(), decoded);
        } catch (RuntimeException | OutOfMemoryError ex) { return null; }
    }

    public static String install(Context context, Uri uri) throws IOException {
        if (uri == null || !"content".equals(uri.getScheme()))
            throw fail(context, "android.theme.error.pickFile");
        String name = null;
        try (Cursor cursor = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null || name.isBlank()) name = uri.getLastPathSegment();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".tme"))
            throw fail(context, "android.theme.error.extension");

        Path root = AppPaths.themesDir(context);
        Files.createDirectories(root);
        Path staging = Files.createTempFile(root, ".incoming-theme-", ".zip");
        Path unpacked = Files.createTempDirectory(root, ".install-");
        boolean installed = false;
        try {
            long copied = 0;
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 OutputStream output = Files.newOutputStream(staging)) {
                if (input == null) throw fail(context, "android.theme.error.read");
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    copied += n;
                    if (copied > MAX_PACKAGE) throw fail(context, "android.theme.error.size");
                    output.write(buffer, 0, n);
                }
            }
            Set<String> names = new HashSet<>();
            int entries = 0;
            long total = 0;
            try (InputStream raw = Files.newInputStream(staging);
                 ZipInputStream zip = new ZipInputStream(raw)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > MAX_ENTRIES) throw fail(context, "android.theme.error.entries");
                    String item = entry.getName().replace('\\', '/');
                    if (!safeEntry(item) || !names.add(item))
                        throw fail(context, "android.theme.error.path");
                    if (!item.equals("theme.json") && !item.startsWith("resources/"))
                        throw fail(context, "android.theme.error.contents");
                    Path target = unpacked.resolve(item).normalize();
                    if (!target.startsWith(unpacked)) throw fail(context, "android.theme.error.path");
                    if (entry.isDirectory()) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        try (OutputStream out = Files.newOutputStream(target)) {
                            byte[] buffer = new byte[8192];
                            int n;
                            while ((n = zip.read(buffer)) != -1) {
                                total += n;
                                if (total > MAX_PACKAGE) throw fail(context, "android.theme.error.size");
                                out.write(buffer, 0, n);
                            }
                        }
                    }
                    zip.closeEntry();
                }
            }
            Theme theme = parse(unpacked, false);
            Path dest = root.resolve(theme.id());
            if (Files.exists(dest)) throw fail(context, "android.theme.error.duplicate");
            try { Files.move(unpacked, dest, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException ex) { Files.move(unpacked, dest); }
            installed = true;
            reload();
            return theme.id();
        } finally {
            Files.deleteIfExists(staging);
            if (!installed) deleteTree(unpacked);
        }
    }

    public static void uninstall(Context context, String id) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,48}")
                || "light".equals(id) || "dark".equals(id))
            throw fail(context, "android.theme.error.builtin");
        Path root = AppPaths.themesDir(context);
        Path folder = root.resolve(id).normalize();
        if (!folder.getParent().equals(root) || !Files.isDirectory(folder))
            throw fail(context, "android.theme.error.notInstalled");
        if (id.equals(selectedId(context))) {
            context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
                    .edit().putString(SELECTED, "dark").apply();
        }
        deleteTree(folder);
        reload();
    }

    /** Strict mobile compatibility, including desktop's "missing means false" contract. */
    private static Theme parse(Path folder, boolean matchName) throws IOException {
        Path manifest = folder.resolve("theme.json");
        if (!Files.isRegularFile(manifest) || Files.size(manifest) > MAX_MANIFEST)
            throw new IOException("android.theme.error.manifest");
        JsonObject json;
        try (var reader = Files.newBufferedReader(manifest)) {
            json = JSON.fromJson(reader, JsonObject.class);
        } catch (RuntimeException ex) {
            throw new IOException("android.theme.error.manifest", ex);
        }
        if (json == null) throw new IOException("android.theme.error.manifest");
        String id = string(json, "id");
        String name = string(json, "name");
        String base = string(json, "base");
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,48}")
                || "light".equals(id) || "dark".equals(id)
                || name == null || name.isBlank()
                || (!"dark".equals(base) && !"light".equals(base))
                || (matchName && !folder.getFileName().toString().equals(id)))
            throw new IOException("android.theme.error.manifest");

        JsonObject compatibility = object(json, "compatibility");
        if (json.has("compatibility") && !json.get("compatibility").isJsonObject())
            throw new IOException("android.theme.error.compatibility");
        JsonElement mobile = compatibility.get("mobile");
        JsonElement desktop = compatibility.get("desktop");
        if (!validFlag(mobile) || !validFlag(desktop))
            throw new IOException("android.theme.error.compatibility");
        if (mobile == null || !mobile.getAsBoolean())
            throw new IOException("android.theme.error.desktopOnly");

        JsonObject colors = object(json, "colors");
        if (json.has("colors") && !json.get("colors").isJsonObject())
            throw new IOException("android.theme.error.manifest");
        JsonObject icons = object(json, "appIcons");
        if (json.has("appIcons") && !json.get("appIcons").isJsonObject())
            throw new IOException("android.theme.error.manifest");

        JsonObject bgJson = object(json, "background");
        if (json.has("background") && !json.get("background").isJsonObject())
            throw new IOException("android.theme.error.manifest");
        Path bg = null;
        if (bgJson.has("image")) {
            String image = string(bgJson, "image");
            if (image == null || !image.toLowerCase(Locale.ROOT).endsWith(".png"))
                throw new IOException("android.theme.error.image");
            bg = checkedImage(folder, image);
        }
        int darkening = percent(bgJson, "darkening");
        int transparency = percent(bgJson, "transparency");
        Background background = bg == null ? null : new Background(bg, darkening, transparency);

        Path icon = null;
        if (json.has("centerIcon")) {
            String value = string(json, "centerIcon");
            if (value == null || !value.toLowerCase(Locale.ROOT).endsWith(".png"))
                throw new IOException("android.theme.error.image");
            icon = checkedImage(folder, value);
        }
        for (var entry : icons.entrySet()) {
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString())
                throw new IOException("android.theme.error.image");
            checkedImage(folder, entry.getValue().getAsString());
        }
        return new Theme(id, name, or(string(json, "author"), "Center of Neurodivergence"),
                or(string(json, "version"), "1.0"), base, folder, colors, icons, icon, background);
    }

    private static boolean validFlag(JsonElement value) {
        return value == null || (value.isJsonPrimitive()
                && value.getAsJsonPrimitive().isBoolean());
    }

    private static int percent(JsonObject json, String name) throws IOException {
        if (!json.has(name)) return 0;
        JsonElement value = json.get(name);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IOException("android.theme.error.percentage");
        int result;
        try { result = value.getAsInt(); }
        catch (RuntimeException ex) { throw new IOException("android.theme.error.percentage", ex); }
        if (result < 0 || result > 100) throw new IOException("android.theme.error.percentage");
        return result;
    }

    private static Path checkedImage(Path dir, String value) throws IOException {
        Path image = resource(dir, value);
        if (image == null || loadImage(image, 128) == null)
            throw new IOException("android.theme.error.image");
        return image;
    }

    private static Path resource(Path dir, String value) {
        if (dir == null || value == null || !value.startsWith("resources/")) return null;
        Path resources = dir.resolve("resources").normalize();
        Path image = dir.resolve(value).normalize();
        return image.startsWith(resources) && Files.isRegularFile(image) ? image : null;
    }

    private static String string(JsonObject json, String name) {
        if (json == null) return null;
        JsonElement value = json.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    private static JsonObject object(JsonObject json, String name) {
        JsonElement value = json == null ? null : json.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean safeEntry(String entry) {
        if (entry == null || entry.isBlank() || entry.startsWith("/") || entry.startsWith("\\")
                || entry.contains(":")) return false;
        for (String section : entry.split("/")) {
            if (section.equals(".") || section.equals("..") || section.isBlank()) return false;
        }
        return true;
    }

    private static IOException fail(Context context, String key) {
        return new IOException(AndroidLang.t(context, key));
    }

    private static void deleteTree(Path path) throws IOException {
        if (path == null || !Files.exists(path)) return;
        try (var walk = Files.walk(path)) {
            for (Path file : walk.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(file);
        }
    }

    /**
     * Center-cropped wallpaper, preserving transparency over the semantic surface.
     * The image is darkened before being drawn, just like desktop ThemeManager.
     */
    private static final class WallpaperDrawable extends Drawable {
        private final Bitmap image;
        private final int base;
        private final int transparency;
        private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint backgroundPaint = new Paint();

        WallpaperDrawable(Bitmap source, int base, int darkening, int transparency) {
            this.image = darken(source, darkening);
            this.base = base;
            this.transparency = transparency;
        }

        private static Bitmap darken(Bitmap source, int percentage) {
            if (percentage <= 0) return source;
            Bitmap target = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(target);
            canvas.drawBitmap(source, 0, 0, null);
            Paint black = new Paint();
            black.setColor(Color.BLACK);
            black.setAlpha(Math.round(255f * percentage / 100f));
            black.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
            canvas.drawRect(0, 0, target.getWidth(), target.getHeight(), black);
            black.setXfermode(null);
            return target;
        }

        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            backgroundPaint.setColor(base);
            canvas.drawRect(bounds, backgroundPaint);
            if (image.isRecycled() || bounds.isEmpty()) return;
            float scale = Math.max(bounds.width() / (float) image.getWidth(),
                    bounds.height() / (float) image.getHeight());
            int width = Math.max(bounds.width(), Math.round(image.getWidth() * scale));
            int height = Math.max(bounds.height(), Math.round(image.getHeight() * scale));
            int left = bounds.left + (bounds.width() - width) / 2;
            int top = bounds.top + (bounds.height() - height) / 2;
            imagePaint.setAlpha(Math.round(255f * (100 - transparency) / 100f));
            canvas.drawBitmap(image, null, new Rect(left, top, left + width, top + height), imagePaint);
        }

        @Override public void setAlpha(int alpha) { imagePaint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { imagePaint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
