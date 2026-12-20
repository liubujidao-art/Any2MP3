package com.any2mp3.metadata;

import com.any2mp3.converter.WavFile;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/** Reads WAV stream facts, RIFF INFO tags and an optional embedded ID3 chunk. */
public final class WavMetadataReader {

    private WavMetadataReader() {
    }

    public static AudioMetadata read(File file) throws IOException {
        WavFile.Info info = WavFile.parse(file);
        AudioMetadata metadata = new AudioMetadata();
        metadata.sampleRate = info.sampleRate;
        metadata.channels = info.channels;
        metadata.bitsPerSample = info.bitsPerSample;
        metadata.totalSamples = info.totalFrames;
        if (info.sampleRate > 0) {
            metadata.durationMs = info.totalFrames * 1000L / info.sampleRate;
        }

        Map<String, String> tags = info.infoTags;
        metadata.title = value(tags, "INAM");
        metadata.artist = value(tags, "IART");
        metadata.album = value(tags, "IPRD");
        metadata.year = value(tags, "ICRD");
        metadata.genre = value(tags, "IGNR");
        metadata.comment = value(tags, "ICMT");
        metadata.albumArtist = value(tags, "IAAR");
        metadata.composer = value(tags, "IMUS");
        String track = value(tags, "ITRK");
        if (track != null) {
            parsePair(metadata, track, true);
        }

        byte[] id3 = WavFile.readId3(file, info);
        if (id3 != null) {
            metadata.fillMissingFrom(Id3v2Reader.parseTag(id3));
        }
        return metadata;
    }

    private static String value(Map<String, String> tags, String key) {
        String value = tags.get(key);
        return value == null || value.trim().length() == 0 ? null : value.trim();
    }

    private static void parsePair(AudioMetadata metadata, String value, boolean track) {
        int slash = value.indexOf('/');
        int first = parseInt(slash >= 0 ? value.substring(0, slash) : value);
        int total = slash >= 0 ? parseInt(value.substring(slash + 1)) : 0;
        if (track) {
            metadata.track = first;
            metadata.trackTotal = total;
        } else {
            metadata.disc = first;
            metadata.discTotal = total;
        }
    }

    private static int parseInt(String value) {
        int result = 0;
        int i = 0;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
            result = result * 10 + (value.charAt(i) - '0');
            if (result > 1000000) {
                return 0;
            }
            i++;
        }
        return result;
    }
}
