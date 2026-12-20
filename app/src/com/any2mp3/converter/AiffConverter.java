package com.any2mp3.converter;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Streaming AIFF/AIFC -> MP3 converter. */
public final class AiffConverter {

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

    private AiffConverter() {
    }

    public static void convert(File input, File output, int bitrateKbps,
                               ProgressListener listener, CancelSignal cancel)
            throws IOException, CancelledException {
        AiffFile.Info info = AiffFile.parse(input);
        if (info.bitsPerSample != 8 && info.bitsPerSample != 16
                && info.bitsPerSample != 24 && info.bitsPerSample != 32
                && info.bitsPerSample != 64) {
            throw new IOException("暂不支持 " + info.bitsPerSample + " 位 AIFF");
        }
        if (!info.floatSamples && info.bitsPerSample == 64) {
            throw new IOException("暂不支持 64 位整数 PCM AIFF");
        }
        int bytesPerSample = info.bitsPerSample / 8;
        int frameBytes = info.channels * bytesPerSample;
        if (frameBytes <= 0) {
            throw new IOException("AIFF 声道参数无效");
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
            long remaining = Math.min(info.dataSize, Math.max(0, in.length() - info.dataOffset));
            long totalFrames = info.numFrames > 0
                    ? info.numFrames : Math.max(1, remaining / frameBytes);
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
                for (int i = 0; i < frames; i++) {
                    int frameStart = i * frameBytes;
                    for (int c = 0; c < info.channels; c++) {
                        int offset = frameStart + c * bytesPerSample;
                        int value;
                        if (info.floatSamples) {
                            long bits;
                            if (info.bitsPerSample == 32) {
                                bits = readU32(buffer, offset, info.littleEndian);
                                value = floatToShort(Float.intBitsToFloat((int) bits));
                            } else {
                                bits = readU64(buffer, offset, info.littleEndian);
                                value = floatToShort((float) Double.longBitsToDouble(bits));
                            }
                        } else if (info.bitsPerSample == 8) {
                            value = buffer[offset] << 8;
                        } else if (info.bitsPerSample == 16) {
                            value = read16(buffer, offset, info.littleEndian);
                        } else if (info.bitsPerSample == 24) {
                            int v = read24(buffer, offset, info.littleEndian);
                            if ((v & 0x800000) != 0) {
                                v |= 0xFF000000;
                            }
                            value = v >> 8;
                        } else {
                            value = read32(buffer, offset, info.littleEndian) >> 16;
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
                throw new IOException("AIFF 文件中没有音频数据");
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

    private static int read16(byte[] b, int off, boolean little) {
        return little
                ? (b[off] & 0xFF) | (b[off + 1] << 8)
                : (b[off] << 8) | (b[off + 1] & 0xFF);
    }

    private static int read24(byte[] b, int off, boolean little) {
        if (little) {
            return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16);
        }
        return (b[off] << 16) | ((b[off + 1] & 0xFF) << 8) | (b[off + 2] & 0xFF);
    }

    private static int read32(byte[] b, int off, boolean little) {
        if (little) {
            return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                    | ((b[off + 2] & 0xFF) << 16) | (b[off + 3] << 24);
        }
        return (b[off] << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static long readU32(byte[] b, int off, boolean little) {
        return read32(b, off, little) & 0xFFFFFFFFL;
    }

    private static long readU64(byte[] b, int off, boolean little) {
        long value = 0;
        if (little) {
            for (int i = 7; i >= 0; i--) {
                value = (value << 8) | (b[off + i] & 0xFFL);
            }
        } else {
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (b[off + i] & 0xFFL);
            }
        }
        return value;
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
