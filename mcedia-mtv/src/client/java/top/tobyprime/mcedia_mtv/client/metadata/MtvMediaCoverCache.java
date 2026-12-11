package top.tobyprime.mcedia_mtv.client.metadata;

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded, client-only Cover downloader. It never sends cover bytes or metadata to the server. */
public final class MtvMediaCoverCache {
    private static final Logger LOGGER = LoggerFactory.getLogger(MtvMediaCoverCache.class);
    private static final int DEFAULT_CAPACITY = 64;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    /** Covers are drawn on small world-UI quads and a 64px GUI preview, so 384px is
     *  plenty and keeps both the cached pixels and the uploaded texture small. */
    static final int MAX_DIMENSION = 384;
    /** Rejects decompression bombs before stb allocates the full-size pixel buffer. */
    private static final long MAX_SOURCE_PIXELS = 24L * 1024L * 1024L;
    private static final int MAX_CONCURRENT = 2;
    private static final Executor DEFAULT_EXECUTOR = Executors.newFixedThreadPool(MAX_CONCURRENT, runnable -> {
        var thread = new Thread(runnable, "mtv-cover-loader");
        thread.setDaemon(true);
        return thread;
    });
    private static final MtvMediaCoverCache INSTANCE = new MtvMediaCoverCache(DEFAULT_CAPACITY, DEFAULT_EXECUTOR);

    private final int capacity;
    private final Executor executor;
    private final Object lock = new Object();
    private final LinkedHashMap<String, MtvMediaCover> entries = new LinkedHashMap<>(16, .75F, true);
    private final Map<String, CompletableFuture<MtvMediaCover>> inFlight = new LinkedHashMap<>();

