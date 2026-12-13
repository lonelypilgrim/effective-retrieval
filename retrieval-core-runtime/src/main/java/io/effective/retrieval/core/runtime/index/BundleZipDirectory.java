package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TreeMap;

import static io.effective.retrieval.core.runtime.index.BundleArchive.limit;
import static io.effective.retrieval.core.runtime.index.BundleArchive.malformed;
import static io.effective.retrieval.core.runtime.index.BundleArchive.unsafe;

/** Bounded structural preflight before the JDK ZIP reader allocates its central-directory index. */
final class BundleZipDirectory {
    private static final long U32_MAX = 0xffffffffL;
    private static final int END_BYTES = 22;
    private static final int CENTRAL_HEADER = 46;
    private static final int LOCAL_HEADER = 30;

    private BundleZipDirectory() {}

    static void check(Path archive, BundleLimits limits) throws IOException {
        try (var file = new RandomAccessFile(archive.toFile(), "r")) {
            Footer end = footer(file);
            checkLimits(end, limits);
            var localSpans = new TreeMap<Long, Span>();
            file.seek(end.start());
            for (long i = 0; i < end.count(); i++) {
                if (end.boundary() - file.getFilePointer() < CENTRAL_HEADER) {
                    throw malformed();
                }
                var header = read(file, CENTRAL_HEADER);
                if (header.getInt(0) != 0x02014b50 || u16(header, 34) != 0) {
                    throw malformed();
                }
                int nameLength = u16(header, 28);
                int extraLength = u16(header, 30);
                int commentLength = u16(header, 32);
                limit("member name bytes", nameLength, limits.nameBytes());
                long next = file.getFilePointer() + nameLength + extraLength + commentLength;
                if (nameLength == 0 || next > end.boundary()) {
                    throw malformed();
                }
                var name = read(file, nameLength).array();
                checkKind(header, name[name.length - 1] == '/');
                var span = local(file, header, read(file, extraLength), name, end.start());
                if (localSpans.put(span.start(), span) != null) {
                    throw malformed();
                }
                file.seek(next);
            }
            if (file.getFilePointer() != end.boundary()) {
                throw malformed();
            }
            long next = end.start();
            for (var span : localSpans.descendingMap().values()) {
                long descriptorBytes = next - span.end();
                boolean valid = span.descriptor()
                        ? descriptorBytes == 12 || descriptorBytes == 16 || descriptorBytes == 20 || descriptorBytes == 24
                        : descriptorBytes == 0;
                if (!valid) {
                    throw malformed();
                }
                next = span.start();
            }
            if (next != 0) {
                throw malformed();
            }
        }
    }

    static void checkWrittenFooter(Path archive, BundleLimits limits) throws IOException {
        try (var file = new RandomAccessFile(archive.toFile(), "r")) {
            checkLimits(footer(file), limits);
        }
    }

    private static void checkLimits(Footer end, BundleLimits limits) throws IOException {
        limit("central directory bytes", end.bytes(), limits.centralBytes());
        limit("entry count", end.count(), limits.entries());
    }

    private static Span local(RandomAccessFile file, ByteBuffer central, ByteBuffer extra, byte[] name,
                              long centralStart) throws IOException {
        long compressed = u32(central, 20);
        long offset = u32(central, 42);
        boolean largeSize = u32(central, 24) == U32_MAX;
        if (offset == U32_MAX || compressed == U32_MAX || largeSize) {
            ByteBuffer zip64 = zip64Extra(extra);
            if (largeSize) {
                readZip64Long(zip64);
            }
            if (compressed == U32_MAX) {
                compressed = readZip64Long(zip64);
            }
            if (offset == U32_MAX) {
                offset = readZip64Long(zip64);
            }
        }
        if (offset > centralStart - LOCAL_HEADER) {
            throw malformed();
        }
        file.seek(offset);
        var header = read(file, LOCAL_HEADER);
        int flags = u16(central, 8);
        if (header.getInt(0) != 0x04034b50 || u16(header, 6) != flags
                || u16(header, 8) != u16(central, 10) || u16(header, 26) != name.length
                || !Arrays.equals(name, read(file, name.length).array())) {
            throw malformed();
        }
        long data = file.getFilePointer() + u16(header, 28);
        if (data > centralStart || compressed > centralStart - data) {
            throw malformed();
        }
        return new Span(offset, data + compressed, (flags & 8) != 0);
    }

