package com.any2mp3.metadata;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Dependency-free ID3v2.2/2.3/2.4 reader (with an ID3v1 fallback). It extracts
 * the tags that the converter preserves, including APIC cover art and USLT
 * lyrics, without loading the audio payload.
 */
public final class Id3v2Reader {

    private static final Charset ISO = StandardCharsets.ISO_8859_1;
    private static final Charset UTF8 = StandardCharsets.UTF_8;
    private static final Charset UTF16LE = StandardCharsets.UTF_16LE;
    private static final Charset UTF16BE = StandardCharsets.UTF_16BE;
    private static final int MAX_TAG = 64 * 1024 * 1024;
    private static final int MAX_COVER = 24 * 1024 * 1024;
    private static final int MAX_TEXT = 8 * 1024 * 1024;

    private final AudioMetadata metadata = new AudioMetadata();
    private int coverType = -1;

    private Id3v2Reader() {
    }

    public static AudioMetadata read(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length >= 10) {
                byte[] head = new byte[10];
                raf.readFully(head);
                if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                    int version = head[3] & 0xFF;
                    int flags = head[5] & 0xFF;
                    long size = syncSafe(head, 6);
                    if (size > 0 && size <= MAX_TAG && 10 + size <= length) {
                        byte[] body = new byte[(int) size];
                        raf.readFully(body);
                        if ((flags & 0x80) != 0) {
                            body = deUnsynchronise(body);
                        }
                        Id3v2Reader reader = new Id3v2Reader();
                        reader.parseFrames(body, version, flags);
                        return reader.metadata;
                    }
                }
            }
            Id3v2Reader v1 = new Id3v2Reader();
            v1.parseV1(raf, length);
            return v1.metadata;
        }
    }

    /** Parses a complete ID3v2 tag (the bytes starting with "ID3"). */
    public static AudioMetadata parseTag(byte[] tag) {
        if (tag == null || tag.length < 10 || tag[0] != 'I' || tag[1] != 'D' || tag[2] != '3') {
            return new AudioMetadata();
        }
        int version = tag[3] & 0xFF;
        int flags = tag[5] & 0xFF;
        int size = (int) Math.min(syncSafe(tag, 6), tag.length - 10);
        byte[] body = new byte[size];
        System.arraycopy(tag, 10, body, 0, size);
        if ((flags & 0x80) != 0) {
            body = deUnsynchronise(body);
        }
        Id3v2Reader reader = new Id3v2Reader();
        reader.parseFrames(body, version, flags);
        return reader.metadata;
    }

    private void parseFrames(byte[] data, int version, int flags) {
        int pos = 0;
        if ((flags & 0x40) != 0) {
            if (version == 4) {
                if (pos + 4 > data.length) {
                    return;
                }
                int ext = (int) syncSafe(data, pos);
                pos += Math.max(6, ext);
            } else {
                if (pos + 4 > data.length) {
                    return;
                }
                int ext = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                        | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
                pos += 4 + Math.max(0, ext);
            }
        }

        while (pos < data.length) {
            int idLength = version == 2 ? 3 : 4;
            int headerLength = version == 2 ? 6 : 10;
            if (pos + headerLength > data.length) {
                break;
            }
            String id = new String(data, pos, idLength, ISO);
            if (!isFrameId(id)) {
                break;
            }
            int frameSize;
            if (version == 2) {
                frameSize = ((data[pos + 3] & 0xFF) << 16)
                        | ((data[pos + 4] & 0xFF) << 8) | (data[pos + 5] & 0xFF);
            } else if (version == 4) {
                frameSize = (int) syncSafe(data, pos + 4);
                if (frameSize > data.length - pos - 10) {
                    // Some v2.4 writers incorrectly use a plain big-endian size.
                    frameSize = be32(data, pos + 4);
                }
            } else {
                frameSize = be32(data, pos + 4);
            }
            if (frameSize <= 0 || frameSize > data.length - pos - headerLength) {
                break;
            }
            int formatFlags = version == 2 ? 0 : (data[pos + 9] & 0xFF);
            int frameStart = pos + headerLength;
            int frameEnd = frameStart + frameSize;
            pos = frameEnd;

            if (version == 4 && (formatFlags & 0x02) != 0) {
                byte[] de = deUnsynchronise(data, frameStart, frameSize);
                handleFrame(id, de, 0, de.length, version);
                continue;
            }
            if (version >= 3 && (formatFlags & 0x0C) != 0) {
                continue; // compressed or encrypted
            }
            int offset = frameStart;
            if (version == 4 && (formatFlags & 0x40) != 0) {
                offset++; // grouping identity
            }
            if (version == 4 && (formatFlags & 0x01) != 0) {
                offset += 4; // data length indicator
            }
            if (offset <= frameEnd) {
                handleFrame(id, data, offset, frameEnd, version);
            }
        }
    }

    private void handleFrame(String id, byte[] data, int start, int end, int version) {
        int length = end - start;
        if (length <= 0) {
            return;
        }
        switch (id) {
            case "TIT2":
            case "TT2":
                metadata.title = firstValue(readText(data, start, end));
                break;
            case "TPE1":
            case "TP1":
                metadata.artist = firstValue(readText(data, start, end));
                break;
            case "TALB":
            case "TAL":
                metadata.album = firstValue(readText(data, start, end));
                break;
            case "TPE2":
            case "TP2":
                metadata.albumArtist = firstValue(readText(data, start, end));
                break;
            case "TCOM":
            case "TCM":
                metadata.composer = firstValue(readText(data, start, end));
                break;
            case "TCON":
            case "TCO":
                metadata.genre = normalizeGenre(firstValue(readText(data, start, end)));
                break;
            case "TYER":
            case "TYE":
            case "TDRC":
                if (metadata.year == null) {
                    metadata.year = firstValue(readText(data, start, end));
                }
                break;
            case "TRCK":
            case "TRK":
                parsePair(firstValue(readText(data, start, end)), true);
                break;
            case "TPOS":
            case "TPA":
                parsePair(firstValue(readText(data, start, end)), false);
                break;
            case "TBPM":
            case "TBP":
                metadata.bpm = parseInt(firstValue(readText(data, start, end)));
                break;
            case "TCMP":
            case "TCP":
                metadata.compilation = "1".equals(firstValue(readText(data, start, end)));
                break;
            case "TIT1":
            case "TT1":
                metadata.grouping = firstValue(readText(data, start, end));
                break;
            case "COMM":
            case "COM":
                parseComment(data, start, end, false);
                break;
            case "USLT":
            case "ULT":
                parseComment(data, start, end, true);
                break;
            case "APIC":
                parseApic(data, start, end, version);
                break;
            case "PIC":
                parsePic(data, start, end);
                break;
            case "TXXX":
            case "TXX":
                parseUserText(data, start, end);
                break;
            default:
                break;
        }
    }

    private void parseComment(byte[] data, int start, int end, boolean lyrics) {
        if (start + 4 > end) {
            return;
        }
        int encoding = data[start] & 0xFF;
        int p = start + 4; // encoding + 3-byte language
        int[] term = new int[2];
        readTerminated(data, p, end, encoding, term);
        p = term[0];
        if (p > end) {
            return;
        }
        String text = decodeText(data, p, end, encoding);
        if (text == null || text.trim().length() == 0) {
            return;
        }
        if (lyrics) {
            if (metadata.lyrics == null) {
                metadata.lyrics = text.trim();
            }
        } else if (metadata.comment == null) {
            metadata.comment = text.trim();
        }
    }

    private void parseUserText(byte[] data, int start, int end) {
        if (start >= end) {
            return;
        }
        int encoding = data[start] & 0xFF;
        int p = start + 1;
        int[] term = new int[2];
        String description = readTerminatedString(data, p, end, encoding, term);
        p = term[0];
        if (description == null) {
            return;
        }
        String upper = description.toUpperCase();
        String value = decodeText(data, p, end, encoding);
        if (value == null) {
            return;
        }
        if (upper.contains("LYRIC") || upper.equals("USLT")) {
            if (metadata.lyrics == null) {
                metadata.lyrics = value.trim();
            }
        } else if (upper.contains("COMMENT") && metadata.comment == null) {
            metadata.comment = value.trim();
        }
    }

    private void parseApic(byte[] data, int start, int end, int version) {
        if (start >= end) {
            return;
        }
        int encoding = data[start] & 0xFF;
        int p = start + 1;
        int mimeEnd = p;
        while (mimeEnd < end && data[mimeEnd] != 0) {
            mimeEnd++;
        }
        if (mimeEnd >= end) {
            return;
        }
        String mime = new String(data, p, mimeEnd - p, ISO).trim().toLowerCase();
        p = mimeEnd + 1;
        if (p >= end) {
            return;
        }
        int type = data[p] & 0xFF;
        p++;
        int[] term = new int[2];
        readTerminated(data, p, end, encoding, term);
        p = term[0];
        if (p > end || end - p > MAX_COVER) {
            return;
        }
        int imageLength = end - p;
        if (imageLength <= 0) {
            return;
        }
        boolean better = !metadata.hasCover() || (type == 3 && coverType != 3);
        if (!better) {
            return;
        }
        byte[] image = new byte[imageLength];
        System.arraycopy(data, p, image, 0, imageLength);
        metadata.cover = image;
        metadata.coverMime = normalizeMime(mime, image);
        coverType = type;
    }

    private void parsePic(byte[] data, int start, int end) {
        if (start + 5 > end) {
            return;
        }
        int encoding = data[start] & 0xFF;
        String format = new String(data, start + 1, 3, ISO).toUpperCase();
        int type = data[start + 4] & 0xFF;
        int p = start + 5;
        int[] term = new int[2];
        readTerminated(data, p, end, encoding, term);
        p = term[0];
        if (p >= end || end - p > MAX_COVER) {
            return;
        }
        boolean better = !metadata.hasCover() || (type == 3 && coverType != 3);
        if (!better) {
            return;
        }
        byte[] image = new byte[end - p];
        System.arraycopy(data, p, image, 0, image.length);
        metadata.cover = image;
        metadata.coverMime = "PNG".equals(format) ? "image/png" : "image/jpeg";
        coverType = type;
    }

    private static String normalizeMime(String mime, byte[] image) {
        if (mime != null) {
            if (mime.equals("image/jpg")) {
                return "image/jpeg";
            }
            if (mime.startsWith("image/")) {
                return mime;
            }
        }
        if (image.length >= 8 && (image[0] & 0xFF) == 0x89 && image[1] == 'P'
                && image[2] == 'N' && image[3] == 'G') {
            return "image/png";
        }
        return "image/jpeg";
    }

    private static String readText(byte[] data, int start, int end) {
        if (start >= end || end - start > MAX_TEXT) {
            return null;
        }
        int encoding = data[start] & 0xFF;
        return decodeText(data, start + 1, end, encoding);
    }

    private static String decodeText(byte[] data, int start, int end, int encoding) {
        if (start > end) {
            return null;
        }
        int length = end - start;
        if (length <= 0) {
            return null;
        }
        String value;
        switch (encoding) {
            case 0:
                value = new String(data, start, length, ISO);
                break;
            case 2:
                value = new String(data, start, length, UTF16BE);
                break;
            case 3:
                value = new String(data, start, length, UTF8);
                break;
            case 1:
            default:
                value = decodeUtf16(data, start, length);
                break;
        }
        return trim(value);
    }

    private static String decodeUtf16(byte[] data, int start, int length) {
        if (length >= 2) {
            int b0 = data[start] & 0xFF;
            int b1 = data[start + 1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) {
                return new String(data, start + 2, length - 2, UTF16BE);
            }
            if (b0 == 0xFF && b1 == 0xFE) {
                return new String(data, start + 2, length - 2, UTF16LE);
            }
        }
        // Many real-world tags omit the BOM. Guess by looking for zero bytes.
        int zerosEven = 0;
        int zerosOdd = 0;
        for (int i = 0; i < length; i++) {
            if (data[start + i] == 0) {
                if ((i & 1) == 0) {
                    zerosEven++;
                } else {
                    zerosOdd++;
                }
            }
        }
        Charset charset = zerosEven > zerosOdd ? UTF16BE : UTF16LE;
        return new String(data, start, length, charset);
    }

    /** Reads a NUL-terminated string and leaves the next offset in {@code next[0]}. */
    private static String readTerminatedString(byte[] data, int start, int end,
                                               int encoding, int[] next) {
        int[] term = new int[2];
        readTerminated(data, start, end, encoding, term);
        next[0] = term[0];
        int valueEnd = term[1] >= 0 ? term[1] : term[0];
        return decodeText(data, start, valueEnd, encoding);
    }

    /**
     * Finds the terminator for the current encoding. Sets {@code next[0]} past
     * the terminator and {@code next[1]} to the terminator start.
     */
    private static void readTerminated(byte[] data, int start, int end, int encoding, int[] next) {
        if (encoding == 1 || encoding == 2) {
            int i = start;
            while (i + 1 < end) {
                if (data[i] == 0 && data[i + 1] == 0) {
                    next[0] = i + 2;
                    next[1] = i;
                    return;
                }
                i += 2;
            }
            next[0] = end;
            next[1] = end;
            return;
        }
        int i = start;
        while (i < end && data[i] != 0) {
            i++;
        }
        next[0] = i < end ? i + 1 : end;
        next[1] = i;
    }

    private void parsePair(String value, boolean track) {
        if (value == null) {
            return;
        }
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

    private void parseV1(RandomAccessFile raf, long length) throws IOException {
        if (length < 128) {
            return;
        }
        raf.seek(length - 128);
        byte[] b = new byte[128];
        raf.readFully(b);
        if (b[0] != 'T' || b[1] != 'A' || b[2] != 'G') {
            return;
        }
        metadata.title = v1String(b, 3, 30);
        metadata.artist = v1String(b, 33, 30);
        metadata.album = v1String(b, 63, 30);
        String year = v1String(b, 93, 4);
        if (year != null) {
            metadata.year = year;
        }
        String comment = v1String(b, 97, 30);
        if (comment != null) {
            metadata.comment = comment;
        }
        int genre = b[127] & 0xFF;
        if (genre < GENRES.length) {
            metadata.genre = GENRES[genre];
        }
    }

    private static String v1String(byte[] b, int offset, int length) {
        int end = offset;
        while (end < offset + length && b[end] != 0) {
            end++;
        }
        if (end == offset) {
            return null;
        }
        String value = new String(b, offset, end - offset, ISO).trim();
        return value.length() == 0 ? null : value;
    }

    private static String normalizeGenre(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        if (s.length() == 0) {
            return null;
        }
        if (s.charAt(0) == '(') {
            int close = s.indexOf(')');
            if (close > 1) {
                int index = parseInt(s.substring(1, close));
                if (close + 1 < s.length()) {
                    return s.substring(close + 1).trim();
                }
                if (index >= 0 && index < GENRES.length) {
                    return GENRES[index];
                }
            }
        }
        int index = parseInt(s);
        if (index >= 0 && index < GENRES.length && String.valueOf(index).equals(s)) {
            return GENRES[index];
        }
        return s;
    }

    private static String firstValue(String value) {
        if (value == null) {
            return null;
        }
        int nul = value.indexOf('\0');
        String s = (nul >= 0 ? value.substring(0, nul) : value).trim();
        return s.length() == 0 ? null : s;
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c == '\0' || c == '\uFEFF' || c == ' ' || c == '\r' || c == '\n' || c == '\t') {
                end--;
            } else {
                break;
            }
        }
        String s = value.substring(0, end).trim();
        return s.length() == 0 ? null : s;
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

    private static boolean isFrameId(String id) {
        if (id.length() != 3 && id.length() != 4) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))) {
                return false;
            }
        }
        return true;
    }

    private static long syncSafe(byte[] b, int off) {
        return ((long) (b[off] & 0x7F) << 21)
                | ((long) (b[off + 1] & 0x7F) << 14)
                | ((long) (b[off + 2] & 0x7F) << 7)
                | (b[off + 3] & 0x7F);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static byte[] deUnsynchronise(byte[] data) {
        return deUnsynchronise(data, 0, data.length);
    }

    private static byte[] deUnsynchronise(byte[] data, int offset, int length) {
        byte[] out = new byte[length];
        int written = 0;
        for (int i = 0; i < length; i++) {
            byte value = data[offset + i];
            out[written++] = value;
            if ((value & 0xFF) == 0xFF && i + 1 < length && data[offset + i + 1] == 0) {
                i++;
            }
        }
        byte[] result = new byte[written];
        System.arraycopy(out, 0, result, 0, written);
        return result;
    }

    private static final String[] GENRES = {
            "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop",
            "Jazz", "Metal", "New Age", "Oldies", "Other", "Pop", "R&B", "Rap",
            "Reggae", "Rock", "Techno", "Industrial", "Alternative", "Ska", "Death Metal", "Pranks",
            "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance",
            "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
            "AlternRock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock",
            "Ethnic", "Gothic", "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream",
            "Southern Rock", "Comedy", "Cult", "Gangsta", "Top 40", "Christian Rap", "Pop/Funk", "Jungle",
            "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi",
            "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
            "Folk", "Folk-Rock", "National Folk", "Swing", "Fast Fusion", "Bebob", "Latin", "Revival",
            "Celtic", "Bluegrass", "Avantgarde", "Gothic Rock", "Progressive Rock", "Psychedelic Rock",
            "Symphonic Rock", "Slow Rock", "Big Band", "Chorus", "Easy Listening", "Acoustic", "Humour",
            "Speech", "Chanson", "Opera", "Chamber Music", "Sonata", "Symphony", "Booty Bass", "Primus",
            "Porn Groove", "Satire", "Slow Jam", "Club", "Tango", "Samba", "Folklore", "Ballad",
            "Power Ballad", "Rhythmic Soul", "Freestyle", "Duet", "Punk Rock", "Drum Solo", "A Cappella",
            "Euro-House", "Dance Hall", "Goa", "Drum & Bass", "Club-House", "Hardcore", "Terror", "Indie",
            "BritPop", "Negerpunk", "Polsk Punk", "Beat", "Christian Gangsta Rap", "Heavy Metal",
            "Black Metal", "Crossover", "Contemporary Christian", "Christian Rock", "Merengue", "Salsa",
            "Thrash Metal", "Anime", "JPop", "Synthpop"
    };
}
