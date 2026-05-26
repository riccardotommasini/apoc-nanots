package example;

import com.sun.jna.IntegerType;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

final class NanoTsBridge {

    private static final NanoTsNative NATIVE = NanoTsNativeLoader.load();

    private NanoTsBridge() {
    }

    static Stream<NanoTsFrame> query(String filePath,
                                     String streamTag,
                                     Long startTimestamp,
                                     Long endTimestamp,
                                     Long limit) {
        String normalizedFilePath = requireText(filePath, "filePath");
        String normalizedStreamTag = requireText(streamTag, "streamTag");
        long effectiveEnd = endTimestamp == null ? Long.MAX_VALUE : endTimestamp;

        if (startTimestamp != null && startTimestamp > effectiveEnd) {
            throw new IllegalArgumentException("startTimestamp must be less than or equal to endTimestamp.");
        }
        if (limit != null && limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero when provided.");
        }

        NanoTsFrameCursor cursor = new NanoTsFrameCursor(
                normalizedFilePath,
                normalizedStreamTag,
                startTimestamp,
                effectiveEnd,
                limit
        );

        Spliterator<NanoTsFrame> spliterator = Spliterators.spliteratorUnknownSize(
                cursor,
                Spliterator.ORDERED | Spliterator.NONNULL | Spliterator.IMMUTABLE
        );

        return StreamSupport.stream(spliterator, false).onClose(cursor::close);
    }

    static void allocateFile(String filePath, int blockSize, int blockCount) {
        int code = NATIVE.nanots_writer_allocate_file(filePath, blockSize, blockCount);
        NanoTsErrorCode.requireOk(code, "allocate NanoTS file " + filePath);
    }

    static NanoTsWriter openWriter(String filePath, boolean autoReclaim) {
        return new NanoTsWriter(filePath, autoReclaim);
    }

