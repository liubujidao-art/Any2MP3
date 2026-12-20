package com.any2mp3.converter;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal RIFF/WAVE parser shared by the tag reader and the PCM converter.
 * Handles PCM, IEEE float and WAVE_FORMAT_EXTENSIBLE (including 24/32-bit).
 */
public final class WavFile {

    public static final class Info {
        public int formatTag;
        public int channels;
        public int sampleRate;
        public int bitsPerSample;
        public int blockAlign;
        public long dataOffset;
        public long dataSize;
        public long totalFrames;
        public String compression = "PCM";
        public long id3Offset = -1;
        public long id3Size;
        public final Map<String, String> infoTags = new LinkedHashMap<>();
    }

    private WavFile() {
    }

    public static Info parse(File file) throws IOException {
        Info info = new Info();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length < 12) {
                throw new IOException("不是有效的 WAV 文件");
            }
            byte[] head = new byte[12];
            raf.readFully(head);
            if (head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F'
                    || head[8] != 'W' || head[9] != 'A' || head[10] != 'V' || head[11] != 'E') {
                throw new IOException("不是有效的 WAV 文件");
            }
            long pos = 12;
            boolean haveFmt = false;
            boolean haveData = false;
            while (pos + 8 <= length) {
                raf.seek(pos);
                byte[] h = new byte[8];
                raf.readFully(h);
                String id = new String(h, 0, 4, StandardCharsets.ISO_8859_1);
                long size = (h[4] & 0xFFL) | ((h[5] & 0xFFL) << 8)
                        | ((h[6] & 0xFFL) << 16) | ((h[7] & 0xFFL) << 24);
                long dataStart = pos + 8;
                if (size < 0 || dataStart + size > length) {
                    size = length - dataStart;
                }
                if ("fmt ".equals(id) && size >= 16) {
                    raf.seek(dataStart);
                    byte[] fmt = new byte[(int) Math.min(size, 64)];
                    raf.readFully(fmt);
                    info.formatTag = u16(fmt, 0);
                    info.channels = u16(fmt, 2);
                    info.sampleRate = (int) u32(fmt, 4);
                    info.blockAlign = u16(fmt, 12);
                    info.bitsPerSample = u16(fmt, 14);
                    if (fmt.length >= 18) {
                        info.bitsPerSample = u16(fmt, 14);
                    }
                    if (info.formatTag == 0xFFFE && fmt.length >= 40) {
                        info.formatTag = u16(fmt, 24);
                    }
                    info.compression = compressionName(info.formatTag);
                    haveFmt = true;
                } else if ("data".equals(id)) {
                    info.dataOffset = dataStart;
                    info.dataSize = size;
                    haveData = true;
                } else if ("LIST".equals(id) && size >= 4) {
                    raf.seek(dataStart);
                    byte[] listType = new byte[4];
                    raf.readFully(listType);
                    if (listType[0] == 'I' && listType[1] == 'N' && listType[2] == 'F'
                            && listType[3] == 'O') {
                        parseInfo(raf, dataStart + 4, dataStart + size, info.infoTags);
                    }
                } else if (("id3 ".equals(id) || "ID3 ".equals(id)) && size > 0) {
                    info.id3Offset = dataStart;
                    info.id3Size = size;
                }
                pos = dataStart + size;
                if ((size & 1) != 0) {
                    pos++;
                }
            }
            if (!haveFmt || !haveData || info.channels <= 0 || info.sampleRate <= 0) {
                throw new IOException("WAV 文件缺少 fmt/data 块");
            }
            if (info.blockAlign <= 0) {
                info.blockAlign = Math.max(1, info.channels * Math.max(8, info.bitsPerSample) / 8);
            }
            info.totalFrames = info.dataSize / info.blockAlign;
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

    private static void parseInfo(RandomAccessFile raf, long start, long end,
                                  Map<String, String> tags) throws IOException {
        long pos = start;
        while (pos + 8 <= end) {
            raf.seek(pos);
            byte[] h = new byte[8];
            raf.readFully(h);
            String id = new String(h, 0, 4, StandardCharsets.ISO_8859_1);
            long size = (h[4] & 0xFFL) | ((h[5] & 0xFFL) << 8)
                    | ((h[6] & 0xFFL) << 16) | ((h[7] & 0xFFL) << 24);
            long dataStart = pos + 8;
            if (size < 0 || dataStart + size > end) {
                return;
            }
            if (size > 0 && size <= 1024 * 1024) {
                byte[] value = new byte[(int) size];
                raf.seek(dataStart);
                raf.readFully(value);
                int n = 0;
                while (n < value.length && value[n] != 0) {
                    n++;
                }
                if (n > 0) {
                    tags.put(id, new String(value, 0, n, StandardCharsets.UTF_8).trim());
                }
            }
            pos = dataStart + size;
            if ((size & 1) != 0) {
                pos++;
            }
        }
    }

    public static String compressionName(int tag) {
        switch (tag) {
            case 1:
                return "PCM";
            case 3:
                return "IEEE float";
            case 6:
                return "A-law";
            case 7:
                return "µ-law";
            case 0x0055:
                return "MP3";
            case 0x2000:
                return "AC-3";
            default:
                return "format 0x" + Integer.toHexString(tag);
        }
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }
}
