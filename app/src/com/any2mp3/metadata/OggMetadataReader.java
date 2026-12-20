package com.any2mp3.metadata;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Reads Vorbis comments and embedded pictures from Ogg containers (Vorbis,
 * Opus and Ogg FLAC). Ogg pages are reassembled into packets so comment headers
 * that span several pages (common when a cover is embedded) are handled.
 */
public final class OggMetadataReader {

    private static final int MAX_PAGE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_PACKET_BYTES = 48 * 1024 * 1024;
    private static final int MAX_COVER_BYTES = 24 * 1024 * 1024;
    private static final int MAX_PAGES = 4096;

    private final AudioMetadata metadata = new AudioMetadata();
    private final ByteArrayOutputStream packet = new ByteArrayOutputStream();
    private boolean oggFlac;
    private boolean commentSeen;
    private boolean done;
    private int coverType = -1;

    private OggMetadataReader() {
    }

    public static AudioMetadata read(File file) throws IOException {
        OggMetadataReader reader = new OggMetadataReader();
        reader.parse(file);
        return reader.metadata;
    }

    private void parse(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            byte[] header = new byte[27];
            int pages = 0;
            while (raf.getFilePointer() + 27 <= length && pages++ < MAX_PAGES && !done) {
                raf.readFully(header);
                if (header[0] != 'O' || header[1] != 'g' || header[2] != 'g' || header[3] != 'S') {
                    break;
                }
                int segments = header[26] & 0xFF;
                if (segments <= 0) {
                    continue;
                }
                byte[] table = new byte[segments];
                raf.readFully(table);
                int bodyLength = 0;
                for (byte b : table) {
                    bodyLength += b & 0xFF;
                }
                if (bodyLength < 0 || bodyLength > MAX_PAGE_BYTES
                        || raf.getFilePointer() + bodyLength > length) {
                    break;
                }
                byte[] body = new byte[bodyLength];
                raf.readFully(body);
                int offset = 0;
                for (byte b : table) {
                    int size = b & 0xFF;
                    if (packet.size() + size > MAX_PACKET_BYTES) {
                        packet.reset();
                        offset += size;
                        continue;
                    }
                    packet.write(body, offset, size);
                    offset += size;
                    if (size < 255) {
                        byte[] complete = packet.toByteArray();
                        packet.reset();
                        handlePacket(complete);
                        if (done) {
                            break;
                        }
                    }
                }
            }
        }
    }

    private void handlePacket(byte[] data) {
        if (data.length < 4) {
            return;
        }
        if ((data[0] & 0xFF) == 0x7F && data[1] == 'F' && data[2] == 'L'
                && data[3] == 'A' && data.length >= 9) {
            oggFlac = true;
            return;
        }
        if (oggFlac) {
            int type = data[0] & 0x7F;
            int size = ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
            if (size > 0 && 4 + size <= data.length) {
                if (type == 0) {
                    readStreamInfo(data, 4, size);
                } else if (type == 4) {
                    parseVorbisComment(data, 4, 4 + size);
                } else if (type == 6) {
                    parsePicture(data, 4, size);
                }
            }
            if ((data[0] & 0x80) != 0) {
                done = true;
            }
            return;
        }
        if (data.length >= 7 && data[0] == 1 && data[1] == 'v' && data[2] == 'o'
                && data[3] == 'r' && data[4] == 'b' && data[5] == 'i' && data[6] == 's') {
            readVorbisId(data);
            return;
        }
        if (data.length >= 7 && data[0] == 3 && data[1] == 'v' && data[2] == 'o'
                && data[3] == 'r' && data[4] == 'b' && data[5] == 'i' && data[6] == 's') {
            parseVorbisComment(data, 7, data.length);
            commentSeen = true;
            done = true;
            return;
        }
        if (data.length >= 8 && data[0] == 'O' && data[1] == 'p' && data[2] == 'u'
                && data[3] == 's' && data[4] == 'H' && data[5] == 'e' && data[6] == 'a'
                && data[7] == 'd') {
            readOpusHead(data);
            return;
        }
        if (data.length >= 8 && data[0] == 'O' && data[1] == 'p' && data[2] == 'u'
                && data[3] == 's' && data[4] == 'T' && data[5] == 'a' && data[6] == 'g'
                && data[7] == 's') {
            parseVorbisComment(data, 8, data.length);
            commentSeen = true;
            done = true;
        }
    }

    private void readVorbisId(byte[] data) {
        if (data.length < 28) {
            return;
        }
        metadata.channels = data[11] & 0xFF;
        metadata.sampleRate = ((data[12] & 0xFF))
                | ((data[13] & 0xFF) << 8)
                | ((data[14] & 0xFF) << 16)
                | ((data[15] & 0xFF) << 24);
    }

    private void readOpusHead(byte[] data) {
        if (data.length < 19) {
            return;
        }
        metadata.channels = data[9] & 0xFF;
        metadata.sampleRate = 48000;
    }

    private void readStreamInfo(byte[] data, int offset, int size) {
        if (size < 34 || offset + 34 > data.length) {
            return;
        }
        int p = offset;
        metadata.sampleRate = ((data[p + 10] & 0xFF) << 12)
                | ((data[p + 11] & 0xFF) << 4)
                | ((data[p + 12] & 0xF0) >>> 4);
        metadata.channels = ((data[p + 12] >>> 1) & 0x07) + 1;
        metadata.bitsPerSample = (((data[p + 12] & 0x01) << 4) | ((data[p + 13] & 0xF0) >>> 4)) + 1;
        metadata.totalSamples = ((long) (data[p + 13] & 0x0F) << 32) | u32(data, p + 14);
    }

    private void parseVorbisComment(byte[] data, int offset, int end) {
        if (offset + 8 > end) {
            return;
        }
        int p = offset;
        long vendorLength = le32(data, p);
        p += 4;
        if (vendorLength < 0 || vendorLength > end - p) {
            return;
        }
        p += (int) vendorLength;
        if (p + 4 > end) {
            return;
        }
        long count = le32(data, p);
        p += 4;
        if (count < 0 || count > 200000) {
            return;
        }
        for (long i = 0; i < count; i++) {
            if (p + 4 > end) {
                return;
            }
            long entryLength = le32(data, p);
            p += 4;
            if (entryLength < 0 || entryLength > 8 * 1024 * 1024 || entryLength > end - p) {
                return;
            }
            String entry = new String(data, p, (int) entryLength, StandardCharsets.UTF_8);
            p += (int) entryLength;
            handleComment(entry);
        }
    }

    private void handleComment(String entry) {
        int equals = entry.indexOf('=');
        if (equals <= 0) {
            return;
        }
        String key = entry.substring(0, equals).trim().toUpperCase(Locale.ROOT);
        String value = entry.substring(equals + 1).trim();
        if (value.length() == 0) {
            return;
        }
        switch (key) {
            case "TITLE":
                if (metadata.title == null) metadata.title = value;
                break;
            case "ARTIST":
                if (metadata.artist == null) metadata.artist = value;
                break;
            case "ALBUM":
                if (metadata.album == null) metadata.album = value;
                break;
            case "ALBUMARTIST":
            case "ALBUM ARTIST":
            case "ALBUM_ARTIST":
                if (metadata.albumArtist == null) metadata.albumArtist = value;
                break;
            case "COMPOSER":
                if (metadata.composer == null) metadata.composer = value;
                break;
            case "GENRE":
                if (metadata.genre == null) metadata.genre = value;
                break;
            case "DATE":
            case "YEAR":
                if (metadata.year == null) metadata.year = value;
                break;
            case "COMMENT":
            case "DESCRIPTION":
                if (metadata.comment == null) metadata.comment = value;
                break;
            case "GROUPING":
            case "CONTENTGROUP":
                if (metadata.grouping == null) metadata.grouping = value;
                break;
            case "LYRICS":
            case "UNSYNCEDLYRICS":
            case "UNSYNCED LYRICS":
            case "LYRIC":
                if (metadata.lyrics == null) metadata.lyrics = value;
                break;
            case "TRACKNUMBER":
                parsePair(value, true);
                break;
            case "TRACKTOTAL":
            case "TOTALTRACKS":
                metadata.trackTotal = parseInt(value);
                break;
            case "DISCNUMBER":
                parsePair(value, false);
                break;
            case "DISCTOTAL":
            case "TOTALDISCS":
                metadata.discTotal = parseInt(value);
                break;
            case "BPM":
                metadata.bpm = parseInt(value);
                break;
            case "COMPILATION":
                metadata.compilation = "1".equals(value) || "true".equalsIgnoreCase(value);
                break;
            case "METADATA_BLOCK_PICTURE":
                if (value.length() <= MAX_COVER_BYTES * 4L / 3 + 16) {
                    byte[] picture = Base64Util.decode(value);
                    if (picture != null && picture.length > 0) {
                        parsePicture(picture, 0, picture.length);
                    }
                }
                break;
            case "COVERART":
                if (!metadata.hasCover()) {
                    byte[] image = Base64Util.decode(value);
                    if (image != null && image.length > 0 && image.length <= MAX_COVER_BYTES) {
                        metadata.cover = image;
                        metadata.coverMime = guessImageMime(image);
                    }
                }
                break;
            default:
                break;
        }
    }

    private void parsePair(String value, boolean track) {
        int slash = value.indexOf('/');
        int first = parseInt(slash >= 0 ? value.substring(0, slash) : value);
        int total = slash >= 0 ? parseInt(value.substring(slash + 1)) : 0;
        if (track) {
            metadata.track = first;
            metadata.trackTotal = total;
        } else {
            metadata.disc = first;
            metadata.discTotal = total;
        }
    }

    private void parsePicture(byte[] data, int offset, int size) {
        if (size < 32 || offset + size > data.length) {
            return;
        }
        int end = offset + size;
        int p = offset;
        long type = u32(data, p);
        p += 4;
        long mimeLength = u32(data, p);
        p += 4;
        if (mimeLength <= 0 || mimeLength > 1000 || p + mimeLength > end) {
            return;
        }
        String mime = new String(data, p, (int) mimeLength, StandardCharsets.ISO_8859_1);
        p += (int) mimeLength;
        long descriptionLength = u32(data, p);
        p += 4;
        if (descriptionLength > 100000 || p + descriptionLength > end) {
            return;
        }
        p += (int) descriptionLength;
        if (p + 20 > end) {
            return;
        }
        p += 16;
        long dataLength = u32(data, p);
        p += 4;
        if (dataLength <= 0 || dataLength > MAX_COVER_BYTES || p + dataLength > end) {
            return;
        }
        boolean better = !metadata.hasCover() || (type == 3 && coverType != 3);
        if (!better) {
            return;
        }
        byte[] image = new byte[(int) dataLength];
        System.arraycopy(data, p, image, 0, image.length);
        metadata.cover = image;
        metadata.coverMime = normalizeMime(mime, image);
        coverType = (int) type;
    }

    private static String normalizeMime(String mime, byte[] image) {
        String value = mime == null ? "" : mime.trim().toLowerCase(Locale.ROOT);
        if (value.equals("image/jpg")) {
            return "image/jpeg";
        }
        if (value.startsWith("image/")) {
            return value;
        }
        return guessImageMime(image);
    }

    private static String guessImageMime(byte[] image) {
        if (image.length >= 3 && (image[0] & 0xFF) == 0xFF && (image[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (image.length >= 8 && (image[0] & 0xFF) == 0x89 && image[1] == 'P'
                && image[2] == 'N' && image[3] == 'G') {
            return "image/png";
        }
        return "image/jpeg";
    }

    private static int parseInt(String value) {
        if (value == null) {
            return 0;
        }
        String s = value.trim();
        int result = 0;
        int i = 0;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            result = result * 10 + (s.charAt(i) - '0');
            if (result > 1000000) {
                return 0;
            }
            i++;
        }
        return result;
    }

    private static long u32(byte[] b, int offset) {
        return ((long) (b[offset] & 0xFF) << 24)
                | ((long) (b[offset + 1] & 0xFF) << 16)
                | ((long) (b[offset + 2] & 0xFF) << 8)
                | (b[offset + 3] & 0xFF);
    }

    private static long le32(byte[] b, int offset) {
        return (b[offset] & 0xFFL)
                | ((b[offset + 1] & 0xFFL) << 8)
                | ((b[offset + 2] & 0xFFL) << 16)
                | ((b[offset + 3] & 0xFFL) << 24);
    }
}
