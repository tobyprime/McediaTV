package top.tobyprime.mcedia_mtv.client.metadata;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Production decoding uses stb_image only; AWT/ImageIO appears here solely to
 * produce PNG/JPEG fixtures inside the headless test JVM.
 */
class MtvMediaCoverCacheTest {
    private static final Executor DIRECT = Runnable::run;

    private static byte[] encode(BufferedImage image, String format) throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }

    @Test
    void decodesPngToRgbaAndPreservesSmallDimensions() throws Exception {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x80FF0000);
        image.setRGB(2, 1, 0xFF00FF00);

        var cover = MtvMediaCoverCache.decode("https://example.test/cover.png", encode(image, "png"));

        assertEquals(MtvMediaCover.Status.RESOLVED, cover.status());
        assertEquals(3, cover.width());
        assertEquals(2, cover.height());
        assertEquals(3 * 2 * 4, cover.byteSize());
        assertEquals(0x800000FF, cover.abgrAt(0, 0));
        assertEquals(0xFF00FF00, cover.abgrAt(2, 1));
    }

    @Test
    void decodesJpegCoversWithoutImageIo() throws Exception {
        var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);

        var cover = MtvMediaCoverCache.decode("https://example.test/cover.jpg", encode(image, "jpg"));

        assertEquals(MtvMediaCover.Status.RESOLVED, cover.status());
        assertEquals(4, cover.width());
        assertEquals(4 * 4 * 4, cover.byteSize());
    }

    @Test
    void downscalesOversizedCoversToTheThumbnailLimit() throws Exception {
        var image = new BufferedImage(3000, 2000, BufferedImage.TYPE_INT_RGB);

        var cover = MtvMediaCoverCache.decode("https://example.test/cover-large.jpg", encode(image, "jpg"));

        assertEquals(MtvMediaCover.Status.RESOLVED, cover.status());
        assertEquals(MtvMediaCoverCache.MAX_DIMENSION, cover.width());
        assertEquals(256, cover.height());
        assertEquals(384 * 256 * 4, cover.byteSize());
    }

    @Test
    void boxDownscaleAveragesEachSourceBlock() {
        // 4x2 RGBA: left 2x2 block black/white checker, right 2x2 block solid red.
        byte[] pixels = new byte[4 * 2 * 4];
        setPixel(pixels, 4, 0, 0, 0, 0, 0, 255);
        setPixel(pixels, 4, 1, 0, 255, 255, 255, 255);
        setPixel(pixels, 4, 0, 1, 255, 255, 255, 255);
        setPixel(pixels, 4, 1, 1, 0, 0, 0, 255);
        for (int y = 0; y < 2; y++) for (int x = 2; x < 4; x++) setPixel(pixels, 4, x, y, 255, 0, 0, 255);

        var cover = MtvMediaCoverCache.fitWithin("u", ByteBuffer.wrap(pixels), 4, 2, 2);

        assertEquals(2, cover.width());
        assertEquals(1, cover.height());
        assertEquals(0xFF7F7F7F, cover.abgrAt(0, 0));
        assertEquals(0xFF0000FF, cover.abgrAt(1, 0));
    }

    @Test
    void rejectsNonImageAndEmptyBytes() {
        assertThrows(IllegalArgumentException.class, () -> MtvMediaCoverCache.decode("https://example.test/cover", new byte[] {1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () -> MtvMediaCoverCache.decode("https://example.test/cover", new byte[0]));
    }

    @Test
    void blankUrlFailsWithoutStartingARequest() {
        var cache = new MtvMediaCoverCache(2, DIRECT);
        var result = cache.loadAsync(" ").join();
        assertEquals(MtvMediaCover.Status.FAILED, result.status());
    }

    @Test
    void disconnectClearDropsCachedCovers() {
        var queued = new ArrayDeque<Runnable>();
        var cache = new MtvMediaCoverCache(4, queued::add);
        cache.loadAsync("ftp://example.test/a.png");
        queued.poll().run();
        assertEquals(1, cache.size());
        assertEquals(MtvMediaCover.Status.FAILED, cache.cached("ftp://example.test/a.png").status());

        cache.clear();

        assertEquals(0, cache.size());
        assertNull(cache.cached("ftp://example.test/a.png"));
    }

    private static void setPixel(byte[] pixels, int width, int x, int y, int r, int g, int b, int a) {
        int offset = (y * width + x) * 4;
        pixels[offset] = (byte) r;
        pixels[offset + 1] = (byte) g;
        pixels[offset + 2] = (byte) b;
        pixels[offset + 3] = (byte) a;
    }
}