    private static String requireText(String value, String argumentName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(argumentName + " is required.");
        }
        return value;
    }

    static final class NanoTsFrame {
        private final long timestamp;
        private final long blockSequence;
        private final int flags;
        private final String metadata;
        private final byte[] payload;

        NanoTsFrame(long timestamp, long blockSequence, int flags, String metadata, byte[] payload) {
            this.timestamp = timestamp;
            this.blockSequence = blockSequence;
            this.flags = flags;
            this.metadata = metadata;
            this.payload = payload;
        }

        long timestamp() {
            return timestamp;
        }

        long blockSequence() {
            return blockSequence;
        }

        int flags() {
            return flags;
        }

        String metadata() {
            return metadata;
        }

        byte[] payload() {
            return payload;
        }
    }

    static final class NanoTsWriter implements AutoCloseable {
        private final Pointer handle;
        private boolean closed;

        NanoTsWriter(String filePath, boolean autoReclaim) {
            this.handle = NATIVE.nanots_writer_create(filePath, autoReclaim ? 1 : 0);
            if (this.handle == null) {
                throw new NanoTsException("Unable to create NanoTS writer for " + filePath + ".");
            }
        }

        NanoTsWriteContext createContext(String streamTag, String metadata) {
            ensureOpen();
            Pointer contextHandle = NATIVE.nanots_writer_create_context(handle, streamTag, metadata == null ? "" : metadata);
            if (contextHandle == null) {
                throw new NanoTsException("Unable to create NanoTS write context for stream '" + streamTag + "'.");
            }
            return new NanoTsWriteContext(contextHandle);
        }

        void write(NanoTsWriteContext context, byte[] payload, long timestamp, int flags) {
            ensureOpen();
            Objects.requireNonNull(context, "context");

            Pointer dataPointer = Pointer.NULL;
            SizeT size = new SizeT(0);
            if (payload != null && payload.length > 0) {
                dataPointer = new com.sun.jna.Memory(payload.length);
                dataPointer.write(0, payload, 0, payload.length);
                size = new SizeT(payload.length);
            }

            int code = NATIVE.nanots_writer_write(
                    handle,
                    context.handle,
                    dataPointer,
                    size,
                    timestamp,
                    (byte) flags
            );
            NanoTsErrorCode.requireOk(code, "write NanoTS frame at timestamp " + timestamp);
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("NanoTS writer is already closed.");
            }
        }

        @Override
        public void close() {
            if (!closed) {
                NATIVE.nanots_writer_destroy(handle);
                closed = true;
            }
        }
    }

    static final class NanoTsWriteContext implements AutoCloseable {
        private final Pointer handle;
        private boolean closed;

        NanoTsWriteContext(Pointer handle) {
            this.handle = handle;
        }

        @Override
        public void close() {
            if (!closed) {
                NATIVE.nanots_write_context_destroy(handle);
                closed = true;
            }
        }
    }

    private static final class NanoTsFrameCursor implements Iterator<NanoTsFrame>, AutoCloseable {
        private final Pointer iteratorHandle;
        private final long endTimestamp;
        private long remaining;
        private boolean closed;
        private NanoTsFrame nextFrame;

        NanoTsFrameCursor(String filePath,
                          String streamTag,
                          Long startTimestamp,
                          long endTimestamp,
                          Long limit) {
            this.iteratorHandle = NATIVE.nanots_iterator_create(filePath, streamTag);
            this.endTimestamp = endTimestamp;
            this.remaining = limit == null ? -1L : limit;

            if (iteratorHandle == null) {
                throw new NanoTsException("Unable to open NanoTS iterator for file '" + filePath + "' and stream '"
                        + streamTag + "'. Ensure the file exists and the native library is configured correctly.");
            }

            if (startTimestamp != null) {
                int seekCode = NATIVE.nanots_iterator_find(iteratorHandle, startTimestamp);
                if (NanoTsErrorCode.isEmptyResult(seekCode)) {
                    finish();
                    return;
                }
                NanoTsErrorCode.requireOk(seekCode, "seek NanoTS iterator to timestamp " + startTimestamp);
            }

            if (NATIVE.nanots_iterator_valid(iteratorHandle) == 0) {
                finish();
                return;
            }

            advanceToNextFrame();
        }

        @Override
        public boolean hasNext() {
            return nextFrame != null;
        }

        @Override
        public NanoTsFrame next() {
            if (!hasNext()) {
                throw new NoSuchElementException("No more NanoTS frames are available.");
            }

            NanoTsFrame current = nextFrame;
            nextFrame = null;

            if (remaining > 0) {
                remaining--;
                if (remaining == 0) {
                    finish();
                    return current;
                }
            }

            int advanceCode = NATIVE.nanots_iterator_next(iteratorHandle);
            NanoTsErrorCode.requireOk(advanceCode, "advance NanoTS iterator");
            advanceToNextFrame();
            return current;
        }

        private void advanceToNextFrame() {
            if (closed || NATIVE.nanots_iterator_valid(iteratorHandle) == 0) {
                finish();
                return;
            }

            NanoTsFrameInfo frameInfo = new NanoTsFrameInfo();
            int readCode = NATIVE.nanots_iterator_get_current_frame(iteratorHandle, frameInfo);
            NanoTsErrorCode.requireOk(readCode, "read current NanoTS frame");
            frameInfo.read();

            if (frameInfo.timestamp > endTimestamp) {
                finish();
                return;
            }

            int payloadSize = Math.toIntExact(frameInfo.size.longValue());
            byte[] payload = payloadSize == 0
                    ? new byte[0]
                    : frameInfo.data.getByteArray(0, payloadSize);

            String metadata = NATIVE.nanots_iterator_current_metadata(iteratorHandle);
            nextFrame = new NanoTsFrame(
                    frameInfo.timestamp,
                    frameInfo.blockSequence,
                    Byte.toUnsignedInt(frameInfo.flags),
                    metadata == null ? "" : metadata,
                    payload
            );
        }

        private void finish() {
            nextFrame = null;
            close();
        }

        @Override
        public void close() {
            if (!closed) {
                NATIVE.nanots_iterator_destroy(iteratorHandle);
                closed = true;
            }
        }
    }

    private interface NanoTsNative extends Library {
        int nanots_writer_allocate_file(String fileName, int blockSize, int nBlocks);

        Pointer nanots_writer_create(String fileName, int autoReclaim);

        void nanots_writer_destroy(Pointer writer);

        Pointer nanots_writer_create_context(Pointer writer, String streamTag, String metadata);

        void nanots_write_context_destroy(Pointer context);

        int nanots_writer_write(Pointer writer,
                                Pointer context,
                                Pointer data,
                                SizeT size,
                                long timestamp,
                                byte flags);

        Pointer nanots_iterator_create(String fileName, String streamTag);

        void nanots_iterator_destroy(Pointer iterator);

        int nanots_iterator_valid(Pointer iterator);

        int nanots_iterator_get_current_frame(Pointer iterator, NanoTsFrameInfo frameInfo);

        int nanots_iterator_next(Pointer iterator);

        int nanots_iterator_find(Pointer iterator, long timestamp);

        String nanots_iterator_current_metadata(Pointer iterator);
    }

    private static final class NanoTsNativeLoader {
        private NanoTsNativeLoader() {
        }

        static NanoTsNative load() {
            String configuredPath = System.getProperty("nanots.library.path");
            if (configuredPath == null || configuredPath.isBlank()) {
                configuredPath = System.getenv("NANOTS_LIBRARY_PATH");
            }

            if (configuredPath != null && !configuredPath.isBlank()) {
                Path configuredLibrary = Path.of(configuredPath).toAbsolutePath().normalize();
                if (!Files.exists(configuredLibrary)) {
                    throw new NanoTsException("NanoTS native library was configured at '" + configuredLibrary
                            + "' but no file exists there.");
                }
                return Native.load(configuredLibrary.toString(), NanoTsNative.class);
            }

            for (Path candidate : defaultCandidates()) {
                if (Files.exists(candidate)) {
                    return Native.load(candidate.toAbsolutePath().normalize().toString(), NanoTsNative.class);
                }
            }

            try {
                return Native.load("nanots", NanoTsNative.class);
            } catch (UnsatisfiedLinkError fallbackError) {
                throw new NanoTsException(
                        "Unable to load the NanoTS native library. Set -Dnanots.library.path or NANOTS_LIBRARY_PATH "
                                + "to the full path of libnanots for your platform.",
                        fallbackError
                );
            }
        }

        private static List<Path> defaultCandidates() {
            String extension = libraryExtension();
            Path cwd = Path.of("").toAbsolutePath().normalize();
            List<String> libraryNames = defaultLibraryNames(extension);
            return libraryNames.stream()
                    .flatMap(libraryName -> Stream.of(
                            cwd.resolve("../nanots/build/" + libraryName).normalize(),
                            cwd.resolve("../nanots/build/Release/" + libraryName).normalize(),
                            cwd.resolve("../nanots/build/Debug/" + libraryName).normalize(),
                            cwd.resolve("../nanots/" + libraryName).normalize()
                    ))
                    .toList();
        }

        private static List<String> defaultLibraryNames(String extension) {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                return List.of("nanots." + extension, "libnanots." + extension);
            }
            return List.of("libnanots." + extension);
        }

        private static String libraryExtension() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                return "dll";
            }
            if (os.contains("mac")) {
                return "dylib";
            }
            return "so";
        }
    }

    private enum NanoTsErrorCode {
        OK(0, "ok"),
        CANT_OPEN(1, "cannot open file"),
        SCHEMA(2, "schema error"),
        NO_FREE_BLOCKS(3, "no free blocks available"),
        INVALID_BLOCK_SIZE(4, "invalid block size"),
        DUPLICATE_STREAM_TAG(5, "duplicate stream tag"),
        UNABLE_TO_CREATE_SEGMENT(6, "unable to create segment"),
        UNABLE_TO_CREATE_SEGMENT_BLOCK(7, "unable to create segment block"),
        NON_MONOTONIC_TIMESTAMP(8, "timestamp is not monotonic"),
        ROW_SIZE_TOO_BIG(9, "row size is too big"),
        UNABLE_TO_ALLOCATE_FILE(10, "unable to allocate file"),
        INVALID_ARGUMENT(11, "invalid argument"),
        UNKNOWN(12, "unknown error"),
        NOT_FOUND(13, "not found");

        private final int code;
        private final String message;

        NanoTsErrorCode(int code, String message) {
            this.code = code;
            this.message = message;
        }

        static void requireOk(int code, String action) {
            if (code == OK.code) {
                return;
            }
            throw new NanoTsException("NanoTS failed to " + action + ": " + describe(code) + " (" + code + ").");
        }

        static boolean isEmptyResult(int code) {
            return code == INVALID_ARGUMENT.code || code == NOT_FOUND.code;
        }

        private static String describe(int code) {
            for (NanoTsErrorCode value : values()) {
                if (value.code == code) {
                    return value.message;
                }
            }
            return "unrecognized error";
        }
    }

    private static final class NanoTsException extends RuntimeException {
        NanoTsException(String message) {
            super(message);
        }

        NanoTsException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    @Structure.FieldOrder({"data", "size", "flags", "timestamp", "blockSequence"})
    public static final class NanoTsFrameInfo extends Structure {
        public Pointer data;
        public SizeT size = new SizeT();
        public byte flags;
        public long timestamp;
        public long blockSequence;
    }

    public static final class SizeT extends IntegerType {
        public SizeT() {
            this(0);
        }

        public SizeT(long value) {
            super(Native.SIZE_T_SIZE, value, true);
        }
    }
}
