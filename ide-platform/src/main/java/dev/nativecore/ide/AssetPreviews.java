package dev.nativecore.ide;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.markup.*;
import com.intellij.util.SVGLoader;
import com.intellij.util.ui.JBUI;
import org.jetbrains.skia.Codec;
import org.jetbrains.skia.Data;
import org.jetbrains.skia.EncodedImageFormat;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.swing.*;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** One bounded set of thumbnails per open JSX editor. Only line placement runs on the EDT. */
final class AssetPreviews {
    private static final Pattern REQUIRE = Pattern.compile(
        "(?i)(?<![\\w$.])require\\s*\\(\\s*(['\"])(\\.\\.?/[^'\"\\r\\n]{1,512}\\.(?:png|jpe?g|webp|svg))\\1\\s*\\)");
    private final Editor editor;
    private final Path root, parent;
    private final List<RangeHighlighter> markers = new ArrayList<>();
    private volatile int generation;
    private volatile Map<Path, Thumbnail> cache = Map.of();

    AssetPreviews(Editor editor, Path file, Path root) {
        this.editor = editor;
        this.root = root;
        this.parent = file.getParent();
    }

    void clear() {
        generation++;
        markers.forEach(RangeHighlighter::dispose);
        markers.clear();
    }

    void refresh() {
        clear();
        var document = editor.getDocument();
        if (document.getTextLength() > 250_000) return;
        var text = document.getImmutableCharSequence();
        long stamp = document.getModificationStamp();
        int ticket = generation;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            var matches = REQUIRE.matcher(text);
            var icons = new LinkedHashMap<Integer, Thumbnail>();
            var next = new HashMap<Path, Thumbnail>();
            var previous = cache;
            for (int i = 0; i < 64 && matches.find(); i++) {
                if (ticket != generation) return;
                try {
                    var path = parent.resolve(matches.group(2)).normalize();
                    if (!path.startsWith(root) || !Files.isRegularFile(path) || !path.toRealPath().startsWith(root.toRealPath())) continue;
                    var info = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class);
                    long modified = info.lastModifiedTime().toMillis();
                    var thumb = next.getOrDefault(path, previous.get(path));
                    if (thumb == null || thumb.modified != modified || thumb.size != info.size()) {
                        thumb = decode(path, info.size(), modified);
                    }
                    next.put(path, thumb);
                    icons.put(matches.start(), thumb);
                } catch (IOException | IllegalArgumentException | SecurityException | LinkageError ignored) {
                    // A missing, malformed or unsupported asset should not affect editing.
                }
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                if (editor.isDisposed() || ticket != generation || stamp != document.getModificationStamp()) return;
                cache = next;
                icons.forEach((offset, thumb) -> {
                    var marker = editor.getMarkupModel().addLineHighlighter(document.getLineNumber(offset),
                        HighlighterLayer.ADDITIONAL_SYNTAX, null);
                    marker.setGutterIconRenderer(thumb);
                    markers.add(marker);
                });
            });
        });
    }

    static Thumbnail decode(Path path, long size, long modified) throws IOException {
        if (size < 1 || size > 16 * 1024 * 1024) throw new IOException("Asset too large");
        int side = JBUI.scale(16);
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        int width, height;
        Image image;
        if (name.endsWith(".svg")) {
            if (size > 1_048_576) throw new IOException("SVG too large");
            var bytes = Files.readAllBytes(path);
            var svg = ConvertSvgAction.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            String[] box = svg.getAttributeValue("viewBox", "").trim().split("[,\\s]+");
            width = dimension(svg.getAttributeValue("width"), box.length == 4 ? box[2] : "16");
            height = dimension(svg.getAttributeValue("height"), box.length == 4 ? box[3] : "16");
            image = SVGLoader.load(null, new ByteArrayInputStream(bytes),
                com.intellij.ui.scale.ScaleContext.create(), side, side);
        } else if (name.endsWith(".webp")) {
            byte[] bytes = Files.readAllBytes(path);
            try (var data = Data.Companion.makeFromBytes(bytes, 0, bytes.length);
                 var codec = Codec.Companion.makeFromData(data)) {
                width = codec.getWidth();
                height = codec.getHeight();
                if ((long)width * height > 8_000_000) throw new IOException("WebP too large");
                try (var decoded = org.jetbrains.skia.Image.Companion.makeFromEncoded(bytes);
                     var surface = org.jetbrains.skia.Surface.Companion.makeRasterN32Premul(side, side)) {
                    surface.getCanvas().drawImageRect(decoded, org.jetbrains.skia.Rect.makeWH(side, side));
                    try (var snapshot = surface.makeImageSnapshot();
                         var png = snapshot.encodeToData(EncodedImageFormat.PNG, 100)) {
                        if (png == null) throw new IOException("Invalid WebP");
                        image = ImageIO.read(new ByteArrayInputStream(png.getBytes()));
                    }
                }
            }
        } else {
            try (var input = new MemoryCacheImageInputStream(Files.newInputStream(path))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException("Unsupported image");
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    width = reader.getWidth(0);
                    height = reader.getHeight(0);
                    var params = reader.getDefaultReadParam();
                    int step = Math.max(1, Math.max(width, height) / (side * 2));
                    params.setSourceSubsampling(step, step, 0, 0);
                    image = reader.read(0, params);
                } finally { reader.dispose(); }
            }
        }
        var icon = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        double scale = (double)side / Math.max(width, height);
        int w = Math.max(1, (int)Math.round(width * scale)), h = Math.max(1, (int)Math.round(height * scale));
        var g = icon.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, (side-w)/2, (side-h)/2, w, h, null);
        } finally { g.dispose(); }
        return new Thumbnail(icon, width + " × " + height + " px · " + size + " bytes", size, modified);
    }

    private static int dimension(String value, String fallback) {
        float n = Float.parseFloat(value == null || value.endsWith("%") ? fallback : value.replace("px", ""));
        if (!(n > 0 && n <= 65536)) throw new IllegalArgumentException("Invalid SVG dimension");
        return Math.max(1, Math.round(n));
    }

    static final class Thumbnail extends GutterIconRenderer {
        private final Icon icon;
        private final String tooltip;
        private final long size, modified;
        Thumbnail(BufferedImage image, String tooltip, long size, long modified) {
            icon = new ImageIcon(image);
            this.tooltip = tooltip;
            this.size = size;
            this.modified = modified;
        }
        @Override public Icon getIcon() { return icon; }
        @Override public String getTooltipText() { return tooltip; }
        @Override public int hashCode() { return System.identityHashCode(this); }
        @Override public boolean equals(Object obj) { return obj == this; }
    }
}
