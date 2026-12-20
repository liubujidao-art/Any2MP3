package com.any2mp3.metadata;

import com.any2mp3.converter.AiffFile;

import java.io.File;
import java.io.IOException;

/** Reads AIFF/AIFC stream facts, text chunks and an optional ID3 chunk. */
public final class AiffMetadataReader {

    private AiffMetadataReader() {
    }

    public static AudioMetadata read(File file) throws IOException {
        AiffFile.Info info = AiffFile.parse(file);
        AudioMetadata metadata = new AudioMetadata();
        metadata.sampleRate = info.sampleRate;
        metadata.channels = info.channels;
        metadata.bitsPerSample = info.bitsPerSample;
        metadata.totalSamples = info.numFrames;
        if (info.sampleRate > 0) {
            metadata.durationMs = info.numFrames * 1000L / info.sampleRate;
        }
        metadata.title = clean(info.textTags.get("NAME"));
        metadata.artist = clean(info.textTags.get("AUTH"));
        metadata.comment = clean(info.textTags.get("ANNO"));
        metadata.year = clean(info.textTags.get("(c) "));

        byte[] id3 = AiffFile.readId3(file, info);
        if (id3 != null) {
            metadata.fillMissingFrom(Id3v2Reader.parseTag(id3));
        }
        return metadata;
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        return s.length() == 0 ? null : s;
    }
}
