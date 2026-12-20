package com.any2mp3.test;

import com.any2mp3.FormatDetector;
import com.any2mp3.converter.AiffConverter;
import com.any2mp3.converter.FlacConverter;
import com.any2mp3.converter.LameMp3Encoder;
import com.any2mp3.converter.PcmPipeline;
import com.any2mp3.converter.WavConverter;
import com.any2mp3.metadata.AiffMetadataReader;
import com.any2mp3.metadata.AudioMetadata;
import com.any2mp3.metadata.FlacMetadataReader;
import com.any2mp3.metadata.Id3v23Writer;
import com.any2mp3.metadata.Id3v2Reader;
import com.any2mp3.metadata.Mp4MetadataReader;
import com.any2mp3.metadata.NcmFile;
import com.any2mp3.metadata.OggMetadataReader;
import com.any2mp3.metadata.WavMetadataReader;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Desktop regression harness for every pure-Java piece of Any2MP3. Android
 * MediaCodec glue is compile-checked by the APK build and exercised on device.
 */
public final class TestHarness {

    private static final byte[] CORE_KEY = {
            0x68, 0x7A, 0x48, 0x52, 0x41, 0x6D, 0x73, 0x6F,
            0x35, 0x6B, 0x49, 0x6E, 0x62, 0x61, 0x78, 0x57
    };
    private static final byte[] MODIFY_KEY = {
            0x23, 0x31, 0x34, 0x6C, 0x6A, 0x6B, 0x5F, 0x21,
            0x5C, 0x5D, 0x26, 0x30, 0x55, 0x3C, 0x27, 0x28
    };

