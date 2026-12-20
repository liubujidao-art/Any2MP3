package com.any2mp3.converter;

import com.any2mp3.FormatDetector;
import com.any2mp3.metadata.AudioMetadata;
import com.any2mp3.metadata.MetadataReader;
import com.any2mp3.metadata.NcmFile;

import java.io.File;
import java.io.IOException;

/**
 * Front door for a single file: detects the container, unlocks NCM when needed,
 * reads tags, decodes to PCM and encodes MP3. Output is a raw MP3 stream; the
 * caller prepends the ID3 tag afterwards so cover/lyrics survive.
 */
public final class ConversionEngine {

    public interface Callback {
        void onStage(String stage);

        void onMetadata(AudioMetadata metadata);

        void onProgress(int percent);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("conversion cancelled");
        }
    }

    public static final class Result {
        public AudioMetadata metadata;
        public String sourceFormat;
        public String innerFormat;
        public long outputBytes;
    }

    private ConversionEngine() {
    }

    public static Result convert(File input, File output, int bitrateKbps,
                                 Callback callback, CancelSignal cancel)
            throws IOException, CancelledException {
        String format = FormatDetector.detect(input);
        Result result = new Result();
        result.sourceFormat = format;

        if (FormatDetector.NCM.equals(format)) {
            return convertNcm(input, output, bitrateKbps, callback, cancel, result);
        }

        if (callback != null) {
            callback.onStage("正在读取标签…");
        }
        AudioMetadata metadata;
        try {
            metadata = MetadataReader.read(input, format);
        } catch (Exception e) {
            metadata = new AudioMetadata();
        }
        result.metadata = metadata;
        result.innerFormat = format;
        if (callback != null) {
            callback.onMetadata(metadata);
            callback.onStage("正在解码 " + label(format) + "…");
            callback.onProgress(1);
        }

        convertAudio(input, output, format, bitrateKbps, callback, cancel);
        result.outputBytes = output.length();
        if (callback != null) {
            callback.onProgress(100);
        }
        return result;
    }

    private static Result convertNcm(File input, File output, int bitrateKbps,
                                     Callback callback, CancelSignal cancel, Result result)
            throws IOException, CancelledException {
        if (callback != null) {
            callback.onStage("正在解析 NCM…");
        }
        NcmFile ncm;
        try {
            ncm = NcmFile.parse(input);
        } catch (IOException e) {
            throw new IOException("NCM 解析失败：" + e.getMessage(), e);
        }

        File temp = File.createTempFile("ncm_audio_", ".bin",
                output.getParentFile() != null ? output.getParentFile() : input.getParentFile());
        boolean success = false;
        try {
            if (callback != null) {
                callback.onStage("正在解锁 NCM 音频…");
            }
            try {
                ncm.decryptAudioTo(temp, new NcmFile.ProgressListener() {
                    @Override
                    public void onProgress(int percent, long processed, long total) {
                        if (callback != null) {
                            callback.onProgress(Math.min(15, percent * 15 / 100));
                        }
                    }
                }, new NcmFile.CancelSignal() {
                    @Override
                    public boolean isCancelled() {
                        return cancel != null && cancel.isCancelled();
                    }
                });
            } catch (NcmFile.CancelledException e) {
                throw new CancelledException();
            }

            String innerFormat = FormatDetector.detect(temp);
            if (FormatDetector.UNKNOWN.equals(innerFormat)) {
                innerFormat = ncm.detectInnerFormat();
            }
            result.innerFormat = innerFormat;

            AudioMetadata metadata;
            try {
                metadata = MetadataReader.read(temp, innerFormat);
            } catch (Exception e) {
                metadata = new AudioMetadata();
            }
            metadata.fillMissingFrom(ncm.metadata());
            if (!metadata.hasCover() && ncm.cover() != null) {
                metadata.cover = ncm.cover();
                metadata.coverMime = ncm.coverMime();
            }
            metadata.sourceFormat = "ncm/" + innerFormat;
            result.metadata = metadata;

            if (callback != null) {
                callback.onMetadata(metadata);
                callback.onStage("正在解码 " + label(innerFormat) + "…");
                callback.onProgress(16);
            }

            convertAudio(temp, output, innerFormat, bitrateKbps, new Callback() {
                @Override
                public void onStage(String stage) {
                    if (callback != null) {
                        callback.onStage(stage);
                    }
                }

                @Override
                public void onMetadata(AudioMetadata ignored) {
                }

                @Override
                public void onProgress(int percent) {
                    if (callback != null) {
                        callback.onProgress(16 + percent * 84 / 100);
                    }
                }
            }, cancel);
            success = true;
            result.outputBytes = output.length();
            if (callback != null) {
                callback.onProgress(100);
            }
            return result;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            if (!success) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
    }

    private static void convertAudio(File input, File output, String format, int bitrateKbps,
                                     Callback callback, CancelSignal cancel)
            throws IOException, CancelledException {
        try {
            switch (format) {
                case FormatDetector.FLAC:
                    FlacConverter.convert(input, output, bitrateKbps,
                            new FlacConverter.ProgressListener() {
                                @Override
                                public void onProgress(int percent, long processed, long total) {
                                    if (callback != null) {
                                        callback.onProgress(percent);
                                    }
                                }
                            },
                            new FlacConverter.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return cancel != null && cancel.isCancelled();
                                }
                            });
                    break;
                case FormatDetector.WAV:
                    WavConverter.convert(input, output, bitrateKbps,
                            new WavConverter.ProgressListener() {
                                @Override
                                public void onProgress(int percent, long processed, long total) {
                                    if (callback != null) {
                                        callback.onProgress(percent);
                                    }
                                }
                            },
                            new WavConverter.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return cancel != null && cancel.isCancelled();
                                }
                            });
                    break;
                case FormatDetector.AIFF:
                    AiffConverter.convert(input, output, bitrateKbps,
                            new AiffConverter.ProgressListener() {
                                @Override
                                public void onProgress(int percent, long processed, long total) {
                                    if (callback != null) {
                                        callback.onProgress(percent);
                                    }
                                }
                            },
                            new AiffConverter.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return cancel != null && cancel.isCancelled();
                                }
                            });
                    break;
                default:
                    MediaCodecConverter.convert(input, output, bitrateKbps,
                            new MediaCodecConverter.ProgressListener() {
                                @Override
                                public void onProgress(int percent, long processed, long total) {
                                    if (callback != null) {
                                        callback.onProgress(percent);
                                    }
                                }
                            },
                            new MediaCodecConverter.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return cancel != null && cancel.isCancelled();
                                }
                            });
                    break;
            }
        } catch (FlacConverter.CancelledException | WavConverter.CancelledException
                 | AiffConverter.CancelledException | MediaCodecConverter.CancelledException e) {
            throw new CancelledException();
        }
    }

    public static String label(String format) {
        switch (format) {
            case FormatDetector.FLAC:
                return "FLAC";
            case FormatDetector.WAV:
                return "WAV";
            case FormatDetector.MP3:
                return "MP3";
            case FormatDetector.MP4:
                return "M4A/AAC";
            case FormatDetector.OGG:
                return "OGG/Opus";
            case FormatDetector.AMR:
                return "AMR";
            case FormatDetector.AAC:
                return "AAC";
            case FormatDetector.AIFF:
                return "AIFF";
            case FormatDetector.WMA:
                return "WMA";
            case FormatDetector.NCM:
                return "NCM";
            default:
                return "音频";
        }
    }
}