    private static ByteBuffer zip64Extra(ByteBuffer extra) throws IOException {
        while (extra.remaining() >= 4) {
            int kind = Short.toUnsignedInt(extra.getShort());
            int length = Short.toUnsignedInt(extra.getShort());
            if (length > extra.remaining()) {
                throw malformed();
            }
            if (kind == 1) {
                return extra.slice(extra.position(), length).order(ByteOrder.LITTLE_ENDIAN);
            }
            extra.position(extra.position() + length);
        }
        throw malformed();
    }

    private static long readZip64Long(ByteBuffer value) throws IOException {
        if (value.remaining() < Long.BYTES) {
            throw malformed();
        }
        long result = value.getLong();
        if (result < 0) {
            throw malformed();
        }
        return result;
    }

    private static void checkKind(ByteBuffer header, boolean directory) throws IOException {
        int host = Byte.toUnsignedInt(header.get(5));
        int attributes = header.getInt(38);
        int kind = attributes >>> 16 & 0170000;
        if (((host == 3 || host == 19) && kind != 0 && kind != (directory ? 0040000 : 0100000))
                || (attributes & 16) != 0 && !directory) {
            throw unsafe();
        }
    }

    private static Footer footer(RandomAccessFile file) throws IOException {
        int size = (int) Math.min(file.length(), END_BYTES + 0xffff);
        file.seek(file.length() - size);
        var tail = read(file, size);
        for (int at = size - END_BYTES; at >= 0; at--) {
            if (tail.getInt(at) != 0x06054b50 || u16(tail, at + 20) != size - at - END_BYTES) {
                continue;
            }
            long boundary = file.length() - size + at;
            long count = u16(tail, at + 10);
            long bytes = u32(tail, at + 12);
            long start = u32(tail, at + 16);
            if (u16(tail, at + 4) != 0 || u16(tail, at + 6) != 0 || count != u16(tail, at + 8)) {
                throw malformed();
            }
            if (boundary >= 20) {
                file.seek(boundary - 20);
                var locator = read(file, 20);
                if (locator.getInt(0) == 0x07064b50) {
                    return zip64Footer(file, locator, boundary - 20, count, bytes, start);
                }
            }
            return extent(count, bytes, start, boundary);
        }
        throw malformed();
    }

    private static Footer zip64Footer(RandomAccessFile file, ByteBuffer locator, long boundary,
                                      long shortCount, long shortBytes, long shortStart) throws IOException {
        long offset = locator.getLong(8);
        if (locator.getInt(4) != 0 || locator.getInt(16) != 1 || offset < 0 || offset > boundary - 56) {
            throw malformed();
        }
        file.seek(offset);
        var end = read(file, 56);
        long count = end.getLong(32);
        long bytes = end.getLong(40);
        long start = end.getLong(48);
        if (end.getInt(0) != 0x06064b50 || end.getLong(4) != boundary - offset - 12
                || end.getInt(16) != 0 || end.getInt(20) != 0 || count != end.getLong(24)
                || shortCount != 0xffff && shortCount != count
                || shortBytes != U32_MAX && shortBytes != bytes || shortStart != U32_MAX && shortStart != start) {
            throw malformed();
        }
        return extent(count, bytes, start, offset);
    }

    private static Footer extent(long count, long bytes, long start, long boundary) throws IOException {
        if (count < 0 || bytes < 0 || start < 0 || start > boundary || bytes != boundary - start
                || count > bytes / CENTRAL_HEADER) {
            throw malformed();
        }
        return new Footer(count, bytes, start, boundary);
    }

    private static ByteBuffer read(RandomAccessFile file, int size) throws IOException {
        byte[] bytes = new byte[size];
        file.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int u16(ByteBuffer bytes, int offset) {
        return Short.toUnsignedInt(bytes.getShort(offset));
    }

    private static long u32(ByteBuffer bytes, int offset) {
        return Integer.toUnsignedLong(bytes.getInt(offset));
    }

    private record Footer(long count, long bytes, long start, long boundary) {}
    private record Span(long start, long end, boolean descriptor) {}
}