    private static File testdata;
    private static File outDir;
    private static int passed;
    private static int failed;
    private static int coverLength;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: TestHarness <testdata> <outdir>");
            System.exit(2);
        }
        testdata = new File(args[0]);
        outDir = new File(args[1]);
        coverLength = (int) new File(testdata, "cover.jpg").length();
        //noinspection ResultOfMethodCallIgnored
        outDir.mkdirs();

        testFormatDetection();
        testFlacMetadata();
        testMp3Metadata();
        testOggMetadata();
        testWavMetadata();
        testMp4Metadata();
        testFlacConversionAndId3();
        testWavConversion();
        testAiff();
        testPcmResampler();
        testNcm("flac", new File(testdata, "flac/test.flac"));
        testNcm("mp3", new File(testdata, "test.mp3"));
        testChineseTagRoundtrip();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testFormatDetection() throws Exception {
        check("detect flac", "flac".equals(FormatDetector.detect(new File(testdata, "flac/test.flac"))));
        check("detect mp3", "mp3".equals(FormatDetector.detect(new File(testdata, "test.mp3"))));
        check("detect ogg", "ogg".equals(FormatDetector.detect(new File(testdata, "test.ogg"))));
        check("detect wav", "wav".equals(FormatDetector.detect(new File(testdata, "test.wav"))));
        check("detect m4a", "m4a".equals(FormatDetector.detect(new File(testdata, "test.m4a"))));
    }

    private static void testFlacMetadata() throws Exception {
        AudioMetadata m = FlacMetadataReader.read(new File(testdata, "flac/test.flac"));
        check("flac title", m.title != null);
        check("flac cover", m.hasCover() && m.cover.length == coverLength);
        check("flac lyrics", m.hasLyrics());
        check("flac sample rate", m.sampleRate == 44100);
        check("flac channels", m.channels == 2);
    }

    private static void testMp3Metadata() throws Exception {
        AudioMetadata m = Id3v2Reader.read(new File(testdata, "test.mp3"));
        check("mp3 title", "Test Song".equals(m.title));
        check("mp3 artist", "Test Artist".equals(m.artist));
        check("mp3 album", "Test Album".equals(m.album));
        check("mp3 album artist", "Various Artists".equals(m.albumArtist));
        check("mp3 composer", "Test Composer".equals(m.composer));
        check("mp3 genre", "Pop".equals(m.genre));
        check("mp3 year", "2024".equals(m.year));
        check("mp3 track", m.track == 3 && m.trackTotal == 12);
        check("mp3 disc", m.disc == 1 && m.discTotal == 2);
        check("mp3 comment", "Test comment".equals(m.comment));
        check("mp3 cover", m.hasCover() && m.cover.length == coverLength);
        check("mp3 lyrics", m.hasLyrics() && m.lyrics.contains("First line"));
    }

    private static void testOggMetadata() throws Exception {
        AudioMetadata m = OggMetadataReader.read(new File(testdata, "test.ogg"));
        check("ogg title", "Test Song".equals(m.title));
        check("ogg artist", "Test Artist".equals(m.artist));
        check("ogg album", "Test Album".equals(m.album));
        check("ogg track", m.track == 7 && m.trackTotal == 12);
        check("ogg cover", m.hasCover() && m.cover.length == coverLength);
        check("ogg lyrics", m.hasLyrics() && m.lyrics.contains("First line"));

        AudioMetadata opus = OggMetadataReader.read(new File(testdata, "test.opus"));
        check("opus title", "Test Song".equals(opus.title));
        check("opus cover", opus.hasCover() && opus.cover.length == coverLength);
        check("opus lyrics", opus.hasLyrics());
        check("opus sample rate", opus.sampleRate == 48000);
    }

    private static void testWavMetadata() throws Exception {
        AudioMetadata m = WavMetadataReader.read(new File(testdata, "test.wav"));
        check("wav title (id3)", "Test Song".equals(m.title));
        check("wav artist", "Test Artist".equals(m.artist));
        check("wav cover (id3)", m.hasCover() && m.cover.length == coverLength);
        check("wav lyrics (id3)", m.hasLyrics());
        check("wav info genre", "Jazz".equals(m.genre));
        check("wav rate", m.sampleRate == 44100);
    }

    private static void testMp4Metadata() throws Exception {
        AudioMetadata m = Mp4MetadataReader.read(new File(testdata, "test.m4a"));
        check("m4a title", m.title != null);
        check("m4a cover", m.hasCover());
        check("m4a lyrics", m.hasLyrics());
    }

    private static void testFlacConversionAndId3() throws Exception {
        File raw = new File(outDir, "from-flac.mp3");
        FlacConverter.convert(new File(testdata, "flac/test.flac"), raw, 192, null, null);
        check("flac->mp3 size", raw.length() > 20000);

        AudioMetadata source = FlacMetadataReader.read(new File(testdata, "flac/test.flac"));
        File tagged = new File(outDir, "from-flac-tagged.mp3");
        Id3v23Writer.write(raw, tagged, source, "fallback");
        AudioMetadata readBack = Id3v2Reader.read(tagged);
        check("id3 roundtrip title", source.title == null || source.title.equals(readBack.title));
        check("id3 roundtrip cover", readBack.hasCover() && Arrays.equals(source.cover, readBack.cover));
        check("id3 roundtrip lyrics", readBack.hasLyrics());
    }

    private static void testWavConversion() throws Exception {
        File raw = new File(outDir, "from-wav.mp3");
        WavConverter.convert(new File(testdata, "test.wav"), raw, 192, null, null);
        check("wav->mp3 size", raw.length() > 20000);
        File raw24 = new File(outDir, "from-wav24.mp3");
        WavConverter.convert(new File(testdata, "test24.wav"), raw24, 192, null, null);
        check("wav24->mp3 size", raw24.length() > 20000);
        File rawFloat = new File(outDir, "from-wavfloat.mp3");
        WavConverter.convert(new File(testdata, "testfloat.wav"), rawFloat, 192, null, null);
        check("wavfloat->mp3 size", rawFloat.length() > 20000);
    }

    private static void testAiff() throws Exception {
        AudioMetadata meta = AiffMetadataReader.read(new File(testdata, "test.aiff"));
        check("aiff rate", meta.sampleRate == 44100);
        check("aiff channels", meta.channels == 2);
        File raw = new File(outDir, "from-aiff.mp3");
        AiffConverter.convert(new File(testdata, "test.aiff"), raw, 192, null, null);
        check("aiff->mp3 size", raw.length() > 20000);
        File rawSowt = new File(outDir, "from-aiff-sowt.mp3");
        AiffConverter.convert(new File(testdata, "test-sowt.aiff"), rawSowt, 192, null, null);
        check("aiff-sowt->mp3 size", rawSowt.length() > 20000);
        File rawFloat = new File(outDir, "from-aiff-float.mp3");
        AiffConverter.convert(new File(testdata, "testfloat.aiff"), rawFloat, 192, null, null);
        check("aiff-float->mp3 size", rawFloat.length() > 20000);
        AudioMetadata metaSowt = AiffMetadataReader.read(new File(testdata, "test-sowt.aiff"));
        check("aiff-sowt rate", metaSowt.sampleRate == 44100);
    }

    private static void testPcmResampler() throws Exception {
        File out = new File(outDir, "pipeline-96k.mp3");
        try (OutputStream fos = new BufferedOutputStream(new FileOutputStream(out))) {
            PcmPipeline pipeline = new PcmPipeline(96000, 2, 192, fos);
            short[] pcm = new short[960 * 2];
            for (int block = 0; block < 300; block++) {
                for (int i = 0; i < 960; i++) {
                    double t = (block * 960 + i) / 96000.0;
                    short v = (short) (Math.sin(2 * Math.PI * 440 * t) * 8000);
                    pcm[i * 2] = v;
                    pcm[i * 2 + 1] = v;
                }
                pipeline.write(pcm, 960);
            }
            pipeline.finish();
        }
        check("96k pipeline size", out.length() > 5000);
    }

    private static void testChineseTagRoundtrip() throws Exception {
        File raw = new File(outDir, "chinese-raw.mp3");
        LameMp3Encoder encoder = new LameMp3Encoder(44100, 1, 128, 2);
        byte[] mp3 = new byte[128 * 1024];
        short[] pcm = new short[4410];
        try (FileOutputStream fos = new FileOutputStream(raw)) {
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = (short) (Math.sin(2 * Math.PI * 440 * i / 44100.0) * 8000);
            }
            int n = encoder.encode(pcm, 0, pcm.length, mp3);
            if (n > 0) {
                fos.write(mp3, 0, n);
            }
            n = encoder.flush(mp3);
            if (n > 0) {
                fos.write(mp3, 0, n);
            }
        }
        encoder.close();

        AudioMetadata meta = new AudioMetadata();
        meta.title = "中文标题 😀";
        meta.artist = "测试歌手";
        meta.album = "测试专辑";
        meta.lyrics = "[00:00.00]中文歌词第一行\n[00:01.00]中文歌词第二行";
        meta.cover = Files.readAllBytes(new File(testdata, "cover.jpg").toPath());
        meta.coverMime = "image/jpeg";
        File tagged = new File(outDir, "chinese-tagged.mp3");
        Id3v23Writer.write(raw, tagged, meta, "fallback");
        AudioMetadata readBack = Id3v2Reader.read(tagged);
        check("chinese title", "中文标题 😀".equals(readBack.title));
        check("chinese artist", "测试歌手".equals(readBack.artist));
        check("chinese lyrics", readBack.lyrics != null && readBack.lyrics.contains("中文歌词第二行"));
        check("chinese cover", readBack.hasCover() && readBack.cover.length == coverLength);
    }

    private static void testNcm(String innerFormat, File sourceAudio) throws Exception {
        byte[] cover = Files.readAllBytes(new File(testdata, "cover.jpg").toPath());
        String json = "{\"musicName\":\"NCM 测试歌曲\",\"album\":\"NCM 专辑\","
                + "\"artist\":[[\"NCM 歌手\",1],[\"第二歌手\",2]],"
                + "\"format\":\"" + innerFormat + "\",\"duration\":4000,"
                + "\"lyric\":\"[00:00.00]NCM 歌词\"}";
        File ncm = new File(outDir, "synthetic-" + innerFormat + ".ncm");
        buildNcm(sourceAudio, cover, json, ncm);

        check("ncm detect " + innerFormat, "ncm".equals(FormatDetector.detect(ncm)));
        NcmFile parsed = NcmFile.parse(ncm);
        check("ncm title " + innerFormat, "NCM 测试歌曲".equals(parsed.metadata().title));
        check("ncm artist " + innerFormat, "NCM 歌手/第二歌手".equals(parsed.metadata().artist));
        check("ncm album " + innerFormat, "NCM 专辑".equals(parsed.metadata().album));
        check("ncm lyrics " + innerFormat, parsed.metadata().hasLyrics());
        check("ncm cover " + innerFormat, parsed.cover() != null && parsed.cover().length == coverLength);
        check("ncm inner format " + innerFormat, innerFormat.equals(parsed.detectInnerFormat()));

        File noMeta = new File(outDir, "synthetic-no-meta-" + innerFormat + ".ncm");
        buildNcm(sourceAudio, cover, null, noMeta);
        NcmFile noMetaFile = NcmFile.parse(noMeta);
        check("ncm no-meta inner " + innerFormat, innerFormat.equals(noMetaFile.detectInnerFormat()));
        check("ncm no-meta title " + innerFormat, noMetaFile.metadata().title == null);

        File decrypted = new File(outDir, "decrypted-" + innerFormat + ".bin");
        parsed.decryptAudioTo(decrypted, null, null);
        byte[] expected = Files.readAllBytes(sourceAudio.toPath());
        byte[] actual = Files.readAllBytes(decrypted.toPath());
        check("ncm decrypt bytes " + innerFormat, Arrays.equals(expected, actual));

        if ("flac".equals(innerFormat)) {
            AudioMetadata inner = FlacMetadataReader.read(decrypted);
            check("ncm inner flac cover", inner.hasCover());
            File mp3 = new File(outDir, "from-ncm.flac.mp3");
            FlacConverter.convert(decrypted, mp3, 192, null, null);
            check("ncm flac->mp3 size", mp3.length() > 20000);
        }
    }

    private static void buildNcm(File audio, byte[] cover, String json, File output) throws Exception {
        byte[] key = new byte[32];
        new SecureRandom(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}).nextBytes(key);
        byte[] keyPlain = concat("neteasecloudmusic".getBytes(StandardCharsets.US_ASCII), key);
        byte[] keyCipher = aesEncrypt(CORE_KEY, keyPlain);
        for (int i = 0; i < keyCipher.length; i++) {
            keyCipher[i] ^= 0x64;
        }

        byte[] metaText = null;
        if (json != null) {
            byte[] metaPlain = concat("music:".getBytes(StandardCharsets.UTF_8),
                    json.getBytes(StandardCharsets.UTF_8));
            byte[] metaCipher = aesEncrypt(MODIFY_KEY, metaPlain);
            metaText = concat("163 key(Don't modify):".getBytes(StandardCharsets.US_ASCII),
                    base64(metaCipher).getBytes(StandardCharsets.US_ASCII));
            for (int i = 0; i < metaText.length; i++) {
                metaText[i] ^= 0x63;
            }
        }

        byte[] keyBox = buildKeyBox(key);
        byte[] audioBytes = Files.readAllBytes(audio.toPath());
        for (int i = 0; i < audioBytes.length; i++) {
            int j = (i + 1) & 0xFF;
            int index = (keyBox[j] + keyBox[(keyBox[j] + j) & 0xFF]) & 0xFF;
            audioBytes[i] ^= keyBox[index];
        }

        int padding = 16;
        int frameLength = cover.length + padding;
        try (FileOutputStream fos = new FileOutputStream(output)) {
            fos.write("CTENFDAM".getBytes(StandardCharsets.US_ASCII));
            fos.write(0x01);
            fos.write(0x70);
            writeLe32(fos, keyCipher.length);
            fos.write(keyCipher);
            writeLe32(fos, metaText == null ? 0 : metaText.length);
            if (metaText != null) {
                fos.write(metaText);
            }
            fos.write(new byte[5]);
            writeLe32(fos, frameLength);
            writeLe32(fos, cover.length);
            fos.write(cover);
            fos.write(new byte[padding]);
            fos.write(audioBytes);
        }
    }

    private static byte[] buildKeyBox(byte[] key) {
        byte[] box = new byte[256];
        for (int i = 0; i < 256; i++) {
            box[i] = (byte) i;
        }
        int c = 0;
        int last = 0;
        int offset = 0;
        for (int i = 0; i < 256; i++) {
            int swap = box[i] & 0xFF;
            c = (swap + last + (key[offset] & 0xFF)) & 0xFF;
            offset = (offset + 1) % key.length;
            box[i] = box[c];
            box[c] = (byte) swap;
            last = c;
        }
        return box;
    }

    private static byte[] aesEncrypt(byte[] key, byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
        return cipher.doFinal(data);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String base64(byte[] data) {
        final String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            sb.append(alphabet.charAt(b0 >> 2));
            sb.append(alphabet.charAt(((b0 & 0x03) << 4) | (b1 >> 4)));
            sb.append(i + 1 < data.length
                    ? alphabet.charAt(((b1 & 0x0F) << 2) | (b2 >> 6)) : '=');
            sb.append(i + 2 < data.length ? alphabet.charAt(b2 & 0x3F) : '=');
        }
        return sb.toString();
    }

    private static void writeLe32(OutputStream out, int value) throws IOException {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }
}
