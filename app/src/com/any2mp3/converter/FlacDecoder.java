package com.any2mp3.converter;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * A small, dependency-free FLAC audio decoder written in plain Java.
 *
 * <p>It implements the pieces of the FLAC format that are needed to turn a
 * native {@code .flac} file into 16-bit PCM: the metadata blocks, frame headers
 * (including CRC-8/CRC-16 checks), all four subframe types (constant, verbatim,
 * fixed predictor and LPC), Rice and Rice2 residual coding, wasted bits and the
 * three stereo decorrelation modes.</p>
 *
 * <p>Decoding is streaming: {@link #decodeNextFrame()} decodes one frame into a
 * reusable per-channel int buffer. The class uses no Android APIs, so the exact
 * same code runs on a desktop JVM for regression tests.</p>
 */
public final class FlacDecoder implements Closeable {

    public static final class FormatException extends IOException {
        public FormatException(String message) {
            super(message);
        }
    }

    private static final int MAX_BLOCK_SIZE = 65536;

    private final BitReader bits;
    private final FlacStreamInfo info = new FlacStreamInfo();

    private int[][] channelData;
    private int frameSamples;
    private long decodedSamples;
    private boolean metadataRead;
    private boolean closed;

    public FlacDecoder(InputStream input) {
        this.bits = new BitReader(input);
    }

    /**
     * Parses the leading metadata blocks and returns the stream description.
     * The stream is left positioned at the first audio frame.
     */
    public FlacStreamInfo readStreamInfo() throws IOException {
        if (metadataRead) {
            return info;
        }
        readMagicAndMetadata();
        if (info.maxBlockSize <= 0) {
            info.maxBlockSize = 4096;
        }
        if (info.maxBlockSize > MAX_BLOCK_SIZE) {
            info.maxBlockSize = MAX_BLOCK_SIZE;
        }
        channelData = new int[info.channels][info.maxBlockSize];
        metadataRead = true;
        return info;
    }

    /**
     * Decodes the next audio frame.
     *
     * @return {@code false} when the stream ends cleanly at a frame boundary
     */
    public boolean decodeNextFrame() throws IOException {
        if (!metadataRead) {
            readStreamInfo();
        }
        bits.alignToByte();
        int firstByte = bits.readByteOrEof();
        if (firstByte < 0) {
            return false;
        }
        if (firstByte != 0xFF) {
            // A valid FLAC frame always starts with 0xFF (14-bit sync code).
            // Tolerate trailing ID3v1 ("TAG") or zero padding written by some
            // taggers instead of reporting a corrupt frame.
            if (firstByte == 0x00 || firstByte == 'T') {
                return false;
            }
            throw new FormatException("FLAC 帧同步字错误，文件可能已损坏");
        }
        bits.beginFrame(firstByte);
        frameSamples = 0;

        long sync = bits.readBitsLong(14);
        if (sync != 0x3FFE) {
            throw new FormatException("FLAC 帧同步字错误，文件可能已损坏");
        }
        bits.readBits(1); // reserved
        int blockingStrategy = bits.readBits(1);
        int blockSizeCode = bits.readBits(4);
        int sampleRateCode = bits.readBits(4);
        int channelCode = bits.readBits(4);
        int sampleSizeCode = bits.readBits(3);
        bits.readBits(1); // reserved

        readUtf8Number(blockingStrategy);

        int blockSize = decodeBlockSize(blockSizeCode);
        int sampleRate = decodeSampleRate(sampleRateCode);
        if (sampleRate != info.sampleRate) {
            throw new FormatException("FLAC 帧采样率与文件头不一致");
        }
        int bitsPerSample = decodeSampleSize(sampleSizeCode);
        if (bitsPerSample != info.bitsPerSample) {
            throw new FormatException("FLAC 帧位深与文件头不一致");
        }

        int channels;
        int assignment;
        if (channelCode <= 7) {
            channels = channelCode + 1;
            assignment = 0;
        } else if (channelCode == 8 || channelCode == 9 || channelCode == 10) {
            channels = 2;
            assignment = channelCode;
        } else {
            throw new FormatException("FLAC 声道分配无效（" + channelCode + "）");
        }
        if (channels != info.channels) {
            throw new FormatException("FLAC 帧声道数与文件头不一致");
        }
        if (blockSize <= 0 || blockSize > MAX_BLOCK_SIZE) {
            throw new FormatException("FLAC 帧块大小无效（" + blockSize + "）");
        }
        ensureCapacity(blockSize);

        int headerCrc = bits.readByteNoCrc();
        bits.addCrc16(headerCrc); // the header CRC byte is covered by the frame CRC-16
        if ((bits.crc8() & 0xFF) != headerCrc) {
            throw new FormatException("FLAC 帧头校验失败，文件可能已损坏");
        }

        for (int channel = 0; channel < channels; channel++) {
            int channelBits = bitsPerSample;
            if (assignment == 8 && channel == 1) {
                channelBits++; // left/side: side channel has one extra bit
            } else if (assignment == 9 && channel == 0) {
                channelBits++; // right/side: side channel has one extra bit
            } else if (assignment == 10 && channel == 1) {
                channelBits++; // mid/side: side channel has one extra bit
            }
            decodeSubframe(channel, blockSize, channelBits);
        }

        bits.alignToByte();
        int expectedCrc = bits.readByteNoCrc() << 8 | bits.readByteNoCrc();
        if ((bits.crc16() & 0xFFFF) != expectedCrc) {
            throw new FormatException("FLAC 帧校验失败，文件可能已损坏");
        }

        if (assignment == 8) {
            int[] left = channelData[0];
            int[] side = channelData[1];
            for (int i = 0; i < blockSize; i++) {
                side[i] = left[i] - side[i];
            }
        } else if (assignment == 9) {
            int[] side = channelData[0];
            int[] right = channelData[1];
            for (int i = 0; i < blockSize; i++) {
                side[i] = side[i] + right[i];
            }
        } else if (assignment == 10) {
            int[] mid = channelData[0];
            int[] side = channelData[1];
            for (int i = 0; i < blockSize; i++) {
                int m = (mid[i] << 1) | (side[i] & 1);
                mid[i] = (m + side[i]) >> 1;
                side[i] = (m - side[i]) >> 1;
            }
        }

        frameSamples = blockSize;
        decodedSamples += blockSize;
        return true;
    }

    public int[][] getChannelData() {
        return channelData;
    }

    public int getFrameSamples() {
        return frameSamples;
    }

    public long getDecodedSamples() {
        return decodedSamples;
    }

    public long getTotalSamples() {
        return info.totalSamples;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                bits.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // Metadata
    // ------------------------------------------------------------------

    private void readMagicAndMetadata() throws IOException {
        int b0 = bits.readByteOrEof();
        if (b0 < 0) {
            throw new FormatException("文件为空");
        }
        int b1 = bits.readByte();
        int b2 = bits.readByte();
        if (b0 == 'I' && b1 == 'D' && b2 == '3') {
            // Some taggers prepend an ID3v2 tag to FLAC; skip it.
            bits.readByte(); // version major
            bits.readByte(); // version minor
            int flags = bits.readByte();
            int size0 = bits.readByte();
            int size1 = bits.readByte();
            int size2 = bits.readByte();
            int size3 = bits.readByte();
            long size = ((long) (size0 & 0x7F) << 21)
                    | ((long) (size1 & 0x7F) << 14)
                    | ((long) (size2 & 0x7F) << 7)
                    | (size3 & 0x7F);
            bits.skip(size);
            if ((flags & 0x10) != 0) {
                bits.skip(10); // footer
            }
            b0 = bits.readByte();
            b1 = bits.readByte();
            b2 = bits.readByte();
        }
        int b3 = bits.readByte();
        if (b0 == 'O' && b1 == 'g' && b2 == 'g' && b3 == 'S') {
            throw new FormatException("这是 Ogg 封装的 FLAC，暂不支持；请使用原生 .flac 文件");
        }
        if (b0 != 'f' || b1 != 'L' || b2 != 'a' || b3 != 'C') {
            throw new FormatException("不是有效的 FLAC 文件");
        }

        boolean haveStreamInfo = false;
        while (true) {
            int header = bits.readByte();
            boolean last = (header & 0x80) != 0;
            int type = header & 0x7F;
            int length = (int) bits.readBitsLong(24);
            if (type == 0) {
                if (length < 34) {
                    throw new FormatException("FLAC 文件头不完整");
                }
                parseStreamInfo();
                if (length > 34) {
                    bits.skip(length - 34);
                }
                haveStreamInfo = true;
            } else {
                bits.skip(length);
            }
            if (last) {
                break;
            }
        }
        if (!haveStreamInfo) {
            throw new FormatException("FLAC 文件缺少 STREAMINFO");
        }
        if (info.sampleRate <= 0 || info.sampleRate > 655350) {
            throw new FormatException("FLAC 采样率无效（" + info.sampleRate + "）");
        }
        if (info.channels < 1 || info.channels > 8) {
            throw new FormatException("FLAC 声道数无效（" + info.channels + "）");
        }
        if (info.bitsPerSample < 4 || info.bitsPerSample > 32) {
            throw new FormatException("FLAC 位深无效（" + info.bitsPerSample + "）");
        }
        if (info.bitsPerSample > 24) {
            throw new FormatException("暂不支持 32 位 FLAC（本机为 " + info.bitsPerSample + " 位）");
        }
    }

    private void parseStreamInfo() throws IOException {
        info.minBlockSize = bits.readBits(16);
        info.maxBlockSize = bits.readBits(16);
        bits.skip(3); // minimum frame size (24 bits)
        bits.skip(3); // maximum frame size (24 bits)
        info.sampleRate = bits.readBits(20);
        info.channels = bits.readBits(3) + 1;
        info.bitsPerSample = bits.readBits(5) + 1;
        info.totalSamples = (bits.readBitsLong(4) << 32) | bits.readBitsLong(32);
        bits.skip(16); // MD5 of the unencoded audio
    }

    // ------------------------------------------------------------------
    // Frame header
    // ------------------------------------------------------------------

    private void readUtf8Number(int blockingStrategy) throws IOException {
        int b = bits.readBits(8);
        int extra;
        if ((b & 0x80) == 0) {
            extra = 0;
        } else if ((b & 0xE0) == 0xC0) {
            extra = 1;
        } else if ((b & 0xF0) == 0xE0) {
            extra = 2;
        } else if ((b & 0xF8) == 0xF0) {
            extra = 3;
        } else if ((b & 0xFC) == 0xF8) {
            extra = 4;
        } else if ((b & 0xFE) == 0xFC) {
            extra = 5;
        } else if ((b & 0xFE) == 0xFE) {
            extra = 6;
        } else {
            throw new FormatException("FLAC 帧编号编码无效");
        }
        for (int i = 0; i < extra; i++) {
            bits.readBits(8);
        }
    }

    private int decodeBlockSize(int code) throws IOException {
        if (code == 0) {
            throw new FormatException("FLAC 块大小编码无效（0）");
        }
        if (code == 1) {
            return 192;
        }
        if (code >= 2 && code <= 5) {
            return 576 << (code - 2);
        }
        if (code == 6) {
            return bits.readBits(8) + 1;
        }
        if (code == 7) {
            return bits.readBits(16) + 1;
        }
        return 256 << (code - 8);
    }

    private int decodeSampleRate(int code) throws IOException {
        switch (code) {
            case 0:
                return info.sampleRate;
            case 1:
                return 88200;
            case 2:
                return 176400;
            case 3:
                return 192000;
            case 4:
                return 8000;
            case 5:
                return 16000;
            case 6:
                return 22050;
            case 7:
                return 24000;
            case 8:
                return 32000;
            case 9:
                return 44100;
            case 10:
                return 48000;
            case 11:
                return 96000;
            case 12:
                return bits.readBits(8) * 1000;
            case 13:
                return bits.readBits(16);
            case 14:
                return bits.readBits(16) * 10;
            default:
                throw new FormatException("FLAC 采样率编码无效");
        }
    }

    private int decodeSampleSize(int code) throws IOException {
        switch (code) {
            case 0:
                return info.bitsPerSample;
            case 1:
                return 8;
            case 2:
                return 12;
            case 4:
                return 16;
            case 5:
                return 20;
            case 6:
                return 24;
            case 7:
                return 32;
            default:
                throw new FormatException("FLAC 位深编码无效（" + code + "）");
        }
    }

    // ------------------------------------------------------------------
    // Subframes
    // ------------------------------------------------------------------

    private void decodeSubframe(int channel, int blockSize, int bps) throws IOException {
        int header = bits.readBits(8);
        if ((header & 0x80) != 0) {
            throw new FormatException("FLAC 子帧头无效");
        }
        int type = (header >> 1) & 0x3F;
        int wasted = 0;
        if ((header & 1) != 0) {
            wasted = bits.readUnary() + 1;
        }
        int effectiveBits = bps - wasted;
        if (effectiveBits < 1 || effectiveBits > 32) {
            throw new FormatException("FLAC 子帧位深无效");
        }

        int[] out = channelData[channel];
        if (type == 0) {
            int value = readSigned(effectiveBits);
            for (int i = 0; i < blockSize; i++) {
                out[i] = value;
            }
        } else if (type == 1) {
            for (int i = 0; i < blockSize; i++) {
                out[i] = readSigned(effectiveBits);
            }
        } else if (type >= 8 && type <= 12) {
            decodeFixed(out, blockSize, type - 8, effectiveBits);
        } else if (type >= 32) {
            decodeLpc(out, blockSize, (type & 0x1F) + 1, effectiveBits);
        } else {
            throw new FormatException("FLAC 子帧类型无效（" + type + "）");
        }

        if (wasted > 0) {
            for (int i = 0; i < blockSize; i++) {
                out[i] <<= wasted;
            }
        }
    }

    private void decodeFixed(int[] out, int blockSize, int order, int bps) throws IOException {
        for (int i = 0; i < order; i++) {
            out[i] = readSigned(bps);
        }
        decodeResidual(out, blockSize, order);
        switch (order) {
            case 0:
                break;
            case 1:
                for (int i = 1; i < blockSize; i++) {
                    out[i] += out[i - 1];
                }
                break;
            case 2:
                for (int i = 2; i < blockSize; i++) {
                    out[i] += 2 * out[i - 1] - out[i - 2];
                }
                break;
            case 3:
                for (int i = 3; i < blockSize; i++) {
                    out[i] += 3 * out[i - 1] - 3 * out[i - 2] + out[i - 3];
                }
                break;
            case 4:
                for (int i = 4; i < blockSize; i++) {
                    out[i] += 4 * out[i - 1] - 6 * out[i - 2] + 4 * out[i - 3] - out[i - 4];
                }
                break;
            default:
                throw new FormatException("FLAC 固定预测阶数无效");
        }
    }

    private void decodeLpc(int[] out, int blockSize, int order, int bps) throws IOException {
        for (int i = 0; i < order; i++) {
            out[i] = readSigned(bps);
        }
        int precision = bits.readBits(4) + 1;
        if (precision == 16) {
            throw new FormatException("FLAC LPC 精度无效");
        }
        int shift = readSigned(5);
        int[] coefficients = new int[order];
        for (int i = 0; i < order; i++) {
            coefficients[i] = readSigned(precision);
        }
        decodeResidual(out, blockSize, order);

        for (int i = order; i < blockSize; i++) {
            long sum = 0;
            for (int j = 0; j < order; j++) {
                sum += (long) coefficients[j] * out[i - 1 - j];
            }
            int predicted = shift >= 0 ? (int) (sum >> shift) : (int) (sum << -shift);
            out[i] = predicted + out[i];
        }
    }

    private void decodeResidual(int[] out, int blockSize, int predictorOrder) throws IOException {
        int method = bits.readBits(2);
        if (method > 1) {
            throw new FormatException("FLAC 残差编码方式无效");
        }
        int parameterBits = method == 0 ? 4 : 5;
        int escape = method == 0 ? 15 : 31;

        int partitionOrder = bits.readBits(4);
        int partitions = 1 << partitionOrder;
        if ((blockSize & (partitions - 1)) != 0 || (blockSize >> partitionOrder) <= 0) {
            throw new FormatException("FLAC 残差分区无效");
        }
        int partitionSamples = blockSize >> partitionOrder;
        int index = predictorOrder;

        for (int partition = 0; partition < partitions; partition++) {
            int count = partition == 0 ? partitionSamples - predictorOrder : partitionSamples;
            if (count < 0 || index + count > blockSize) {
                throw new FormatException("FLAC 残差分区越界");
            }
            int parameter = bits.readBits(parameterBits);
            if (parameter == escape) {
                int rawBits = bits.readBits(5);
                for (int i = 0; i < count; i++) {
                    out[index++] = rawBits == 0 ? 0 : readSigned(rawBits);
                }
            } else {
                for (int i = 0; i < count; i++) {
                    int quotient = bits.readUnary();
                    if (quotient > 1 << 20) {
                        throw new FormatException("FLAC 残差数据异常");
                    }
                    int remainder = parameter == 0 ? 0 : bits.readBits(parameter);
                    int value = (quotient << parameter) | remainder;
                    out[index++] = (value >>> 1) ^ -(value & 1);
                }
            }
        }
    }

    private int readSigned(int bitsToRead) throws IOException {
        int value = (int) bits.readBitsLong(bitsToRead);
        int shift = 32 - bitsToRead;
        return (value << shift) >> shift;
    }

    private void ensureCapacity(int blockSize) {
        if (channelData[0].length < blockSize) {
            for (int channel = 0; channel < channelData.length; channel++) {
                channelData[channel] = new int[blockSize];
            }
        }
    }

    // ------------------------------------------------------------------
    // Bit-level input with FLAC CRC tracking
    // ------------------------------------------------------------------

    private static final class BitReader implements Closeable {

        private final InputStream in;
        private int cur;
        private int available;
        private boolean trackCrc;
        private int crc8;
        private int crc16;

        BitReader(InputStream in) {
            this.in = in;
        }

        int readByteOrEof() throws IOException {
            if (available != 0) {
                throw new IllegalStateException("bit reader not byte aligned");
            }
            return in.read();
        }

        int readByte() throws IOException {
            int value = in.read();
            if (value < 0) {
                throw new EOFException("FLAC 数据提前结束");
            }
            updateCrc(value);
            return value;
        }

        int readByteNoCrc() throws IOException {
            if (available != 0) {
                throw new IllegalStateException("bit reader not byte aligned");
            }
            int value = in.read();
            if (value < 0) {
                throw new EOFException("FLAC 数据提前结束");
            }
            return value;
        }

        void beginFrame(int firstByte) {
            crc8 = 0;
            crc16 = 0;
            trackCrc = true;
            cur = firstByte;
            available = 8;
            updateCrc(firstByte);
        }

        int readBits(int count) throws IOException {
            return (int) readBitsLong(count);
        }

        long readBitsLong(int count) throws IOException {
            if (count < 0 || count > 32) {
                throw new IllegalArgumentException("bit count: " + count);
            }
            long value = 0;
            int left = count;
            while (left > 0) {
                if (available == 0) {
                    cur = readByte();
                    available = 8;
                }
                int take = Math.min(left, available);
                int shift = available - take;
                value = (value << take) | ((cur >>> shift) & ((1 << take) - 1));
                available -= take;
                left -= take;
            }
            return value;
        }

        int readUnary() throws IOException {
            int zeros = 0;
            while (true) {
                if (available == 0) {
                    cur = readByte();
                    available = 8;
                }
                int remaining = cur & ((1 << available) - 1);
                if (remaining == 0) {
                    zeros += available;
                    available = 0;
                    if (zeros > 1 << 20) {
                        throw new FormatException("FLAC 一元码异常");
                    }
                    continue;
                }
                int highest = 31 - Integer.numberOfLeadingZeros(remaining);
                zeros += available - 1 - highest;
                available = highest;
                return zeros;
            }
        }

        void alignToByte() {
            available = 0;
        }

        void skip(long count) throws IOException {
            if (count <= 0) {
                return;
            }
            if (available != 0) {
                throw new IllegalStateException("bit reader not byte aligned");
            }
            long left = count;
            byte[] buffer = new byte[8192];
            while (left > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (read < 0) {
                    throw new EOFException("FLAC 数据提前结束");
                }
                left -= read;
            }
        }

        int crc8() {
            return crc8;
        }

        int crc16() {
            return crc16;
        }

        void addCrc16(int value) {
            crc16 = ((crc16 << 8) & 0xFFFF) ^ CRC16[((crc16 >> 8) ^ (value & 0xFF)) & 0xFF];
        }

        private void updateCrc(int value) {
            if (!trackCrc) {
                return;
            }
            int b = value & 0xFF;
            crc8 = CRC8[(crc8 ^ b) & 0xFF];
            crc16 = ((crc16 << 8) & 0xFFFF) ^ CRC16[((crc16 >> 8) ^ b) & 0xFF];
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static final int[] CRC8 = new int[256];
    private static final int[] CRC16 = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int j = 0; j < 8; j++) {
                c = (c & 0x80) != 0 ? ((c << 1) ^ 0x07) & 0xFF : (c << 1) & 0xFF;
            }
            CRC8[i] = c;

            int d = i << 8;
            for (int j = 0; j < 8; j++) {
                d = (d & 0x8000) != 0 ? ((d << 1) ^ 0x8005) & 0xFFFF : (d << 1) & 0xFFFF;
            }
            CRC16[i] = d;
        }
    }
}
