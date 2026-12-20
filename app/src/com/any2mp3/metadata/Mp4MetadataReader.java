package com.any2mp3.metadata;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Minimal, dependency-free ISO-BMFF (MP4/M4A) metadata reader.
 *
 * <p>It walks moov/udta/meta/ilst and extracts the iTunes-style atoms that carry
 * the title, artist, album, cover art ({@code covr}) and lyrics ({@code (c)lyr}).
 * It never loads audio data: mdat and other large atoms are skipped by size.</p>
 */
public final class Mp4MetadataReader {

    private static final int MAX_ATOM_DEPTH = 10;
    private static final int MAX_ATOMS = 20000;
    private static final int MAX_TEXT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_COVER_BYTES = 12 * 1024 * 1024;
    private static final Charset ISO_8859_1 = StandardCharsets.ISO_8859_1;
    private static final Charset UTF_8 = StandardCharsets.UTF_8;
    private static final Charset UTF_16BE = StandardCharsets.UTF_16BE;
    private static final Charset UTF_16LE = StandardCharsets.UTF_16LE;

    private static final int TYPE_NAM = 0xA96E616D; // (c)nam
    private static final int TYPE_ART = 0xA9415254; // (c)ART
    private static final int TYPE_AART = 0x61415254; // aART
    private static final int TYPE_ALB = 0xA9616C62; // (c)alb
    private static final int TYPE_WRT = 0xA9777274; // (c)wrt
    private static final int TYPE_GEN = 0xA967656E; // (c)gen
    private static final int TYPE_DAY = 0xA9646179; // (c)day
    private static final int TYPE_LYR = 0xA96C7972; // (c)lyr
    private static final int TYPE_CMT = 0xA9636D74; // (c)cmt
    private static final int TYPE_GRP = 0xA9677270; // (c)grp
    private static final int TYPE_GNRE = 0x676E7265; // gnre
    private static final int TYPE_TRKN = 0x74726B6E; // trkn
    private static final int TYPE_DISK = 0x6469736B; // disk
    private static final int TYPE_COVR = 0x636F7672; // covr
    private static final int TYPE_CPIL = 0x6370696C; // cpil
    private static final int TYPE_TMPO = 0x746D706F; // tmpo
    private static final int TYPE_FREEFORM = 0x2D2D2D2D; // ----

    private final RandomAccessFile raf;
    private final long length;
    private final AudioMetadata metadata = new AudioMetadata();
    private int atomCount;

    private Mp4MetadataReader(File file) throws IOException {
        this.raf = new RandomAccessFile(file, "r");
        this.length = raf.length();
    }

    public static AudioMetadata read(File file) throws IOException {
        Mp4MetadataReader reader = new Mp4MetadataReader(file);
        try {
            reader.walk(0, reader.length, 0);
            return reader.metadata;
        } finally {
            reader.raf.close();
        }
    }

    private void walk(long start, long end, int depth) throws IOException {
        if (depth > MAX_ATOM_DEPTH) {
            return;
        }
        long pos = start;
        byte[] header = new byte[16];
        while (pos + 8 <= end) {
            if (++atomCount > MAX_ATOMS) {
                return;
            }
            raf.seek(pos);
            raf.readFully(header, 0, 8);
            long size = u32(header, 0);
            int type = (int) u32(header, 4);
            int headerSize = 8;
            if (size == 1) {
                if (pos + 16 > end) {
                    return;
                }
                raf.readFully(header, 8, 8);
                size = u64(header, 8);
                headerSize = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < headerSize || pos + size > end) {
                return;
            }

            long childStart = pos + headerSize;
            long childEnd = pos + size;
            if (type == fourcc("moov") || type == fourcc("udta") || type == fourcc("trak")
                    || type == fourcc("mdia") || type == fourcc("minf") || type == fourcc("stbl")) {
                walk(childStart, childEnd, depth + 1);
            } else if (type == fourcc("meta")) {
                long metaChildren = childStart;
                // "meta" is a FullBox: 4 bytes of version/flags before children.
                if (looksLikeAtom(metaChildren, childEnd)) {
                    if (!looksLikeAtom(metaChildren + 4, childEnd)) {
                        // Some writers omit the FullBox header.
                    } else {
                        metaChildren += 4;
                    }
                } else {
                    metaChildren += 4;
                }
                walk(metaChildren, childEnd, depth + 1);
            } else if (type == fourcc("ilst")) {
                parseIlst(childStart, childEnd);
            }
            pos = childEnd;
        }
    }

    private boolean looksLikeAtom(long pos, long end) {
        if (pos + 8 > end) {
            return false;
        }
        try {
            raf.seek(pos);
            byte[] h = new byte[8];
            raf.readFully(h);
            long size = u32(h, 0);
            if (size == 1) {
                return pos + 16 <= end;
            }
            return size >= 8 && pos + size <= end;
        } catch (IOException e) {
            return false;
        }
    }

