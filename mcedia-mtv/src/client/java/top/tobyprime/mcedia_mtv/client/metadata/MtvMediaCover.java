package top.tobyprime.mcedia_mtv.client.metadata;

/**
 * A decoded, size-bounded cover image.
 *
 * @param pixels tightly packed RGBA8 pixels ({@code width * height * 4} bytes), empty when failed
 */
public record MtvMediaCover(
        String url,
        byte[] pixels,
        int width,
        int height,
        Status status,
        String errorReason
) {
    public enum Status { RESOLVED, FAILED }

    public MtvMediaCover {
        pixels = pixels == null ? new byte[0] : pixels.clone();
    }

    @Override
    public byte[] pixels() {
        return pixels.clone();
    }

    /** Size in bytes without copying the pixel array. */
    public int byteSize() {
        return pixels.length;
    }

    /** Packed ABGR (NativeImage order) of one pixel, read without copying the array. */
    public int abgrAt(int x, int y) {
        int offset = (y * width + x) * 4;
        int r = pixels[offset] & 0xFF;
        int g = pixels[offset + 1] & 0xFF;
        int b = pixels[offset + 2] & 0xFF;
        int a = pixels[offset + 3] & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    public static MtvMediaCover failed(String url, String reason) {
        return new MtvMediaCover(url == null ? "" : url, new byte[0], 0, 0, Status.FAILED,
                reason == null || reason.isBlank() ? "cover unavailable" : reason);
    }
}
