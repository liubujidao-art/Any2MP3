package com.any2mp3.converter;

import java.io.Closeable;

import de.sciss.jump3r.mp3.BRHist;
import de.sciss.jump3r.mp3.BitStream;
import de.sciss.jump3r.mp3.GainAnalysis;
import de.sciss.jump3r.mp3.GetAudio;
import de.sciss.jump3r.mp3.ID3Tag;
import de.sciss.jump3r.mp3.Lame;
import de.sciss.jump3r.mp3.LameGlobalFlags;
import de.sciss.jump3r.mp3.MPEGMode;
import de.sciss.jump3r.mp3.Parse;
import de.sciss.jump3r.mp3.Presets;
import de.sciss.jump3r.mp3.Quantize;
import de.sciss.jump3r.mp3.QuantizePVT;
import de.sciss.jump3r.mp3.Reservoir;
import de.sciss.jump3r.mp3.Takehiro;
import de.sciss.jump3r.mp3.Util;
import de.sciss.jump3r.mp3.VBRTag;
import de.sciss.jump3r.mp3.Version;
import de.sciss.jump3r.mpg.Common;
import de.sciss.jump3r.mpg.Interface;
import de.sciss.jump3r.mpg.MPGLib;

/**
 * Android-friendly wrapper around the pure-Java LAME port (jump3r).
 *
 * <p>The upstream convenience class depends on {@code javax.sound.sampled},
 * which does not exist on Android. This wrapper wires the same LAME modules but
 * accepts plain 16-bit PCM and never touches desktop audio classes.</p>
 */
public final class LameMp3Encoder implements Closeable {

    private final Lame lame = new Lame();
    private final LameGlobalFlags gfp;
    private final int channels;
    private final int sampleRate;
    private final int bitrateKbps;

    private int[] left;
    private int[] right;
    private boolean closed;

    public LameMp3Encoder(int sampleRate, int channels, int bitrateKbps, int quality) {
        if (sampleRate < 8000 || sampleRate > 48000) {
            throw new IllegalArgumentException("unsupported sample rate: " + sampleRate);
        }
        if (channels != 1 && channels != 2) {
            throw new IllegalArgumentException("only mono/stereo is supported: " + channels);
        }
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bitrateKbps = clampBitrate(sampleRate, bitrateKbps);

        // LAME's module graph, mirroring de.sciss.jump3r.lowlevel.LameEncoder.
        GainAnalysis ga = new GainAnalysis();
        BitStream bs = new BitStream();
        Presets p = new Presets();
        QuantizePVT qupvt = new QuantizePVT();
        Quantize qu = new Quantize();
        VBRTag vbr = new VBRTag();
        Version ver = new Version();
        ID3Tag id3 = new ID3Tag();
        Reservoir rv = new Reservoir();
        Takehiro tak = new Takehiro();
        Parse parse = new Parse();
        BRHist hist = new BRHist();
        GetAudio gaud = new GetAudio();
        MPGLib mpg = new MPGLib();
        Interface intf = new Interface();
        Common common = new Common();

        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg);
        bs.setModules(ga, mpg, ver, vbr);
        id3.setModules(bs, ver);
        p.setModules(lame);
        qu.setModules(bs, rv, qupvt, tak);
        qupvt.setModules(tak, rv, lame.enc.psy);
        rv.setModules(bs);
        tak.setModules(qupvt);
        vbr.setModules(lame, bs, ver);
        gaud.setModules(parse, mpg);
        parse.setModules(ver, id3, p);
        mpg.setModules(intf, common);
        intf.setModules(vbr, common);

        gfp = lame.lame_init();
        if (gfp == null) {
            throw new IllegalStateException("LAME init failed");
        }
        gfp.num_channels = channels;
        gfp.in_samplerate = sampleRate;
        gfp.brate = this.bitrateKbps;
        gfp.mode = channels == 1 ? MPEGMode.MONO : MPEGMode.JOINT_STEREO;
        gfp.quality = Math.max(0, Math.min(9, quality));
        gfp.bWriteVbrTag = false;
        gfp.findReplayGain = false;
        gfp.write_id3tag_automatic = false;
        gfp.num_samples = -1;

        int rc = lame.lame_init_params(gfp);
        if (rc < 0) {
            lame.lame_close(gfp);
            throw new IllegalArgumentException("LAME rejected parameters (rc=" + rc + ")");
        }
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getChannels() {
        return channels;
    }

    public int getBitrateKbps() {
        return bitrateKbps;
    }

    /**
     * Encodes interleaved 16-bit PCM. {@code length} is the number of samples
     * (not bytes) and must be a multiple of the channel count.
     *
     * @return number of MP3 bytes written into {@code mp3Buffer}
     */
    public int encode(short[] pcm, int offset, int length, byte[] mp3Buffer) {
        if (closed) {
            throw new IllegalStateException("encoder closed");
        }
        if (length <= 0) {
            return 0;
        }
        if (length % channels != 0) {
            throw new IllegalArgumentException("PCM length not aligned to channels");
        }
        int frames = length / channels;

        if (left == null || left.length < frames) {
            left = new int[frames];
            right = new int[frames];
        }
        if (channels == 2) {
            for (int i = 0, p = offset; i < frames; i++, p += 2) {
                left[i] = pcm[p] << 16;
                right[i] = pcm[p + 1] << 16;
            }
        } else {
            for (int i = 0, p = offset; i < frames; i++, p++) {
                left[i] = pcm[p] << 16;
            }
        }

        int n = lame.lame_encode_buffer_int(gfp, left, right, frames, mp3Buffer, 0, mp3Buffer.length);
        if (n == -1) {
            throw new IllegalStateException("MP3 output buffer too small");
        }
        if (n < 0) {
            throw new IllegalStateException("LAME encode error: " + n);
        }
        return n;
    }

    public int flush(byte[] mp3Buffer) {
        if (closed) {
            return 0;
        }
        int n = lame.lame_encode_flush(gfp, mp3Buffer, 0, mp3Buffer.length);
        if (n < 0) {
            throw new IllegalStateException("LAME flush error: " + n);
        }
        return n;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            lame.lame_close(gfp);
        }
    }

    public static int clampBitrate(int sampleRate, int bitrateKbps) {
        int b = bitrateKbps;
        if (b < 32) {
            b = 32;
        }
        if (b > 320) {
            b = 320;
        }
        if (sampleRate < 32000 && b > 160) {
            b = 160;
        }
        if (sampleRate < 24000 && b > 128) {
            b = 128;
        }
        if (sampleRate < 16000 && b > 64) {
            b = 64;
        }
        return b;
    }
}
