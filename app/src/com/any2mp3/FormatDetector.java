package com.any2mp3;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Locale;

/**
 * Sniffs the container from magic bytes instead of trusting the file extension.
 * This matters for NCM files (often named with a music title only) and for FLAC
 * files that carry a leading ID3v2 tag.
 */
public final class FormatDetector {

    public static final String FLAC = "flac";
    public static final String WAV = "wav";
    public static final String NCM = "ncm";
    public static final String MP4 = "m4a";
    public static final String OGG = "ogg";
    public static final String MP3 = "mp3";
    public static final String AMR = "amr";
    public static final String AAC = "aac";
    public static final String AIFF = "aiff";
    public static final String WMA = "wma";
    public static final String UNKNOWN = "unknown";

    private FormatDetector() {
    }

    public static String detect(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length < 4) {
                return extensionFormat(file.getName());
            }
            byte[] b = new byte[16];
            int n = raf.read(b);
            if (n < 4) {
                return extensionFormat(file.getName());
            }

            if (startsWith(b, n, 'C', 'T', 'E', 'N', 'F', 'D', 'A', 'M')) {
                return NCM;
            }
            if (startsWith(b, n, 'f', 'L', 'a', 'C')) {
                return FLAC;
            }
            if (startsWith(b, n, 'O', 'g', 'g', 'S')) {
                return OGG;
            }
            if (startsWith(b, n, 'R', 'I', 'F', 'F') && n >= 12
                    && b[8] == 'W' && b[9] == 'A' && b[10] == 'V' && b[11] == 'E') {
                return WAV;
            }
            if (n >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
                return MP4;
            }
            if (startsWith(b, n, 'F', 'O', 'R', 'M') && n >= 12
                    && ((b[8] == 'A' && b[9] == 'I' && b[10] == 'F' && b[11] == 'F')
                    || (b[8] == 'A' && b[9] == 'I' && b[10] == 'F' && b[11] == 'C'))) {
                return AIFF;
            }
            if (startsWith(b, n, '#', '!', 'A', 'M', 'R')) {
                return AMR;
            }
            if (startsWith(b, n, 0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11)) {
                return WMA;
            }
            if (b[0] == 'I' && b[1] == 'D' && b[2] == '3' && n >= 10) {
                long tagSize = ((long) (b[6] & 0x7F) << 21)
                        | ((long) (b[7] & 0x7F) << 14)
                        | ((long) (b[8] & 0x7F) << 7)
                        | (b[9] & 0x7F);
                long audioStart = 10 + tagSize;
                if ((b[5] & 0x10) != 0) {
                    audioStart += 10;
                }
                if (audioStart + 4 <= length) {
                    raf.seek(audioStart);
                    byte[] h = new byte[4];
                    if (raf.read(h) == 4 && h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') {
                        return FLAC;
                    }
                }
                return MP3;
            }
            if (n >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) {
                return extensionFormat(file.getName());
            }
            return extensionFormat(file.getName());
        }
    }

    public static String extensionFormat(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot + 1) : "";
        switch (ext) {
            case "mp3":
            case "mp2":
                return MP3;
            case "flac":
                return FLAC;
            case "wav":
            case "wave":
                return WAV;
            case "ncm":
                return NCM;
            case "m4a":
            case "m4b":
            case "mp4":
            case "m4r":
                return MP4;
            case "aac":
                return AAC;
            case "ogg":
            case "oga":
            case "opus":
                return OGG;
            case "amr":
                return AMR;
            case "aif":
            case "aiff":
            case "aifc":
                return AIFF;
            case "wma":
                return WMA;
            default:
                return UNKNOWN;
        }
    }

    public static boolean looksSupported(String name) {
        String format = extensionFormat(name);
        if (!UNKNOWN.equals(format)) {
            return true;
        }
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".3gp") || lower.endsWith(".3gpp")
                || lower.endsWith(".mka") || lower.endsWith(".mkv");
    }

    private static boolean startsWith(byte[] b, int n, int... values) {
        if (n < values.length) {
            return false;
        }
        for (int i = 0; i < values.length; i++) {
            if ((b[i] & 0xFF) != (values[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }
}