    public MtvMediaCoverCache(int capacity, Executor executor) {
        if (capacity <= 0) throw new IllegalArgumentException("cover cache capacity must be positive");
        this.capacity = capacity;
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    public static MtvMediaCoverCache getInstance() {
        return INSTANCE;
    }

    public CompletableFuture<MtvMediaCover> loadAsync(String rawUrl) {
        String url = normalize(rawUrl);
        if (url.isBlank()) return CompletableFuture.completedFuture(MtvMediaCover.failed(url, "cover URL is blank"));
        synchronized (lock) {
            var cached = entries.get(url);
            if (cached != null) return CompletableFuture.completedFuture(cached);
            var pending = inFlight.get(url);
            if (pending != null) return pending;
            // The fixed-size executor already queues excess work; do NOT reject here.
            // A rejected cover would never be retried (metadata resolution caches the
            // result), leaving the world UI permanently without that thumbnail.
            var future = new CompletableFuture<MtvMediaCover>();
            inFlight.put(url, future);
            executor.execute(() -> {
                MtvMediaCover result;
                try { result = download(url); }
                catch (Exception | LinkageError e) { result = MtvMediaCover.failed(url, message(e)); }
                if (result.status() == MtvMediaCover.Status.RESOLVED) {
                    LOGGER.debug("MTV cover downloaded: url={}, bytes={}, size={}x{}",
                            url, result.byteSize(), result.width(), result.height());
                } else {
                    LOGGER.info("MTV cover download failed: url={}, reason={}", url, result.errorReason());
                }
                synchronized (lock) {
                    // Identity remove: after clear() a newer request for the same URL may own the slot.
                    inFlight.remove(url, future);
                    entries.put(url, result);
                    while (entries.size() > capacity) entries.remove(entries.keySet().iterator().next());
                }
                future.complete(result);
            });
            return future;
        }
    }

    public MtvMediaCover cached(String rawUrl) {
        String url = normalize(rawUrl);
        synchronized (lock) { return entries.get(url); }
    }

    public String statusLabel(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return "fallback";
        MtvMediaCover cover = cached(rawUrl);
        if (cover == null) return "loading";
        return cover.status() == MtvMediaCover.Status.RESOLVED ? "loaded" : "fallback";
    }

    /** Drops every cached cover; downloads still running complete into the fresh cache. */
    public void clear() {
        synchronized (lock) { entries.clear(); inFlight.clear(); }
    }

    public int size() {
        synchronized (lock) { return entries.size(); }
    }

    /**
     * Decodes PNG/JPEG/GIF/BMP bytes with LWJGL's stb_image (bundled with Minecraft) and
     * box-downsamples to {@link #MAX_DIMENSION}. Deliberately avoids {@code javax.imageio}
     * and {@code java.awt}: initialising AWT next to GLFW crashes or hangs on macOS.
     */
    static MtvMediaCover decode(String url, byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("cover is empty");
        }
        ByteBuffer input = MemoryUtil.memAlloc(encoded.length);
        try {
            input.put(encoded).flip();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var width = stack.mallocInt(1);
                var height = stack.mallocInt(1);
                var channels = stack.mallocInt(1);
                if (!STBImage.stbi_info_from_memory(input, width, height, channels)) {
                    throw new IllegalArgumentException("cover is not a supported image: " + STBImage.stbi_failure_reason());
                }
                int sourceWidth = width.get(0);
                int sourceHeight = height.get(0);
                if (sourceWidth <= 0 || sourceHeight <= 0) {
                    throw new IllegalArgumentException("cover dimensions are invalid");
                }
                if ((long) sourceWidth * sourceHeight > MAX_SOURCE_PIXELS) {
                    throw new IllegalArgumentException("cover dimensions exceed limit: " + sourceWidth + "x" + sourceHeight);
                }
                ByteBuffer pixels = STBImage.stbi_load_from_memory(input, width, height, channels, 4);
                if (pixels == null) {
                    throw new IllegalArgumentException("cover could not be decoded: " + STBImage.stbi_failure_reason());
                }
                try {
                    return fitWithin(url, pixels, width.get(0), height.get(0), MAX_DIMENSION);
                } finally {
                    STBImage.stbi_image_free(pixels);
                }
            }
        } finally {
            MemoryUtil.memFree(input);
        }
    }

    /** Area-average (box) downscale of tightly packed RGBA8 pixels so neither side exceeds {@code maxDimension}. */
    static MtvMediaCover fitWithin(String url, ByteBuffer rgba, int width, int height, int maxDimension) {
        if ((long) width * height * 4L > rgba.remaining()) {
            throw new IllegalArgumentException("pixel buffer is smaller than " + width + "x" + height);
        }
        int base = rgba.position();
        if (width <= maxDimension && height <= maxDimension) {
            byte[] copy = new byte[width * height * 4];
            rgba.get(base, copy);
            return new MtvMediaCover(url, copy, width, height, MtvMediaCover.Status.RESOLVED, "");
        }
        double scale = (double) maxDimension / Math.max(width, height);
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        byte[] out = new byte[targetWidth * targetHeight * 4];
        for (int ty = 0; ty < targetHeight; ty++) {
            int y0 = (int) ((long) ty * height / targetHeight);
            int y1 = Math.max(y0 + 1, (int) ((long) (ty + 1) * height / targetHeight));
            for (int tx = 0; tx < targetWidth; tx++) {
                int x0 = (int) ((long) tx * width / targetWidth);
                int x1 = Math.max(x0 + 1, (int) ((long) (tx + 1) * width / targetWidth));
                long r = 0, g = 0, b = 0, a = 0;
                for (int y = y0; y < y1; y++) {
                    int row = base + (y * width + x0) * 4;
                    for (int x = x0; x < x1; x++, row += 4) {
                        r += rgba.get(row) & 0xFF;
                        g += rgba.get(row + 1) & 0xFF;
                        b += rgba.get(row + 2) & 0xFF;
                        a += rgba.get(row + 3) & 0xFF;
                    }
                }
                long count = (long) (y1 - y0) * (x1 - x0);
                int offset = (ty * targetWidth + tx) * 4;
                out[offset] = (byte) (r / count);
                out[offset + 1] = (byte) (g / count);
                out[offset + 2] = (byte) (b / count);
                out[offset + 3] = (byte) (a / count);
            }
        }
        return new MtvMediaCover(url, out, targetWidth, targetHeight, MtvMediaCover.Status.RESOLVED, "");
    }

    private static MtvMediaCover download(String url) throws Exception {
        URI uri = URI.create(url);
        if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("cover scheme is unsupported");
        }
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(3_000);
        connection.setReadTimeout(5_000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", "Mozilla/5.0");
        connection.setRequestProperty("Accept", "image/*");
        try {
            if (connection.getResponseCode() < 200 || connection.getResponseCode() >= 300) {
                throw new IllegalArgumentException("cover HTTP status " + connection.getResponseCode());
            }
            long length = connection.getContentLengthLong();
            if (length > MAX_BYTES) throw new IllegalArgumentException("cover response exceeds byte limit");
            try (InputStream input = connection.getInputStream(); var output = new ByteArrayOutputStream((int) Math.max(0, Math.min(MAX_BYTES, length)))) {
                byte[] buffer = new byte[8192];
                int total = 0, read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_BYTES) throw new IllegalArgumentException("cover response exceeds byte limit");
                    output.write(buffer, 0, read);
                }
                return decode(url, output.toByteArray());
            }
        } finally { connection.disconnect(); }
    }

    private static String normalize(String rawUrl) { return rawUrl == null ? "" : rawUrl.trim(); }
    private static String message(Throwable error) { return error.getMessage() == null || error.getMessage().isBlank() ? error.getClass().getSimpleName() : error.getMessage(); }
}