    private void parseIlst(long start, long end) throws IOException {
        long pos = start;
        byte[] header = new byte[16];
        while (pos + 8 <= end) {
            if (++atomCount > MAX_ATOMS) {
                return;
            }
            raf.seek(pos);
            raf.readFully(header, 0, 8);
            long size = u32(header, 0);
            int type = (int) u32(header, 4);
            int headerSize = 8;
            if (size == 1) {
                raf.readFully(header, 8, 8);
                size = u64(header, 8);
                headerSize = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < headerSize || pos + size > end) {
                return;
            }
            parseItem(type, pos + headerSize, pos + size);
            pos += size;
        }
    }

    private void parseItem(int itemType, long start, long end) throws IOException {
        long pos = start;
        byte[] header = new byte[16];
        while (pos + 8 <= end) {
            raf.seek(pos);
            raf.readFully(header, 0, 8);
            long size = u32(header, 0);
            int type = (int) u32(header, 4);
            int headerSize = 8;
            if (size == 1) {
                raf.readFully(header, 8, 8);
                size = u64(header, 8);
                headerSize = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < headerSize || pos + size > end) {
                return;
            }
            if (type == fourcc("data")) {
                parseData(itemType, pos + headerSize, pos + size);
            } else if (type == fourcc("----")) {
                parseFreeform(pos + headerSize, pos + size);
            }
            pos += size;
        }
    }

    private void parseData(int itemType, long start, long end) throws IOException {
        if (start + 8 > end) {
            return;
        }
        raf.seek(start);
        byte[] head = new byte[8];
        raf.readFully(head);
        int dataType = (int) u32(head, 0);
        long payloadStart = start + 8;
        long payloadLen = end - payloadStart;
        if (payloadLen <= 0 || payloadLen > 64L * 1024 * 1024) {
            return;
        }

        switch (itemType) {
            case TYPE_NAM:
                metadata.title = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_ART:
                metadata.artist = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_AART:
                metadata.albumArtist = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_ALB:
                metadata.album = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_WRT:
                metadata.composer = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_GEN:
                metadata.genre = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_DAY:
                metadata.year = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_LYR:
                metadata.lyrics = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_CMT:
                metadata.comment = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_GRP:
                metadata.grouping = readText(payloadStart, payloadLen, dataType);
                break;
            case TYPE_GNRE:
                int genreIndex = readUnsignedShort(payloadStart, payloadLen);
                if (genreIndex > 0 && genreIndex <= ID3_GENRES.length) {
                    metadata.genre = ID3_GENRES[genreIndex - 1];
                }
                break;
            case TYPE_TRKN:
                readPair(payloadStart, payloadLen, true);
                break;
            case TYPE_DISK:
                readPair(payloadStart, payloadLen, false);
                break;
            case TYPE_COVR:
                if (!metadata.hasCover()) {
                    readCover(payloadStart, payloadLen, dataType);
                }
                break;
            case TYPE_CPIL:
                metadata.compilation = readUnsignedByte(payloadStart, payloadLen) != 0;
                break;
            case TYPE_TMPO:
                metadata.bpm = readUnsignedShort(payloadStart, payloadLen);
                break;
            default:
                break;
        }
    }

    /** iTunes free-form atoms: ---- : mean/name/data. Used by some taggers for lyrics. */
    private void parseFreeform(long start, long end) throws IOException {
        String name = null;
        long dataStart = -1;
        long dataEnd = -1;
        long pos = start;
        byte[] header = new byte[8];
        while (pos + 8 <= end) {
            raf.seek(pos);
            raf.readFully(header);
            long size = u32(header, 0);
            int type = (int) u32(header, 4);
            if (size < 8 || pos + size > end) {
                return;
            }
            long payload = pos + 8;
            if (type == fourcc("name")) {
                name = readFullBoxString(payload, pos + size);
            } else if (type == fourcc("data")) {
                dataStart = payload + 8;
                dataEnd = pos + size;
            }
            pos += size;
        }
        if (name != null && name.toUpperCase().contains("LYRIC") && dataStart >= 0 && dataEnd > dataStart) {
            int dataType = 1;
            raf.seek(dataStart - 8);
            byte[] d = new byte[4];
            raf.readFully(d);
            dataType = (int) u32(d, 0);
            metadata.lyrics = readText(dataStart, dataEnd - dataStart, dataType);
        }
    }

    private String readFullBoxString(long start, long end) throws IOException {
        if (start + 4 > end) {
            return null;
        }
        raf.seek(start + 4);
        int len = (int) Math.min(end - (start + 4), MAX_TEXT_BYTES);
        byte[] b = new byte[len];
        raf.readFully(b);
        return trimNul(new String(b, UTF_8));
    }

    private String readText(long start, long len, int dataType) throws IOException {
        if (len <= 0 || len > MAX_TEXT_BYTES) {
            return null;
        }
        byte[] b = new byte[(int) len];
        raf.seek(start);
        raf.readFully(b);

        String value;
        if (dataType == 2) {
            value = decodeUtf16(b);
        } else {
            value = new String(b, UTF_8);
        }
        return trimNul(value);
    }

