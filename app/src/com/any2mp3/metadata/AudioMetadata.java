package com.any2mp3.metadata;

/**
 * Tags and stream facts collected from any supported container. Fields map onto
 * the ID3v2.3 frames written into the output MP3.
 */
public final class AudioMetadata {

    public String title;
    public String artist;
    public String album;
    public String albumArtist;
    public String composer;
    public String genre;
    public String year;
    public String comment;
    public String grouping;
    public String lyrics;

    public int track;
    public int trackTotal;
    public int disc;
    public int discTotal;
    public int bpm;
    public boolean compilation;

    public byte[] cover;
    public String coverMime;

    public int sampleRate;
    public int channels;
    public int bitsPerSample;
    public long totalSamples;
    public long durationMs;
    public String sourceFormat;

    public boolean hasCover() {
        return cover != null && cover.length > 0;
    }

    public boolean hasLyrics() {
        return lyrics != null && lyrics.trim().length() > 0;
    }

    public double durationSeconds() {
        if (durationMs > 0) {
            return durationMs / 1000.0;
        }
        return sampleRate > 0 ? totalSamples / (double) sampleRate : 0;
    }

    /** Fill blank fields from {@code other}; never overwrites existing values. */
    public void fillMissingFrom(AudioMetadata other) {
        if (other == null) {
            return;
        }
        if (title == null) title = other.title;
        if (artist == null) artist = other.artist;
        if (album == null) album = other.album;
        if (albumArtist == null) albumArtist = other.albumArtist;
        if (composer == null) composer = other.composer;
        if (genre == null) genre = other.genre;
        if (year == null) year = other.year;
        if (comment == null) comment = other.comment;
        if (grouping == null) grouping = other.grouping;
        if (lyrics == null) lyrics = other.lyrics;
        if (track <= 0) track = other.track;
        if (trackTotal <= 0) trackTotal = other.trackTotal;
        if (disc <= 0) disc = other.disc;
        if (discTotal <= 0) discTotal = other.discTotal;
        if (bpm <= 0) bpm = other.bpm;
        if (!compilation) compilation = other.compilation;
        if (!hasCover() && other.hasCover()) {
            cover = other.cover;
            coverMime = other.coverMime;
        }
        if (sampleRate <= 0) sampleRate = other.sampleRate;
        if (channels <= 0) channels = other.channels;
        if (bitsPerSample <= 0) bitsPerSample = other.bitsPerSample;
        if (totalSamples <= 0) totalSamples = other.totalSamples;
        if (durationMs <= 0) durationMs = other.durationMs;
    }
}
