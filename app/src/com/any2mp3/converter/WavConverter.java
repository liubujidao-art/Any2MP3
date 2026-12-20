package com.any2mp3.converter;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Streaming WAV -> MP3 converter. Supports PCM 8/16/24/32-bit, IEEE float
 * 32/64-bit and WAVE_FORMAT_EXTENSIBLE, with channel downmix and resampling via
 * {@link PcmPipeline}.
 */
public final class WavConverter {

    public interface ProgressListener {
        void onProgress(int percent, long processedFrames, long totalFrames);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("conversion cancelled");
        }
    }

    private WavConverter() {
    }

    public static void convert(File input, File output, int bitrateKbps,
                               ProgressListener listener, CancelSignal cancel)
            throws IOException, CancelledException {
        WavFile.Info info = WavFile.parse(input);
        boolean pcm = info.formatTag == 1;
        boolean ieeeFloat = info.formatTag == 3;
        if (!pcm && !ieeeFloat) {
            throw new IOException("暂不支持该 WAV 编码：" + info.compression);
        }
        if (info.bitsPerSample != 8 && info.bitsPerSample != 16
                && info.bitsPerSample != 24 && info.bitsPerSample != 32
                && info.bitsPerSample != 64) {
            throw new IOException("暂不支持 " + info.bitsPerSample + " 位 WAV");
        }
        if (pcm && info.bitsPerSample == 64) {
            throw new IOException("暂不支持 64 位整数 PCM WAV");
        }

        int bytesPerSample = info.bitsPerSample / 8;
        int frameBytes = info.blockAlign > 0
                ? info.blockAlign : info.channels * bytesPerSample;
        if (frameBytes <= 0 || frameBytes < info.channels * bytesPerSample) {
            throw new IOException("WAV 帧对齐参数无效");
        }

        BufferedOutputStream out = null;
        PcmPipeline pipeline = null;
        boolean success = false;
        try (RandomAccessFile in = new RandomAccessFile(input, "r")) {
            in.seek(info.dataOffset);
            out = new BufferedOutputStream(new FileOutputStream(output), 256 * 1024);
            pipeline = new PcmPipeline(info.sampleRate, info.channels, bitrateKbps, out);

            int framesPerChunk = 8192;
            byte[] buffer = new byte[framesPerChunk * frameBytes];
            short[] pcmSamples = new short[framesPerChunk * info.channels];
            long remaining = info.dataSize;
            long totalFrames = info.totalFrames > 0
                    ? info.totalFrames : Math.max(1, info.dataSize / frameBytes);
            long processedFrames = 0;
            long lastReport = 0;

            while (remaining >= frameBytes) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new CancelledException();
                }
                int want = (int) Math.min(remaining, buffer.length);
                want -= want % frameBytes;
                if (want <= 0) {
                    break;
                }
                int read = in.read(buffer, 0, want);
                if (read <= 0) {
                    break;
                }
                int frames = read / frameBytes;
                if (frames <= 0) {
                    break;
                }
                int sampleCount = frames * info.channels;
                for (int i = 0; i < frames; i++) {
                    int frameStart = i * frameBytes;
                    for (int c = 0; c < info.channels; c++) {
                        int offset = frameStart + c * bytesPerSample;
                        int value;
                        if (ieeeFloat) {
                            if (info.bitsPerSample == 32) {
                                int bits = (buffer[offset] & 0xFF)
                                        | ((buffer[offset + 1] & 0xFF) << 8)
                                        | ((buffer[offset + 2] & 0xFF) << 16)
                                        | ((buffer[offset + 3] & 0xFF) << 24);
                                float f = Float.intBitsToFloat(bits);
                                value = floatToShort(f);
                            } else {
                                long bits = (buffer[offset] & 0xFFL)
                                        | ((buffer[offset + 1] & 0xFFL) << 8)
                                        | ((buffer[offset + 2] & 0xFFL) << 16)
                                        | ((buffer[offset + 3] & 0xFFL) << 24)
                                        | ((buffer[offset + 4] & 0xFFL) << 32)
                                        | ((buffer[offset + 5] & 0xFFL) << 40)
                                        | ((buffer[offset + 6] & 0xFFL) << 48)
                                        | ((buffer[offset + 7] & 0xFFL) << 56);
                                value = floatToShort((float) Double.longBitsToDouble(bits));
                            }
                        } else if (info.bitsPerSample == 8) {
                            value = ((buffer[offset] & 0xFF) - 128) << 8;
                        } else if (info.bitsPerSample == 16) {
                            value = (buffer[offset] & 0xFF) | ((buffer[offset + 1] & 0xFF) << 8);
                        } else if (info.bitsPerSample == 24) {
                            value = (buffer[offset] & 0xFF)
                                    | ((buffer[offset + 1] & 0xFF) << 8)
                                    | ((buffer[offset + 2] & 0xFF) << 16);
                            if ((value & 0x800000) != 0) {
                                value |= 0xFF000000;
                            }
                            value >>= 8;
                        } else {
                            value = (buffer[offset] & 0xFF)
                                    | ((buffer[offset + 1] & 0xFF) << 8)
                                    | ((buffer[offset + 2] & 0xFF) << 16)
                                    | (buffer[offset + 3] << 24);
                            value >>= 16;
                        }
                        pcmSamples[i * info.channels + c] = (short) value;
                    }
                }
                pipeline.write(pcmSamples, frames);
                processedFrames += frames;
                remaining -= read;
                long now = System.currentTimeMillis();
                if (listener != null && (now - lastReport >= 250 || remaining < frameBytes)) {
                    lastReport = now;
                    int percent = totalFrames > 0
                            ? (int) Math.min(99, processedFrames * 100 / totalFrames) : 0;
                    listener.onProgress(percent, processedFrames, totalFrames);
                }
            }

            if (processedFrames <= 0) {
                throw new IOException("WAV 文件中没有音频数据");
            }
            pipeline.finish();
            pipeline = null;
            out.flush();
            out.close();
            out = null;
            success = true;
            if (listener != null) {
                listener.onProgress(100, processedFrames, totalFrames);
            }
        } finally {
            if (pipeline != null) {
                pipeline.close();
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
            if (!success) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
    }

    private static int floatToShort(float value) {
        if (value > 1f) {
            value = 1f;
        } else if (value < -1f) {
            value = -1f;
        }
        int v = Math.round(value * 32767f);
        return Math.max(-32768, Math.min(32767, v));
    }
}
