package com.any2mp3.converter;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Converts arbitrary PCM (1..8 channels, 8..192 kHz) into the mono/stereo
 * 16-bit stream expected by LAME. Integer ratios use a box filter; unusual
 * ratios use linear interpolation. Output is written to the MP3 encoder in
 * chunks so memory use stays flat.
 */
public final class PcmPipeline implements Closeable {

    private final LameMp3Encoder encoder;
    private final OutputStream out;
    private final int inChannels;
    private final int outChannels;
    private final int inRate;
    private final int outRate;
    private final int factor;
    private final double step;

    private final short[] output = new short[32768];
    private int outputCount;

    private long accL;
    private long accR;
    private int accCount;

    private double nextT;
    private long base;
    private int prevL;
    private int prevR;
    private boolean havePrev;

    private short[] left = new short[8192];
    private short[] right = new short[8192];

    private boolean closed;

    public PcmPipeline(int sampleRate, int channels, int bitrateKbps, OutputStream out) {
        if (sampleRate <= 0 || channels <= 0) {
            throw new IllegalArgumentException("invalid PCM format");
        }
        this.out = out;
        this.inRate = sampleRate;
        this.inChannels = channels;
        this.outChannels = channels == 1 ? 1 : 2;
        this.outRate = targetSampleRate(sampleRate);
        int ratio = inRate / outRate;
        this.factor = (inRate % outRate == 0 && ratio >= 2 && ratio <= 8) ? ratio : 0;
        this.step = factor == 0 ? (double) inRate / outRate : 1.0;
        this.encoder = new LameMp3Encoder(outRate, outChannels, bitrateKbps, 2);
    }

    public int getOutputSampleRate() {
        return outRate;
    }

    public int getOutputChannels() {
        return outChannels;
    }

    public void write(short[] pcm, int frames) throws IOException {
        if (closed) {
            throw new IllegalStateException("pipeline closed");
        }
        if (frames <= 0) {
            return;
        }
        ensureCapacity(frames);
        for (int i = 0; i < frames; i++) {
            int src = i * inChannels;
            int l;
            int r;
            if (inChannels == 1) {
                l = pcm[src];
                r = l;
            } else {
                l = pcm[src];
                r = pcm[src + 1];
                if (inChannels > 2) {
                    int c = pcm[src + 2];
                    int lfe = inChannels > 3 ? pcm[src + 3] : 0;
                    int sl = inChannels > 6 ? pcm[src + 6] : 0;
                    int sr = inChannels > 7 ? pcm[src + 7] : 0;
                    l += mul707(c) + mul50(lfe) + mul707(sl);
                    r += mul707(c) + mul50(lfe) + mul707(sr);
                }
            }
            left[i] = clamp(l);
            right[i] = clamp(r);
        }

        if (factor > 0) {
            for (int i = 0; i < frames; i++) {
                accL += left[i];
                accR += right[i];
                if (++accCount == factor) {
                    emit((int) (accL / factor), (int) (accR / factor));
                    accL = 0;
                    accR = 0;
                    accCount = 0;
                }
            }
        } else if (inRate == outRate) {
            for (int i = 0; i < frames; i++) {
                emit(left[i], right[i]);
            }
        } else {
            for (int i = 0; i < frames; i++) {
                double t = nextT;
                long i0 = (long) Math.floor(t);
                double frac = t - i0;
                int v0;
                int w0;
                if (i0 < base) {
                    if (!havePrev) {
                        nextT += step;
                        continue;
                    }
                    v0 = prevL;
                    w0 = prevR;
                } else {
                    int index = (int) (i0 - base);
                    if (index >= frames) {
                        break;
                    }
                    v0 = left[index];
                    w0 = right[index];
                    if (frac > 0.0000001 && i0 + 1 >= base + frames) {
                        break;
                    }
                }
                int v1 = v0;
                int w1 = w0;
                if (frac > 0.0000001) {
                    int next = (int) (i0 + 1 - base);
                    if (next >= 0 && next < frames) {
                        v1 = left[next];
                        w1 = right[next];
                    }
                }
                emit((int) (v0 + (v1 - v0) * frac), (int) (w0 + (w1 - w0) * frac));
                nextT += step;
            }
        }

        prevL = left[frames - 1];
        prevR = right[frames - 1];
        havePrev = true;
        base += frames;
    }

    /** Flushes the LAME encoder and closes it. The destination stream is not closed. */
    public void finish() throws IOException {
        if (closed) {
            return;
        }
        if (factor > 0 && accCount > 0) {
            emit((int) (accL / accCount), (int) (accR / accCount));
        }
        flushOutput();
        byte[] tail = new byte[256 * 1024];
        int n = encoder.flush(tail);
        if (n > 0) {
            out.write(tail, 0, n);
        }
        out.flush();
        closed = true;
        encoder.close();
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            encoder.close();
        }
    }

    private void emit(int l, int r) throws IOException {
        if (outChannels == 1) {
            output[outputCount++] = clamp((l + r) / 2);
        } else {
            output[outputCount++] = clamp(l);
            output[outputCount++] = clamp(r);
        }
        if (outputCount >= output.length - 2) {
            flushOutput();
        }
    }

    private void flushOutput() throws IOException {
        if (outputCount <= 0) {
            return;
        }
        byte[] mp3 = new byte[256 * 1024];
        int n = encoder.encode(output, 0, outputCount, mp3);
        if (n > 0) {
            out.write(mp3, 0, n);
        }
        outputCount = 0;
    }

    private void ensureCapacity(int frames) {
        if (left.length < frames) {
            left = new short[frames];
            right = new short[frames];
        }
    }

    private static int mul707(int value) {
        return (value * 2896) >> 12;
    }

    private static int mul50(int value) {
        return value >> 1;
    }

    private static short clamp(int value) {
        if (value > 32767) {
            return 32767;
        }
        if (value < -32768) {
            return -32768;
        }
        return (short) value;
    }

    public static int targetSampleRate(int sampleRate) {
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
            case 176400:
                return 44100;
            case 96000:
            case 192000:
                return 48000;
            case 64000:
            case 128000:
                return 32000;
            default:
                if (sampleRate > 48000) {
                    if (sampleRate % 48000 == 0) {
                        return 48000;
                    }
                    if (sampleRate % 44100 == 0) {
                        return 44100;
                    }
                    return 48000;
                }
                if (sampleRate > 32000) {
                    return 44100;
                }
                if (sampleRate > 24000) {
                    return 32000;
                }
                if (sampleRate > 16000) {
                    return 24000;
                }
                if (sampleRate > 12000) {
                    return 16000;
                }
                if (sampleRate > 8000) {
                    return 12000;
                }
                return 8000;
        }
    }
}
