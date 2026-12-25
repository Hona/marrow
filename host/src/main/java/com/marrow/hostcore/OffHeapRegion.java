package com.marrow.hostcore;

/**
 * Bounds-checked, little-endian off-heap memory region shared between Java and native Blood code.
 *
 * <p>Implementations back the view with either a Java 25 {@code MemorySegment} (FFM backend) or
 * a direct {@code ByteBuffer} pinned for the lifetime of its owner (JNI backend). Every primitive
 * accessor uses little-endian byte order, matching {@link HostAbi} and Blood {@code wire}.
 */
public interface OffHeapRegion {
    /** Native base address of this aligned region, or {@code 0L} when running without a native pointer. */
    long address();

    /** Usable byte length of this aligned region. */
    long byteSize();

    /** Returns {@code true} when a scoped region's lifetime has been closed. */
    default boolean isClosed() {
        return false;
    }

    byte getByte(long offset);
    short getShort(long offset);
    int getInt(long offset);
    long getLong(long offset);
    float getFloat(long offset);
    double getDouble(long offset);

    void putByte(long offset, byte value);
    void putShort(long offset, short value);
    void putInt(long offset, int value);
    void putLong(long offset, long value);
    void putFloat(long offset, float value);
    void putDouble(long offset, double value);

    /** Copies {@code len} bytes from {@code offset} into {@code dst[dstOff .. dstOff + len)}. */
    void getBytes(long offset, byte[] dst, int dstOff, int len);

    /** Copies {@code len} bytes from {@code src[srcOff .. srcOff + len)} into {@code offset}. */
    void putBytes(long offset, byte[] src, int srcOff, int len);

    /**
     * Loads a 64-bit little-endian integer with acquire memory ordering.
     * {@code offset} must be 8-byte aligned.
     */
    long loadLongAcquire(long offset);

    /**
     * Stores a 64-bit little-endian integer with release memory ordering.
     * {@code offset} must be 8-byte aligned.
     */
    void storeLongRelease(long offset, long value);

    /** Zero-fills {@code len} bytes starting at {@code offset}. */
    void fillZero(long offset, long len);

    default void clear() {
        fillZero(0L, byteSize());
    }

    default short getShortLE(long offset) {
        return getShort(offset);
    }

    default int getIntLE(long offset) {
        return getInt(offset);
    }

    default long getLongLE(long offset) {
        return getLong(offset);
    }

    default float getFloatLE(long offset) {
        return getFloat(offset);
    }

    default double getDoubleLE(long offset) {
        return getDouble(offset);
    }

    default void putShortLE(long offset, short value) {
        putShort(offset, value);
    }

    default void putIntLE(long offset, int value) {
        putInt(offset, value);
    }

    default void putLongLE(long offset, long value) {
        putLong(offset, value);
    }

    default void putFloatLE(long offset, float value) {
        putFloat(offset, value);
    }

    default void putDoubleLE(long offset, double value) {
        putDouble(offset, value);
    }

    default long getLongAcquireLE(long offset) {
        return loadLongAcquire(offset);
    }

    default void putLongReleaseLE(long offset, long value) {
        storeLongRelease(offset, value);
    }

    default void copyFrom(long dstOffset, byte[] src, int srcOff, int len) {
        putBytes(dstOffset, src, srcOff, len);
    }

    default void copyTo(long srcOffset, byte[] dst, int dstOff, int len) {
        getBytes(srcOffset, dst, dstOff, len);
    }
}
