package com.any2mp3.converter;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal AIFF/AIFC parser. Supports big-endian PCM, "sowt" little-endian PCM
 * and 32/64-bit IEEE float AIFC, which covers files produced by common DAWs and
 * ffmpeg.
 */
public final class AiffFile {

    public static final class Info {
        public int channels;
        public int sampleRate;
        public int bitsPerSample;
        public long numFrames;
        public long dataOffset;
        public long dataSize;
        public boolean littleEndian;
        public boolean floatSamples;
        public String compression = "NONE";
        public long id3Offset = -1;
        public long id3Size;
        public final Map<String, String> textTags = new LinkedHashMap<>();
    }

    private AiffFile() {
    }

    public static Info parse(File file) throws IOException {
        Info info = new Info();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length < 12) {
                throw new IOException("不是有效的 AIFF 文件");
            }
            byte[] head = new byte[12];
            raf.readFully(head);
            if (head[0] != 'F' || head[1] != 'O' || head[2] != 'R' || head[3] != 'M') {
                throw new IOException("不是有效的 AIFF 文件");
            }
            boolean aifc = head[8] == 'A' && head[9] == 'I' && head[10] == 'F' && head[11] == 'C';
            if (!aifc && !(head[8] == 'A' && head[9] == 'I' && head[10] == 'F' && head[11] == 'F')) {
                throw new IOException("不是有效的 AIFF 文件");
            }
            long pos = 12;
            boolean haveComm = false;
            boolean haveSsnd = false;
            while (pos + 8 <= length) {
                raf.seek(pos);
                byte[] h = new byte[8];
                raf.readFully(h);
                String id = new String(h, 0, 4, StandardCharsets.ISO_8859_1);
                long size = be32(h, 4);
                long dataStart = pos + 8;
                if (size < 0 || dataStart + size > length) {
                    size = length - dataStart;
                }
                if ("COMM".equals(id) && size >= 18) {
                    raf.seek(dataStart);
                    byte[] comm = new byte[(int) Math.min(size, 64)];
                    raf.readFully(comm);
                    info.channels = be16(comm, 0);
                    info.numFrames = be32(comm, 2);
                    info.bitsPerSample = be16(comm, 6);
                    info.sampleRate = (int) Math.round(readExtended(comm, 8));
                    info.compression = "NONE";
                    if (aifc && comm.length >= 22) {
                        info.compression = new String(comm, 18, 4, StandardCharsets.ISO_8859_1).trim();
                        String type = info.compression.toUpperCase();
                        if ("SOWT".equals(type)) {
                            info.littleEndian = true;
                        } else if ("FL32".equals(type) || "FL64".equals(type)) {
                            info.floatSamples = true;
                        }
                    }
                    haveComm = true;
                } else if ("SSND".equals(id) && size >= 8) {
                    raf.seek(dataStart);
                    byte[] ssnd = new byte[8];
                    raf.readFully(ssnd);
                    long offset = be32(ssnd, 0);
                    info.dataOffset = dataStart + 8 + offset;
                    info.dataSize = Math.max(0, size - 8 - offset);
                    haveSsnd = true;
                } else if (("NAME".equals(id) || "AUTH".equals(id) || "ANNO".equals(id)
                        || "(c) ".equals(id)) && size > 0 && size <= 1024 * 1024) {
                    byte[] value = new byte[(int) size];
                    raf.seek(dataStart);
                    raf.readFully(value);
                    int n = 0;
                    while (n < value.length && value[n] != 0) {
                        n++;
                    }
                    if (n > 0) {
                        info.textTags.put(id, new String(value, 0, n, StandardCharsets.UTF_8).trim());
                    }
                } else if ("id3 ".equals(id) && size > 0) {
                    info.id3Offset = dataStart;
                    info.id3Size = size;
                }
                pos = dataStart + size;
                if ((size & 1) != 0) {
                    pos++;
                }
            }
            if (!haveComm || !haveSsnd || info.channels <= 0 || info.sampleRate <= 0) {
                throw new IOException("AIFF 文件缺少 COMM/SSND 块");
            }
            if (info.bitsPerSample <= 0) {
                info.bitsPerSample = 16;
            }
            return info;
        }
    }

    public static byte[] readId3(File file, Info info) throws IOException {
        if (info.id3Offset < 0 || info.id3Size <= 0 || info.id3Size > 64L * 1024 * 1024) {
            return null;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(info.id3Offset);
            byte[] data = new byte[(int) info.id3Size];
            raf.readFully(data);
            return data;
        }
    }

    /** Decodes an 80-bit IEEE 754 extended float (AIFF sample rate). */
    static double readExtended(byte[] b, int off) {
        int sign = (b[off] & 0x80) == 0 ? 1 : -1;
        int exponent = ((b[off] & 0x7F) << 8) | (b[off + 1] & 0xFF);
        long mantissa = 0;
        for (int i = 0; i < 8; i++) {
            mantissa = (mantissa << 8) | (b[off + 2 + i] & 0xFFL);
        }
        if (exponent == 0 && mantissa == 0) {
            return 0;
        }
        // The 64-bit mantissa is unsigned; shift once to keep the sign bit out
        // of the signed long, then compensate by doubling.
        return sign * (mantissa >>> 1) * 2.0 * Math.pow(2.0, exponent - 16383 - 63);
    }

    private static int be16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long be32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}