    private static String decodeUtf16(byte[] b) {
        if (b.length >= 2) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) {
                return new String(b, 2, b.length - 2, UTF_16BE);
            }
            if (b0 == 0xFF && b1 == 0xFE) {
                return new String(b, 2, b.length - 2, UTF_16LE);
            }
        }
        return new String(b, UTF_16BE);
    }

    private void readPair(long start, long len, boolean track) throws IOException {
        if (len < 4) {
            return;
        }
        int n = (int) Math.min(len, 8);
        byte[] b = new byte[n];
        raf.seek(start);
        raf.readFully(b);
        int first;
        int total;
        if (n >= 6) {
            first = ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
            total = ((b[4] & 0xFF) << 8) | (b[5] & 0xFF);
        } else {
            first = ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
            total = ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
        }
        if (track) {
            metadata.track = first;
            metadata.trackTotal = total;
        } else {
            metadata.disc = first;
            metadata.discTotal = total;
        }
    }

    private void readCover(long start, long len, int dataType) throws IOException {
        if (len <= 0 || len > MAX_COVER_BYTES) {
            return;
        }
        byte[] b = new byte[(int) len];
        raf.seek(start);
        raf.readFully(b);
        String mime;
        if (dataType == 13 || startsWith(b, 0xFF, 0xD8, 0xFF)) {
            mime = "image/jpeg";
        } else if (dataType == 14 || startsWith(b, 0x89, 0x50, 0x4E, 0x47)) {
            mime = "image/png";
        } else if (dataType == 27 || startsWith(b, 0x42, 0x4D)) {
            mime = "image/bmp";
        } else {
            mime = "image/jpeg";
        }
        metadata.cover = b;
        metadata.coverMime = mime;
    }

    private int readUnsignedShort(long start, long len) throws IOException {
        if (len <= 0) {
            return 0;
        }
        raf.seek(start);
        byte[] b = new byte[(int) Math.min(len, 4)];
        raf.readFully(b);
        if (b.length >= 2) {
            return ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
        }
        return b[0] & 0xFF;
    }

    private int readUnsignedByte(long start, long len) throws IOException {
        if (len <= 0) {
            return 0;
        }
        raf.seek(start);
        return raf.readUnsignedByte();
    }

    private static boolean startsWith(byte[] b, int... prefix) {
        if (b.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String trimNul(String s) {
        if (s == null) {
            return null;
        }
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '\0' || s.charAt(end - 1) == '\uFEFF')) {
            end--;
        }
        return s.substring(0, end).trim();
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
                | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8)
                | (long) (b[off + 3] & 0xFF);
    }

    private static long u64(byte[] b, int off) {
        return (u32(b, off) << 32) | u32(b, off + 4);
    }

    private static int fourcc(String s) {
        return ((s.charAt(0) & 0xFF) << 24)
                | ((s.charAt(1) & 0xFF) << 16)
                | ((s.charAt(2) & 0xFF) << 8)
                | (s.charAt(3) & 0xFF);
    }

    /** ID3v1 genre names, index 0-based. */
    private static final String[] ID3_GENRES = {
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
            "Celtic", "Bluegrass", "Avantgarde", "Gothic Rock", "Progressive Rock", "Psychedelic Rock", "Symphonic Rock", "Slow Rock",
            "Big Band", "Chorus", "Easy Listening", "Acoustic", "Humour", "Speech", "Chanson", "Opera",
            "Chamber Music", "Sonata", "Symphony", "Booty Bass", "Primus", "Porn Groove", "Satire", "Slow Jam",
            "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul", "Freestyle",
            "Duet", "Punk Rock", "Drum Solo", "A Cappella", "Euro-House", "Dance Hall", "Goa", "Drum & Bass",
            "Club-House", "Hardcore", "Terror", "Indie", "BritPop", "Negerpunk", "Polsk Punk", "Beat",
            "Christian Gangsta Rap", "Heavy Metal", "Black Metal", "Crossover", "Contemporary Christian", "Christian Rock", "Merengue", "Salsa",
            "Thrash Metal", "Anime", "JPop", "Synthpop", "Abstract", "Art Rock", "Baroque", "Bhangra",
            "Big Beat", "Breakbeat", "Chillout", "Downtempo", "Dub", "EBM", "Eclectic", "Electro",
            "Electroclash", "Emo", "Experimental", "Garage", "Global", "IDM", "Illbient", "Industro-Goth",
            "Jam Band", "Krautrock", "Leftfield", "Lounge", "Math Rock", "New Romantic", "Nu-Breakz", "Post-Punk",
            "Post-Rock", "Psytrance", "Shoegaze", "Space Rock", "Trop Rock", "World Music", "Neoclassical", "Audiobook",
            "Audio Theatre", "Neue Deutsche Welle", "Podcast", "Indie Rock", "G-Funk", "Dubstep", "Garage Rock", "Psybient"
    };
}
