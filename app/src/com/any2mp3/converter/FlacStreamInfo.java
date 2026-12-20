package com.any2mp3.converter;

/** Values read from the FLAC STREAMINFO metadata block. */
public final class FlacStreamInfo {

    public int minBlockSize;
    public int maxBlockSize;
    public int sampleRate;
    public int channels;
    public int bitsPerSample;
    public long totalSamples;

    public double durationSeconds() {
        if (sampleRate <= 0) {
            return 0;
        }
        return totalSamples / (double) sampleRate;
    }
}
