package com.jobhub.service.upload;

/**
 * Detects the real type of an uploaded document from its bytes, ignoring the declared Content-Type and the name.
 * Returns null for anything that is not a well-formed-looking PDF, JPEG, PNG or WebP, including truncated files and
 * images above the pixel limit (decompression bombs).
 */
public final class FileSignatures {
    /** About 50 megapixels: far above any phone photo, low enough to stop decompression bombs. */
    static final long MAX_PIXELS = 50_000_000L;

    private FileSignatures() {}

    public static String detect(byte[] b) {
        if (b == null || b.length < 16) return null;
        if (startsWith(b, "%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return pdf(b) ? "application/pdf" : null;
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return jpeg(b) ? "image/jpeg" : null;
        if (startsWith(b, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A})) return png(b) ? "image/png" : null;
        if (ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP")) return webp(b) ? "image/webp" : null;
        return null;
    }

    /** A PDF ends with %%EOF; allow trailing whitespace or a few bytes after it. */
    private static boolean pdf(byte[] b) {
        int from = Math.max(0, b.length - 1024);
        String tail = new String(b, from, b.length - from, java.nio.charset.StandardCharsets.ISO_8859_1);
        return tail.contains("%%EOF");
    }

    /** JPEG: the frame header (SOFn) must declare sane dimensions. */
    private static boolean jpeg(byte[] b) {
        int i = 2;
        while (i + 9 < b.length) {
            if ((b[i] & 0xFF) != 0xFF) return false;
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xD8 || marker == 0x01 || marker >= 0xD0 && marker <= 0xD7) { i += 2; continue; }
            if (marker == 0xD9 || marker == 0xDA) return false; // image data or end before any frame header
            int length = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
            if (length < 2) return false;
            boolean frame = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (frame) {
                int height = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                int width = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                return sane(width, height);
            }
            i += 2 + length;
        }
        return false;
    }

    /** PNG: IHDR comes first and holds the dimensions. */
    private static boolean png(byte[] b) {
        if (b.length < 24 || !ascii(b, 12, "IHDR")) return false;
        return sane(int32(b, 16), int32(b, 20));
    }

    /** WebP: the RIFF size must fit the file, and VP8/VP8L/VP8X must follow. */
    private static boolean webp(byte[] b) {
        long riff = (b[4] & 0xFFL) | (b[5] & 0xFFL) << 8 | (b[6] & 0xFFL) << 16 | (b[7] & 0xFFL) << 24;
        if (riff + 8 > b.length + 1L || riff < 4) return false;
        return b.length >= 16 && (ascii(b, 12, "VP8 ") || ascii(b, 12, "VP8L") || ascii(b, 12, "VP8X"));
    }

    private static boolean sane(long width, long height) {
        return width > 0 && height > 0 && width * height <= MAX_PIXELS;
    }

    private static int int32(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
    }

    private static boolean startsWith(byte[] b, byte[] prefix) {
        if (b.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (b[i] != prefix[i]) return false;
        return true;
    }

    private static boolean ascii(byte[] b, int at, String text) {
        if (b.length < at + text.length()) return false;
        for (int i = 0; i < text.length(); i++) if (b[at + i] != (byte) text.charAt(i)) return false;
        return true;
    }
}
