package com.any2mp3.converter;

import java.io.BufferedOutputStream;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Streaming FLAC to MP3 conversion: pure-Java FLAC decoding, optional stereo
 * downmix, 24/20/12/8-bit to 16-bit conversion, integer decimation for
 * 88.2/96/176.4/192 kHz sources, and LAME encoding via jump3r.
 *
 * <p>No Android APIs are used here, so the exact same pipeline is exercised by
 * the desktop regression harness.</p>
 */
public final class FlacConverter {

    public interface ProgressListener {
        void onProgress(int percent, long processedSamples, long totalSamples);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static final class CancelledException extends Exception {
        public CancelledException() {
            super("conversion cancelled");
        }
    }

    private static final int MAX_BLOCK = 65536;

    private FlacConverter() {
    }

    public static void convert(File input, File output, int bitrateKbps,
                               ProgressListener listener, CancelSignal cancel)
            throws IOException, CancelledException {
        FlacDecoder decoder = new FlacDecoder(
                new BufferedInputStream(new FileInputStream(input), 256 * 1024));
        BufferedOutputStream out = null;
        LameMp3Encoder encoder = null;
        boolean success = false;
        try {
            FlacStreamInfo info = decoder.readStreamInfo();
            int outChannels = info.channels >= 2 ? 2 : 1;
            int outRate = targetSampleRate(info.sampleRate);
            int factor = info.sampleRate / outRate;

            encoder = new LameMp3Encoder(outRate, outChannels, bitrateKbps, 2);
            out = new BufferedOutputStream(new FileOutputStream(output), 256 * 1024);

            byte[] mp3Buffer = new byte[256 * 1024];
            short[] pcm = new short[MAX_BLOCK * 2 + 8];
            int[] mixed = new int[2];
            long total = info.totalSamples;
            long processed = 0;
            long lastReport = 0;
            long accLeft = 0;
            long accRight = 0;
            int accCount = 0;
            int channels = info.channels;
            int bitsPerSample = info.bitsPerSample;

            while (decoder.decodeNextFrame()) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new CancelledException();
                }
                int frames = decoder.getFrameSamples();
                int[][] data = decoder.getChannelData();
                int written = 0;
                for (int i = 0; i < frames; i++) {
                    downmix(data, i, channels, mixed);
                    int left = to16(mixed[0], bitsPerSample);
                    int right = to16(mixed[1], bitsPerSample);
                    if (factor == 1) {
                        pcm[written++] = (short) left;
                        if (outChannels == 2) {
                            pcm[written++] = (short) right;
                        }
                    } else {
                        accLeft += left;
                        if (outChannels == 2) {
                            accRight += right;
                        }
                        if (++accCount == factor) {
                            pcm[written++] = (short) (accLeft / factor);
                            if (outChannels == 2) {
                                pcm[written++] = (short) (accRight / factor);
                            }
                            accLeft = 0;
                            accRight = 0;
                            accCount = 0;
                        }
                    }
                }
                if (written > 0) {
                    int bytes = encoder.encode(pcm, 0, written, mp3Buffer);
                    if (bytes > 0) {
                        out.write(mp3Buffer, 0, bytes);
                    }
                }
                processed += frames;
                long now = System.currentTimeMillis();
                if (listener != null
                        && (now - lastReport >= 250 || (total > 0 && processed >= total))) {
                    lastReport = now;
                    int percent = total > 0
                            ? (int) Math.min(99, processed * 100 / total)
                            : 0;
                    listener.onProgress(percent, processed, total);
                }
            }

            if (processed <= 0) {
                throw new IOException("未解码出音频数据");
            }
            int tail = encoder.flush(mp3Buffer);
            if (tail > 0) {
                out.write(mp3Buffer, 0, tail);
            }
            out.flush();
            encoder.close();
            encoder = null;
            success = true;
            if (listener != null) {
                listener.onProgress(100, total > 0 ? total : processed, total);
            }
        } finally {
            if (encoder != null) {
                try {
                    encoder.close();
                } catch (Exception ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
            decoder.close();
            if (!success) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
    }

    /**
     * LAME's Java port only accepts the standard MPEG sample rates. High-rate
     * FLAC is decimated by an integer factor (simple box filter).
     */
    public static int targetSampleRate(int sampleRate) throws IOException {
        switch (sampleRate) {
            case 8000:
            case 11025:
            case 12000:
            case 16000:
            case 22050:
            case 24000:
            case 32000:
            case 44100:
            case 48000:
                return sampleRate;
            case 88200:
            case 96000:
                return sampleRate / 2;
            case 176400:
            case 192000:
                return sampleRate / 4;
            default:
                throw new IOException("暂不支持 " + sampleRate
                        + " Hz 的 FLAC（支持 8–48 kHz，以及 88.2/96/176.4/192 kHz）");
        }
    }

    private static void downmix(int[][] data, int index, int channels, int[] out) {
        int v0 = data[0][index];
        int v1 = channels > 1 ? data[1][index] : v0;
        int left;
        int right;
        switch (channels) {
            case 1:
                left = v0;
                right = v0;
                break;
            case 2:
                left = v0;
                right = v1;
                break;
            case 3: { // FL FR FC
                int center = mul707(data[2][index]);
                left = v0 + center;
                right = v1 + center;
                break;
            }
            case 4: { // FL FR BL BR
                left = v0 + mul707(data[2][index]);
                right = v1 + mul707(data[3][index]);
                break;
            }
            case 5: { // FL FR FC BL BR
                int center = mul707(data[2][index]);
                left = v0 + center + mul707(data[3][index]);
                right = v1 + center + mul707(data[4][index]);
                break;
            }
            case 6: { // FL FR FC LFE BL BR
                int center = mul707(data[2][index]);
                int lfe = mul50(data[3][index]);
                left = v0 + center + lfe + mul707(data[4][index]);
                right = v1 + center + lfe + mul707(data[5][index]);
                break;
            }
            case 7: { // FL FR FC LFE BC SL SR
                int center = mul707(data[2][index]);
                int lfe = mul50(data[3][index]);
                int back = mul707(data[4][index]);
                left = v0 + center + lfe + back + mul707(data[5][index]);
                right = v1 + center + lfe + back + mul707(data[6][index]);
                break;
            }
            case 8: { // FL FR FC LFE BL BR SL SR
                int center = mul707(data[2][index]);
                int lfe = mul50(data[3][index]);
                left = v0 + center + lfe + mul707(data[4][index]) + mul707(data[6][index]);
                right = v1 + center + lfe + mul707(data[5][index]) + mul707(data[7][index]);
                break;
            }
            default:
                left = v0;
                right = v1;
                break;
        }
        out[0] = left;
        out[1] = right;
    }

    private static int mul707(int value) {
        return (value * 2896) >> 12;
    }

    private static int mul50(int value) {
        return value >> 1;
    }

    private static int to16(int value, int bitsPerSample) {
        if (bitsPerSample > 16) {
            int shift = bitsPerSample - 16;
            value = (value + (1 << (shift - 1))) >> shift;
        } else if (bitsPerSample < 16) {
            value <<= 16 - bitsPerSample;
        }
        if (value > 32767) {
            return 32767;
        }
        if (value < -32768) {
            return -32768;
        }
        return value;
    }
}
