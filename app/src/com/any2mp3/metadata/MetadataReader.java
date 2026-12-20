package com.any2mp3.metadata;

import com.any2mp3.FormatDetector;

import java.io.File;
import java.io.IOException;

/** Chooses the right container-specific tag reader. */
public final class MetadataReader {

    private MetadataReader() {
    }

    public static AudioMetadata read(File file, String format) throws IOException {
        switch (format) {
            case FormatDetector.FLAC:
                return FlacMetadataReader.read(file);
            case FormatDetector.MP4:
                return Mp4MetadataReader.read(file);
            case FormatDetector.MP3:
                return Id3v2Reader.read(file);
            case FormatDetector.OGG:
                return OggMetadataReader.read(file);
            case FormatDetector.WAV:
                return WavMetadataReader.read(file);
            case FormatDetector.AIFF:
                return AiffMetadataReader.read(file);
            case FormatDetector.NCM: {
                NcmFile ncm = NcmFile.parse(file);
                AudioMetadata metadata = ncm.metadata();
                if (!metadata.hasCover() && ncm.cover() != null) {
                    metadata.cover = ncm.cover();
                    metadata.coverMime = ncm.coverMime();
                }
                return metadata;
            }
            default:
                return new AudioMetadata();
        }
    }
}
