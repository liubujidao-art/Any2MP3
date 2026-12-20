package com.any2mp3.metadata;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Reader and audio decryptor for NetEase Cloud Music {@code .ncm} containers.
 *
 * <p>The format is a thin wrapper: an AES-protected RC4 key, an AES-protected
 * JSON metadata block, an optional cover frame and then the original MP3/FLAC
 * bytes obfuscated with a NetEase-specific key-box stream cipher. Everything is
 * processed locally and no network access is used.</p>
 */
public final class NcmFile {

    public interface ProgressListener {
        void onProgress(int percent, long processed, long total);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("conversion cancelled");
        }
    }

    private static final byte[] CORE_KEY = {
            0x68, 0x7A, 0x48, 0x52, 0x41, 0x6D, 0x73, 0x6F,
            0x35, 0x6B, 0x49, 0x6E, 0x62, 0x61, 0x78, 0x57
    };
    private static final byte[] MODIFY_KEY = {
            0x23, 0x31, 0x34, 0x6C, 0x6A, 0x6B, 0x5F, 0x21,
            0x5C, 0x5D, 0x26, 0x30, 0x55, 0x3C, 0x27, 0x28
    };
    private static final byte[] KEY_PREFIX = "neteasecloudmusic".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] META_PREFIX = "163 key(Don't modify):".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_KEY_BYTES = 4096;
    private static final int MAX_META_BYTES = 4 * 1024 * 1024;
    private static final int MAX_COVER_BYTES = 32 * 1024 * 1024;

    private final File file;
    private final long length;
    private final long audioOffset;
    private final byte[] keyBox;
    private final byte[] cover;
    private final String coverMime;
    private final AudioMetadata metadata;
    private final String innerFormat;

    private NcmFile(File file, long length, long audioOffset, byte[] keyBox,
                    byte[] cover, String innerFormat, AudioMetadata metadata) {
        this.file = file;
        this.length = length;
        this.audioOffset = audioOffset;
        this.keyBox = keyBox;
        this.cover = cover;
        this.coverMime = cover == null ? null : guessMime(cover);
        this.innerFormat = innerFormat;
        this.metadata = metadata;
    }

    public AudioMetadata metadata() {
        return metadata;
    }

    public byte[] cover() {
        return cover;
    }

    public String coverMime() {
        return coverMime;
    }

    /** "flac" or "mp3", from the NCM JSON; may be null when there is no JSON. */
    public String declaredFormat() {
        return innerFormat;
    }

    public long audioOffset() {
        return audioOffset;
    }

    public long audioLength() {
        return Math.max(0, length - audioOffset);
    }

    public static boolean isNcm(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (raf.length() < 8) {
                return false;
            }
            byte[] magic = new byte[8];
            raf.readFully(magic);
            return magic[0] == 'C' && magic[1] == 'T' && magic[2] == 'E' && magic[3] == 'N'
                    && magic[4] == 'F' && magic[5] == 'D' && magic[6] == 'A' && magic[7] == 'M';
        } catch (IOException e) {
            return false;
        }
    }

    public static NcmFile parse(File file) throws IOException {
        long length = file.length();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] magic = new byte[8];
            raf.readFully(magic);
            if (magic[0] != 'C' || magic[1] != 'T' || magic[2] != 'E' || magic[3] != 'N'
                    || magic[4] != 'F' || magic[5] != 'D' || magic[6] != 'A' || magic[7] != 'M') {
                throw new IOException("不是有效的 NCM 文件");
            }
            raf.skipBytes(2); // format version

            int keyLength = readIntLe(raf);
            if (keyLength <= 0 || keyLength > MAX_KEY_BYTES || raf.getFilePointer() + keyLength > length) {
                throw new IOException("NCM 密钥长度无效");
            }
            byte[] keyData = new byte[keyLength];
            raf.readFully(keyData);
            for (int i = 0; i < keyData.length; i++) {
                keyData[i] ^= 0x64;
            }
            byte[] keyPlain = aesDecrypt(CORE_KEY, keyData);
            if (!startsWith(keyPlain, KEY_PREFIX) || keyPlain.length <= 17) {
                throw new IOException("NCM 密钥解析失败");
            }
            byte[] keyBox = buildKeyBox(keyPlain, 17, keyPlain.length - 17);

            int metaLength = readIntLe(raf);
            AudioMetadata metadata = new AudioMetadata();
            String declaredFormat = null;
            if (metaLength > 0) {
                if (metaLength > MAX_META_BYTES || raf.getFilePointer() + metaLength > length) {
                    throw new IOException("NCM 元数据长度无效");
                }
                byte[] meta = new byte[metaLength];
                raf.readFully(meta);
                if (!parseMetadata(meta, metadata)) {
                    // A damaged/unknown metadata block must not prevent audio recovery.
                    metadata = new AudioMetadata();
                }
                declaredFormat = metadata.sourceFormat;
            }

            // 5 reserved bytes (CRC + flag), then the cover frame.
            if (raf.getFilePointer() + 5 > length) {
                throw new IOException("NCM 文件不完整");
            }
            raf.skipBytes(5);
            if (raf.getFilePointer() + 8 > length) {
                throw new IOException("NCM 封面信息不完整");
            }
            int coverFrameLength = readIntLe(raf);
            int coverDataLength = readIntLe(raf);
            if (coverDataLength < 0 || coverDataLength > MAX_COVER_BYTES
                    || raf.getFilePointer() + coverDataLength > length) {
                throw new IOException("NCM 封面长度无效");
            }
            byte[] cover = null;
            if (coverDataLength > 0) {
                cover = new byte[coverDataLength];
                raf.readFully(cover);
            }
            long skip = (long) coverFrameLength - coverDataLength;
            if (skip > 0) {
                long target = raf.getFilePointer() + skip;
                if (target <= length) {
                    raf.seek(target);
                }
            }
            long audioOffset = raf.getFilePointer();
            if (audioOffset >= length) {
                throw new IOException("NCM 文件中没有音频数据");
            }
            metadata.cover = cover;
            metadata.coverMime = cover == null ? null : guessMime(cover);
            metadata.durationMs = Math.max(metadata.durationMs, 0);
            return new NcmFile(file, length, audioOffset, keyBox, cover, declaredFormat, metadata);
        }
    }

    /**
     * Decrypts the audio payload to {@code output}. The cipher is position-based
     * with a 256-byte period, so a 64 KiB buffer is safe at any offset.
     */
    public void decryptAudioTo(File output, ProgressListener listener, CancelSignal cancel)
            throws IOException {
        long total = audioLength();
        long done = 0;
        long lastReport = 0;
        boolean success = false;
        try (RandomAccessFile in = new RandomAccessFile(file, "r");
             BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(output), 256 * 1024)) {
            in.seek(audioOffset);
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new CancelledException();
                }
                for (int i = 0; i < n; i++) {
                    int j = (i + 1) & 0xFF;
                    int index = (keyBox[j] + keyBox[(keyBox[j] + j) & 0xFF]) & 0xFF;
                    buffer[i] ^= keyBox[index];
                }
                out.write(buffer, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (listener != null && (now - lastReport >= 200 || done >= total)) {
                    lastReport = now;
                    int percent = total > 0 ? (int) Math.min(99, done * 100 / total) : 0;
                    listener.onProgress(percent, done, total);
                }
            }
            out.flush();
            success = true;
        } finally {
            if (!success && output != null) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
        if (listener != null) {
            listener.onProgress(100, total, total);
        }
    }

    /** Decrypts the first bytes of the payload to sniff the inner format. */
    public String detectInnerFormat() throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(audioOffset);
            byte[] b = new byte[16];
            int n = raf.read(b);
            if (n < 4) {
                return "unknown";
            }
            for (int i = 0; i < n; i++) {
                int j = (i + 1) & 0xFF;
                int index = (keyBox[j] + keyBox[(keyBox[j] + j) & 0xFF]) & 0xFF;
                b[i] ^= keyBox[index];
            }
            if (b[0] == 'f' && b[1] == 'L' && b[2] == 'a' && b[3] == 'C') {
                return "flac";
            }
            if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') {
                return "mp3";
            }
            if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) {
                return "mp3";
            }
            if (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') {
                return "ogg";
            }
            if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') {
                return "wav";
            }
            if (innerFormat != null) {
                return innerFormat.toLowerCase(Locale.ROOT);
            }
            return "unknown";
        }
    }

    private static boolean parseMetadata(byte[] raw, AudioMetadata metadata) {
        try {
            byte[] data = new byte[raw.length];
            for (int i = 0; i < raw.length; i++) {
                data[i] = (byte) (raw[i] ^ 0x63);
            }
            int start = 0;
            if (startsWith(data, META_PREFIX)) {
                start = META_PREFIX.length;
            } else {
                int colon = indexOf(data, (byte) ':');
                if (colon > 0 && colon < 64) {
                    start = colon + 1;
                }
            }
            while (start < data.length && (data[start] == '\r' || data[start] == '\n'
                    || data[start] == ' ' || data[start] == '\t' || data[start] == 0)) {
                start++;
            }
            int end = data.length;
            while (end > start && (data[end - 1] == 0 || data[end - 1] == '\r'
                    || data[end - 1] == '\n' || data[end - 1] == ' ')) {
                end--;
            }
            if (end <= start) {
                return false;
            }
            String base64 = new String(data, start, end - start, StandardCharsets.ISO_8859_1);
            byte[] cipherText = Base64Util.decode(base64);
            if (cipherText == null || cipherText.length == 0) {
                return false;
            }
            byte[] plain = aesDecrypt(MODIFY_KEY, cipherText);
            int jsonStart = indexOf(plain, (byte) '{');
            int jsonEnd = lastIndexOf(plain, (byte) '}');
            if (jsonStart < 0 || jsonEnd <= jsonStart) {
                return false;
            }
            String json = new String(plain, jsonStart, jsonEnd - jsonStart + 1, StandardCharsets.UTF_8);
            Map<String, Object> object = MiniJson.parseObject(json);
            if (object == null) {
                return false;
            }
            metadata.title = MiniJson.string(object, "musicName");
            if (metadata.title == null) {
                metadata.title = MiniJson.string(object, "name");
            }
            metadata.album = MiniJson.string(object, "album");
            metadata.artist = readArtists(object.get("artist"));
            metadata.albumArtist = MiniJson.string(object, "albumArtist");
            metadata.lyrics = MiniJson.string(object, "lyric");
            if (metadata.lyrics == null) {
                metadata.lyrics = MiniJson.string(object, "lyrics");
            }
            metadata.sourceFormat = MiniJson.string(object, "format");
            metadata.durationMs = MiniJson.number(object, "duration", 0);
            String year = MiniJson.string(object, "year");
            if (year != null) {
                metadata.year = year;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String readArtists(Object value) {
        if (!(value instanceof List)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Object item : (List<?>) value) {
            String name = null;
            if (item instanceof List && !((List<?>) item).isEmpty()) {
                Object first = ((List<?>) item).get(0);
                if (first != null) {
                    name = String.valueOf(first);
                }
            } else if (item instanceof String) {
                name = (String) item;
            }
            if (name != null && name.trim().length() > 0) {
                if (sb.length() > 0) {
                    sb.append('/');
                }
                sb.append(name.trim());
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static byte[] buildKeyBox(byte[] key, int keyOffset, int keyLength) {
        if (keyLength <= 0) {
            throw new IllegalArgumentException("empty NCM key");
        }
        byte[] box = new byte[256];
        for (int i = 0; i < 256; i++) {
            box[i] = (byte) i;
        }
        int c = 0;
        int last = 0;
        int offset = keyOffset;
        for (int i = 0; i < 256; i++) {
            int swap = box[i] & 0xFF;
            c = (swap + last + (key[offset] & 0xFF)) & 0xFF;
            offset++;
            if (offset >= keyOffset + keyLength) {
                offset = keyOffset;
            }
            box[i] = box[c];
            box[c] = (byte) swap;
            last = c;
        }
        return box;
    }

    private static byte[] aesDecrypt(byte[] key, byte[] data) throws IOException {
        if (data.length == 0 || data.length % 16 != 0) {
            throw new IOException("NCM AES 数据长度无效");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            byte[] plain = cipher.doFinal(data);
            int pad = plain[plain.length - 1] & 0xFF;
            if (pad >= 1 && pad <= 16 && pad <= plain.length) {
                boolean valid = true;
                for (int i = plain.length - pad; i < plain.length; i++) {
                    if ((plain[i] & 0xFF) != pad) {
                        valid = false;
                        break;
                    }
                }
                if (valid) {
                    byte[] trimmed = new byte[plain.length - pad];
                    System.arraycopy(plain, 0, trimmed, 0, trimmed.length);
                    return trimmed;
                }
            }
            return plain;
        } catch (GeneralSecurityException e) {
            throw new IOException("NCM AES 解密失败", e);
        }
    }

    private static int readIntLe(RandomAccessFile raf) throws IOException {
        int b0 = raf.readUnsignedByte();
        int b1 = raf.readUnsignedByte();
        int b2 = raf.readUnsignedByte();
        int b3 = raf.readUnsignedByte();
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] data, byte value) {
        for (int i = 0; i < data.length; i++) {
            if (data[i] == value) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, byte value) {
        for (int i = data.length - 1; i >= 0; i--) {
            if (data[i] == value) {
                return i;
            }
        }
        return -1;
    }

    private static String guessMime(byte[] image) {
        if (image.length >= 8 && (image[0] & 0xFF) == 0x89 && image[1] == 'P'
                && image[2] == 'N' && image[3] == 'G') {
            return "image/png";
        }
        if (image.length >= 2 && image[0] == 'B' && image[1] == 'M') {
            return "image/bmp";
        }
        return "image/jpeg";
    }
}
