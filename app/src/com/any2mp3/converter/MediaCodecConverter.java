package com.any2mp3.converter;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * Decodes any audio track that the device's MediaExtractor/MediaCodec supports
 * (MP3, AAC/M4A, Vorbis, Opus, AMR, WMA, ...) and feeds it to LAME through the
 * resampling/downmix pipeline.
 */
public final class MediaCodecConverter {

    public interface ProgressListener {
        void onProgress(int percent, long processedUs, long totalUs);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("conversion cancelled");
        }
    }

    private MediaCodecConverter() {
    }

    public static void convert(File input, File output, int bitrateKbps,
                               ProgressListener listener, CancelSignal cancel)
            throws IOException, CancelledException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        BufferedOutputStream out = null;
        PcmPipeline pipeline = null;
        boolean success = false;
        try {
            extractor.setDataSource(input.getAbsolutePath());
            int trackIndex = -1;
            MediaFormat inputFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) {
                    continue;
                }
                if (trackIndex < 0) {
                    trackIndex = i;
                    inputFormat = f;
                }
            }
            if (trackIndex < 0 || inputFormat == null) {
                throw new IOException("文件中没有可用的音频轨道");
            }
            extractor.selectTrack(trackIndex);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                throw new IOException("无法识别音频编码");
            }
            try {
                codec = MediaCodec.createDecoderByType(mime);
            } catch (Exception e) {
                throw new IOException("设备没有可用于 " + mime + " 的解码器", e);
            }
            codec.configure(inputFormat, null, null, 0);
            codec.start();

            long durationUs = readDurationUs(inputFormat, input);
            out = new BufferedOutputStream(new FileOutputStream(output), 256 * 1024);
            short[] pcm = new short[16 * 1024];
            float[] floats = new float[16 * 1024];
            byte[] bytes = new byte[16 * 1024];

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int idleLoops = 0;
            long lastReport = 0L;
            int currentRate = -1;
            int currentChannels = -1;
            int currentEncoding = AudioFormat.ENCODING_PCM_16BIT;

            while (!outputDone) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new CancelledException();
                }

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        int sampleSize = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, sampleSize,
                                    extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    int newRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    int newChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    int newEncoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            : AudioFormat.ENCODING_PCM_16BIT;
                    if (pipeline != null && (newRate != currentRate
                            || newChannels != currentChannels || newEncoding != currentEncoding)) {
                        throw new IOException("音频流参数在中途发生变化，暂不支持");
                    }
                    currentRate = newRate;
                    currentChannels = newChannels;
                    currentEncoding = newEncoding;
                    idleLoops = 0;
                } else if (outIndex >= 0) {
                    idleLoops = 0;
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0) {
                        if (pipeline == null) {
                            MediaFormat of = codec.getOutputFormat();
                            currentRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            currentChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                            currentEncoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                    ? of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                    : AudioFormat.ENCODING_PCM_16BIT;
                            if (currentChannels <= 0 || currentChannels > 8) {
                                throw new IOException("不支持的声道数：" + currentChannels);
                            }
                            pipeline = new PcmPipeline(currentRate, currentChannels,
                                    bitrateKbps, out);
                        }

                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        outBuf.order(ByteOrder.LITTLE_ENDIAN);

                        int sampleCount;
                        if (currentEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            int floatCount = info.size / 4;
                            if (floats.length < floatCount) {
                                floats = new float[floatCount];
                            }
                            if (pcm.length < floatCount) {
                                pcm = new short[floatCount];
                            }
                            FloatBuffer fb = outBuf.asFloatBuffer();
                            fb.get(floats, 0, floatCount);
                            for (int i = 0; i < floatCount; i++) {
                                pcm[i] = floatToShort(floats[i]);
                            }
                            sampleCount = floatCount;
                        } else if (currentEncoding == AudioFormat.ENCODING_PCM_8BIT) {
                            int byteCount = info.size;
                            if (bytes.length < byteCount) {
                                bytes = new byte[byteCount];
                            }
                            if (pcm.length < byteCount) {
                                pcm = new short[byteCount];
                            }
                            outBuf.get(bytes, 0, byteCount);
                            for (int i = 0; i < byteCount; i++) {
                                pcm[i] = (short) (((bytes[i] & 0xFF) - 128) << 8);
                            }
                            sampleCount = byteCount;
                        } else if (currentEncoding == 22) {
                            // AudioFormat.ENCODING_PCM_32BIT (API 31)
                            int intCount = info.size / 4;
                            if (pcm.length < intCount) {
                                pcm = new short[intCount];
                            }
                            for (int i = 0; i < intCount; i++) {
                                int v = outBuf.getInt();
                                pcm[i] = (short) (v >> 16);
                            }
                            sampleCount = intCount;
                        } else if (currentEncoding == 21) {
                            // AudioFormat.ENCODING_PCM_24BIT_PACKED (API 31)
                            int byteCount = info.size;
                            if (bytes.length < byteCount) {
                                bytes = new byte[byteCount];
                            }
                            outBuf.get(bytes, 0, byteCount);
                            int frameCount = byteCount / 3;
                            if (pcm.length < frameCount) {
                                pcm = new short[frameCount];
                            }
                            for (int i = 0; i < frameCount; i++) {
                                int p = i * 3;
                                int v = (bytes[p] & 0xFF) | ((bytes[p + 1] & 0xFF) << 8)
                                        | ((bytes[p + 2] & 0xFF) << 16);
                                if ((v & 0x800000) != 0) {
                                    v |= 0xFF000000;
                                }
                                pcm[i] = (short) (v >> 8);
                            }
                            sampleCount = frameCount;
                        } else {
                            int shortCount = info.size / 2;
                            if (pcm.length < shortCount) {
                                pcm = new short[shortCount];
                            }
                            ShortBuffer sb = outBuf.asShortBuffer();
                            sb.get(pcm, 0, shortCount);
                            sampleCount = shortCount;
                        }

                        int frames = sampleCount / currentChannels;
                        if (frames > 0) {
                            pipeline.write(pcm, frames);
                        }

                        long processedUs = info.presentationTimeUs;
                        if (processedUs <= 0) {
                            processedUs = Math.max(0, extractor.getSampleTime());
                        }
                        long now = System.currentTimeMillis();
                        if (listener != null && (now - lastReport > 250
                                || processedUs >= durationUs)) {
                            lastReport = now;
                            int percent = durationUs > 0
                                    ? (int) Math.min(99, processedUs * 100 / durationUs) : 0;
                            listener.onProgress(percent, processedUs, durationUs);
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                } else if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (++idleLoops > 2000) {
                        throw new IOException("解码超时，文件可能已损坏或编码不受支持");
                    }
                }
            }

            if (pipeline == null) {
                throw new IOException("没有解码出音频数据");
            }
            pipeline.finish();
            pipeline = null;
            out.flush();
            out.close();
            out = null;
            if (listener != null && durationUs > 0) {
                listener.onProgress(100, durationUs, durationUs);
            }
            success = true;
        } catch (MediaCodec.CodecException e) {
            throw new IOException("设备解码器不支持该音频编码", e);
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
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Exception ignored) {
            }
            if (!success) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
    }

    private static short floatToShort(float value) {
        if (value > 1f) {
            value = 1f;
        } else if (value < -1f) {
            value = -1f;
        }
        int v = Math.round(value * 32767f);
        return (short) Math.max(-32768, Math.min(32767, v));
    }

    private static long readDurationUs(MediaFormat format, File input) {
        long duration = 0;
        try {
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                duration = format.getLong(MediaFormat.KEY_DURATION);
            }
        } catch (Exception ignored) {
        }
        if (duration > 0) {
            return duration;
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(input.getAbsolutePath());
            String ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
                duration = Long.parseLong(ms) * 1000L;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
        return duration;
    }
}
