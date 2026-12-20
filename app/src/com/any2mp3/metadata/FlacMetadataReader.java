package com.any2mp3.metadata;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Dependency-free reader for native FLAC metadata.
 *
 * <p>It walks the metadata blocks in front of the audio frames and extracts the
 * STREAMINFO, all Vorbis comments (title, artist, album, track numbers, lyrics,
 * ...) and embedded pictures. Cover art is taken from a PICTURE block or from
 * the base64 {@code METADATA_BLOCK_PICTURE} Vorbis comment, whichever comes
 * first; a front-cover picture is preferred over other picture types.</p>
 */
public final class FlacMetadataReader {

    private static final int MAX_COMMENT_BYTES = 24 * 1024 * 1024;
    private static final int MAX_COVER_BYTES = 20 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_COMMENT_COUNT = 100000;

    private final RandomAccessFile file;
    private final long length;
    private final AudioMetadata metadata = new AudioMetadata();

    private int coverType = -1;

    private FlacMetadataReader(RandomAccessFile file) throws IOException {
        this.file = file;
        this.length = file.length();
    }

    public static AudioMetadata read(File source) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(source, "r")) {
            FlacMetadataReader reader = new FlacMetadataReader(raf);
            reader.parse();
            return reader.metadata;
        }
    }

    private void parse() throws IOException {
        long pos = skipId3();
        if (pos + 4 > length) {
            throw new IOException("不是有效的 FLAC 文件");
        }
        file.seek(pos);
        byte[] magic = new byte[4];
        file.readFully(magic);
        if (magic[0] == 'O' && magic[1] == 'g' && magic[2] == 'g' && magic[3] == 'S') {
            throw new IOException("这是 Ogg 封装的 FLAC，暂不支持；请使用原生 .flac 文件");
        }
        if (magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') {
            throw new IOException("不是有效的 FLAC 文件");
        }
        pos += 4;

        boolean last = false;
        boolean haveStreamInfo = false;
        while (!last) {
            if (pos + 4 > length) {
                throw new IOException("FLAC 元数据不完整");
            }
            file.seek(pos);
            int header = file.readUnsignedByte();
            last = (header & 0x80) != 0;
            int type = header & 0x7F;
            int blockLength = file.readUnsignedByte() << 16
                    | file.readUnsignedByte() << 8
                    | file.readUnsignedByte();
            pos += 4;
            if (pos + blockLength > length) {
                throw new IOException("FLAC 元数据长度无效");
            }
            if (type == 0) {
                readStreamInfo(blockLength);
                haveStreamInfo = true;
            } else if (type == 4) {
                readVorbisComment(blockLength);
            } else if (type == 6) {
                readPictureBlock(blockLength);
            }
            pos += blockLength;
        }
        if (!haveStreamInfo) {
            throw new IOException("FLAC 文件缺少 STREAMINFO");
        }
    }

    private long skipId3() throws IOException {
        if (length < 10) {
            return 0;
        }
        file.seek(0);
        byte[] head = new byte[10];
        file.readFully(head);
        if (head[0] != 'I' || head[1] != 'D' || head[2] != '3') {
            return 0;
        }
        int flags = head[5] & 0xFF;
        long size = ((long) (head[6] & 0x7F) << 21)
                | ((long) (head[7] & 0x7F) << 14)
                | ((long) (head[8] & 0x7F) << 7)
                | (head[9] & 0x7F);
        long start = 10 + size;
        if ((flags & 0x10) != 0) {
            start += 10;
        }
        return Math.min(start, length);
    }

    private void readStreamInfo(int blockLength) throws IOException {
        int read = (int) Math.min(blockLength, 34);
        if (read < 34) {
            throw new IOException("FLAC STREAMINFO 不完整");
        }
        byte[] b = new byte[34];
        file.readFully(b);
        metadata.sampleRate = ((b[10] & 0xFF) << 12)
                | ((b[11] & 0xFF) << 4)
                | ((b[12] & 0xF0) >>> 4);
        metadata.channels = ((b[12] >>> 1) & 0x07) + 1;
        metadata.bitsPerSample = (((b[12] & 0x01) << 4) | ((b[13] & 0xF0) >>> 4)) + 1;
        metadata.totalSamples = ((long) (b[13] & 0x0F) << 32) | u32(b, 14);
    }

    private void readVorbisComment(int blockLength) throws IOException {
        if (blockLength > MAX_COMMENT_BYTES) {
            file.seek(file.getFilePointer() + blockLength);
            return;
        }
        byte[] data = new byte[blockLength];
        file.readFully(data);
        int p = 0;
        if (p + 4 > data.length) {
            return;
        }
        long vendorLength = le32(data, p);
        p += 4;
        if (vendorLength < 0 || vendorLength > data.length - p) {
            return;
        }
        p += (int) vendorLength;
        if (p + 4 > data.length) {
            return;
        }
        long count = le32(data, p);
        p += 4;
        if (count < 0 || count > MAX_COMMENT_COUNT) {
            return;
        }
        for (long i = 0; i < count; i++) {
            if (p + 4 > data.length) {
                return;
            }
            long entryLength = le32(data, p);
            p += 4;
            if (entryLength < 0 || entryLength > MAX_TEXT_BYTES || entryLength > data.length - p) {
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
                if (metadata.title == null) {
                    metadata.title = value;
                }
                break;
            case "ARTIST":
                if (metadata.artist == null) {
                    metadata.artist = value;
                }
                break;
            case "ALBUM":
                if (metadata.album == null) {
                    metadata.album = value;
                }
                break;
            case "ALBUMARTIST":
            case "ALBUM ARTIST":
            case "ALBUM_ARTIST":
                if (metadata.albumArtist == null) {
                    metadata.albumArtist = value;
                }
                break;
            case "COMPOSER":
                if (metadata.composer == null) {
                    metadata.composer = value;
                }
                break;
            case "GENRE":
                if (metadata.genre == null) {
                    metadata.genre = value;
                }
                break;
            case "DATE":
            case "YEAR":
                if (metadata.year == null) {
                    metadata.year = value;
                }
                break;
            case "COMMENT":
            case "DESCRIPTION":
                if (metadata.comment == null) {
                    metadata.comment = value;
                }
                break;
            case "GROUPING":
            case "CONTENTGROUP":
                if (metadata.grouping == null) {
                    metadata.grouping = value;
                }
                break;
            case "LYRICS":
            case "UNSYNCEDLYRICS":
            case "UNSYNCED LYRICS":
            case "LYRIC":
                if (metadata.lyrics == null) {
                    metadata.lyrics = value;
                }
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
                if (value.length() <= MAX_COMMENT_BYTES * 4L / 3 + 16) {
                    byte[] picture = decodeBase64(value);
                    if (picture != null && picture.length > 0) {
                        parsePicture(picture, 0, picture.length);
                    }
                }
                break;
            case "COVERART":
                if (!metadata.hasCover()) {
                    byte[] image = decodeBase64(value);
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

    private void readPictureBlock(int blockLength) throws IOException {
        if (blockLength > MAX_COVER_BYTES + 4096 || blockLength <= 0) {
            file.seek(file.getFilePointer() + blockLength);
            return;
        }
        byte[] data = new byte[blockLength];
        file.readFully(data);
        parsePicture(data, 0, data.length);
    }

    private void parsePicture(byte[] data, int offset, int length) {
        int end = offset + length;
        int p = offset;
        if (p + 4 > end) {
            return;
        }
        int type = (int) u32(data, p);
        p += 4;
        if (p + 4 > end) {
            return;
        }
        long mimeLength = u32(data, p);
        p += 4;
        if (mimeLength <= 0 || mimeLength > 1000 || p + mimeLength > end) {
            return;
        }
        String mime = new String(data, p, (int) mimeLength, StandardCharsets.ISO_8859_1);
        p += (int) mimeLength;
        if (p + 4 > end) {
            return;
        }
        long descriptionLength = u32(data, p);
        p += 4;
        if (descriptionLength > 10000 || p + descriptionLength > end) {
            return;
        }
        p += (int) descriptionLength;
        if (p + 16 > end) {
            return;
        }
        p += 16; // width, height, color depth, palette size
        if (p + 4 > end) {
            return;
        }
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
        coverType = type;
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
        if (image.length >= 2 && image[0] == 'B' && image[1] == 'M') {
            return "image/bmp";
        }
        return "image/jpeg";
    }

    private void parsePair(String value, boolean track) {
        int slash = value.indexOf('/');
        String first = slash >= 0 ? value.substring(0, slash) : value;
        int number = parseInt(first);
        if (track) {
            metadata.track = number;
            if (slash >= 0) {
                metadata.trackTotal = parseInt(value.substring(slash + 1));
            }
        } else {
            metadata.disc = number;
            if (slash >= 0) {
                metadata.discTotal = parseInt(value.substring(slash + 1));
            }
        }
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

    private static byte[] decodeBase64(String text) {
        int length = text.length();
        byte[] out = new byte[length * 3 / 4 + 4];
        int buffer = 0;
        int bits = 0;
        int written = 0;
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            int value;
            if (c >= 'A' && c <= 'Z') {
                value = c - 'A';
            } else if (c >= 'a' && c <= 'z') {
                value = c - 'a' + 26;
            } else if (c >= '0' && c <= '9') {
                value = c - '0' + 52;
            } else if (c == '+') {
                value = 62;
            } else if (c == '/') {
                value = 63;
            } else if (c == '=') {
                break;
            } else {
                continue;
            }
            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[written++] = (byte) (buffer >> bits);
                buffer &= (1 << bits) - 1;
            }
        }
        byte[] result = new byte[written];
        System.arraycopy(out, 0, result, 0, written);
        return result;
    }
}
