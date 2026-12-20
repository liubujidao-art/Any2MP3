package com.any2mp3.metadata;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Writes a self-contained ID3v2.3 tag (text + APIC cover + USLT lyrics) in front
 * of a raw MP3 stream. ID3v2.3 is used because it is read by essentially every
 * Android player, car head unit and desktop tagger.
 */
public final class Id3v23Writer {

    private static final int PADDING = 1024;
    private static final int MAX_FRAME_SIZE = 0x0FFFFFFF;

    private Id3v23Writer() {
    }

    public static void write(File rawMp3, File output, AudioMetadata meta, String fallbackTitle)
            throws IOException {
        byte[] tag = buildTag(meta, fallbackTitle);
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(rawMp3), 128 * 1024);
             BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(output), 128 * 1024)) {
            out.write(tag);
            byte[] buffer = new byte[128 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
        }
    }

    public static byte[] buildTag(AudioMetadata meta, String fallbackTitle) {
        ByteArrayOutputStream frames = new ByteArrayOutputStream(64 * 1024);

        String title = clean(meta.title);
        if (title == null) {
            title = clean(fallbackTitle);
        }
        addText(frames, "TIT2", title);
        addText(frames, "TPE1", clean(meta.artist));
        addText(frames, "TALB", clean(meta.album));
        addText(frames, "TPE2", clean(meta.albumArtist));
        addText(frames, "TCOM", clean(meta.composer));
        addText(frames, "TCON", clean(meta.genre));
        addText(frames, "TIT1", clean(meta.grouping));
        addText(frames, "TSSE", "Any2MP3 / LAME 3.98.4");

        String year = extractYear(meta.year);
        if (year != null) {
            addText(frames, "TYER", year);
        }
        if (meta.track > 0) {
            addText(frames, "TRCK", meta.trackTotal > 0
                    ? meta.track + "/" + meta.trackTotal : String.valueOf(meta.track));
        }
        if (meta.disc > 0) {
            addText(frames, "TPOS", meta.discTotal > 0
                    ? meta.disc + "/" + meta.discTotal : String.valueOf(meta.disc));
        }
        if (meta.bpm > 0) {
            addText(frames, "TBPM", String.valueOf(meta.bpm));
        }
        if (meta.compilation) {
            addText(frames, "TCMP", "1");
        }
        String comment = clean(meta.comment);
        if (comment != null) {
            addComment(frames, comment);
        }
        String lyrics = normalizeLyrics(meta.lyrics);
        if (lyrics != null) {
            addLyrics(frames, lyrics);
        }
        if (meta.hasCover()) {
            addCover(frames, meta.cover, meta.coverMime);
        }

        int frameBytes = frames.size();
        int tagSize = frameBytes + PADDING;
        if (tagSize > MAX_FRAME_SIZE) {
            tagSize = frameBytes;
            if (tagSize > MAX_FRAME_SIZE) {
                throw new IllegalArgumentException("metadata too large for ID3v2.3");
            }
        }

        ByteArrayOutputStream tag = new ByteArrayOutputStream(10 + tagSize);
        tag.write('I');
        tag.write('D');
        tag.write('3');
        tag.write(3); // version 2.3
        tag.write(0); // revision
        tag.write(0); // flags: no unsynchronisation, no extended header
        writeSyncSafe(tag, tagSize);

        byte[] frameData = frames.toByteArray();
        tag.write(frameData, 0, frameData.length);
        for (int i = frameData.length; i < tagSize; i++) {
            tag.write(0);
        }
        return tag.toByteArray();
    }

    private static void addText(ByteArrayOutputStream out, String id, String value) {
        if (value == null || value.length() == 0) {
            return;
        }
        byte[] utf16 = utf16LeWithBom(value);
        ByteArrayOutputStream body = new ByteArrayOutputStream(1 + utf16.length);
        body.write(1); // UTF-16 with BOM
        body.write(utf16, 0, utf16.length);
        addFrame(out, id, body.toByteArray());
    }

    private static void addComment(ByteArrayOutputStream out, String value) {
        byte[] text = utf16LeWithBom(value);
        byte[] descriptor = utf16LeWithBom("");
        ByteArrayOutputStream body = new ByteArrayOutputStream(8 + descriptor.length + text.length);
        body.write(1);
        body.write('u');
        body.write('n');
        body.write('d');
        body.write(descriptor, 0, descriptor.length);
        body.write(0);
        body.write(0);
        body.write(text, 0, text.length);
        addFrame(out, "COMM", body.toByteArray());
    }

    private static void addLyrics(ByteArrayOutputStream out, String value) {
        byte[] text = utf16LeWithBom(value);
        byte[] descriptor = utf16LeWithBom("");
        ByteArrayOutputStream body = new ByteArrayOutputStream(8 + descriptor.length + text.length);
        body.write(1);
        body.write('u');
        body.write('n');
        body.write('d');
        body.write(descriptor, 0, descriptor.length);
        body.write(0);
        body.write(0);
        body.write(text, 0, text.length);
        addFrame(out, "USLT", body.toByteArray());
    }

    private static void addCover(ByteArrayOutputStream out, byte[] image, String mime) {
        String type = mime;
        if (type == null || type.length() == 0) {
            type = guessMime(image);
        }
        byte[] mimeBytes = type.getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream body = new ByteArrayOutputStream(32 + image.length);
        body.write(0); // ISO-8859-1 description
        body.write(mimeBytes, 0, mimeBytes.length);
        body.write(0); // MIME terminator
        body.write(3); // front cover
        body.write(0); // empty description
        body.write(image, 0, image.length);
        addFrame(out, "APIC", body.toByteArray());
    }

    private static String guessMime(byte[] image) {
        if (image.length >= 3 && (image[0] & 0xFF) == 0xFF && (image[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (image.length >= 8 && (image[0] & 0xFF) == 0x89 && image[1] == 'P' && image[2] == 'N' && image[3] == 'G') {
            return "image/png";
        }
        return "image/jpeg";
    }

    private static void addFrame(ByteArrayOutputStream out, String id, byte[] body) {
        if (body.length > MAX_FRAME_SIZE) {
            throw new IllegalArgumentException("ID3 frame too large: " + id);
        }
        byte[] idBytes = id.getBytes(StandardCharsets.ISO_8859_1);
        out.write(idBytes, 0, 4);
        out.write((body.length >>> 24) & 0xFF);
        out.write((body.length >>> 16) & 0xFF);
        out.write((body.length >>> 8) & 0xFF);
        out.write(body.length & 0xFF);
        out.write(0); // status flags
        out.write(0); // format flags
        out.write(body, 0, body.length);
    }

    private static byte[] utf16LeWithBom(String s) {
        byte[] raw = s.getBytes(StandardCharsets.UTF_16LE);
        byte[] out = new byte[raw.length + 2];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xFE;
        System.arraycopy(raw, 0, out, 2, raw.length);
        return out;
    }

    private static void writeSyncSafe(ByteArrayOutputStream out, int value) {
        out.write((value >>> 21) & 0x7F);
        out.write((value >>> 14) & 0x7F);
        out.write((value >>> 7) & 0x7F);
        out.write(value & 0x7F);
    }

    private static String clean(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() == 0 ? null : t;
    }

    private static String normalizeLyrics(String s) {
        if (s == null) {
            return null;
        }
        String t = s.replace("\r\n", "\n").replace('\r', '\n').trim();
        return t.length() == 0 ? null : t;
    }

    private static String extractYear(String s) {
        if (s == null) {
            return null;
        }
        for (int i = 0; i + 4 <= s.length(); i++) {
            char a = s.charAt(i);
            char b = s.charAt(i + 1);
            char c = s.charAt(i + 2);
            char d = s.charAt(i + 3);
            if (a >= '1' && a <= '9' && b >= '0' && b <= '9'
                    && c >= '0' && c <= '9' && d >= '0' && d <= '9') {
                return s.substring(i, i + 4);
            }
        }
        return null;
    }
}
