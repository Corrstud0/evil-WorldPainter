package org.pepsoft.util;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A configurable-sized cube of values packed into a {@code long} array of indexes and a linear palette.
 *
 * <p>The values are also stored that way in memory, since an export needs a very large number of these. An index takes
 * no space at all as long as all values are the same, and otherwise four, eight or sixteen bits.
 *
 * <p>This class is not thread safe, not even for changes to different values, except for concurrent reads.
 */
public class PackedArrayCube<T> {
    /**
     * Create an empty packed array cube of the specified size.
     *
     * @param size            Length of one edge of the cube.
     * @param minimumWordSize The minimum word size for the packed data. In Minecraft this varies, from 4 for block
     *                        states (resulting in unnecessarily large arrays) to 1 for biomes.
     * @param straddleLongs   Whether palette indexes are allowed to straddle two longs in the packed data array. It
     *                        seems that Minecraft 1.15 supports this, whereas Minecraft 1.16+ does not.
     * @param type            The type of values to be stored in the packed array cube.
     */
    public PackedArrayCube(int size, int minimumWordSize, boolean straddleLongs, Class<T> type) {
        this.minimumWordSize = minimumWordSize;
        this.straddleLongs = straddleLongs;
        this.type = type;
        bitsPerCoordinate = getWordSize(size);
        arraySize = size * size * size;
        palette = createArray(1);
        paletteSize = 1;
    }

    /**
     * Create a packed array cube of the specified size by unpacking an existing data array and palette.
     *
     * @param size            Length of one edge of the cube.
     * @param data            The data array to unpack. It is not modified, but may be referenced by the new cube, so it
     *                        should not be modified afterwards.
     * @param palette         The palette of values.
     * @param minimumWordSize The minimum word size for the packed data. In Minecraft this varies, from 4 for block
     *                        states (resulting in unnecessarily large arrays) to 1 for biomes.
     * @param straddleLongs   Whether palette indexes are allowed to straddle two longs in the packed data array. It
     *                        seems that Minecraft 1.15 supports this, whereas Minecraft 1.16+ does not.
     * @param type            The type of values to be stored in the packed array cube.
     */
    public PackedArrayCube(int size, long[] data, T[] palette, int minimumWordSize, boolean straddleLongs, Class<T> type) {
        this(size, minimumWordSize, straddleLongs, type);

        // Sanity check
        for (int i = 0; i < palette.length; i++) {
            if ((palette[i] != null) && (! type.isAssignableFrom(palette[i].getClass()))) {
                throw new IllegalArgumentException("Palette[" + i + "] is not a " + type.getSimpleName() + " (actual type: " + palette[i].getClass().getName() + "; value: " + palette[i] + ")");
            }
        }

        this.palette = createArray(palette.length);
        System.arraycopy(palette, 0, this.palette, 0, palette.length);
        paletteSize = palette.length;
        final int wordSize = Math.max(minimumWordSize, getWordSize(palette.length));
        if ((wordSize == 4) && (data.length == (arraySize >> 4))) {
            // The same format as is used here
            this.data = data;
            dataShared = true;
            setWordShift(2);
            if (paletteSize < 16) {
                for (int i = 0; i < arraySize; i++) {
                    checkIndex(getIndex(i), palette.length);
                }
            }
            return;
        }

        allocate();
        final int expectedPackedDataArrayLengthInBytes = wordSize * arraySize / 8;
        final long mask = (1L << wordSize) - 1;
        if ((wordSize != 4) && ((data.length * 8) == expectedPackedDataArrayLengthInBytes)) {
            // The values are packed without any gaps, and may therefore straddle two longs
            for (int i = 0; i < arraySize; i++) {
                final int bit = i * wordSize, shift = bit & 63;
                long value = data[bit >> 6] >>> shift;
                if (shift + wordSize > 64) {
                    value |= data[(bit >> 6) + 1] << (64 - shift);
                }
                setIndex(i, checkIndex((int) (value & mask), palette.length));
            }
        } else {
            // A weird format where the values are packed per long (leaving bits unused)
            final int wordsPerLong = 64 / wordSize, valueCount = (wordSize == 4) ? arraySize : Math.min(arraySize, data.length * wordsPerLong);
            if (valueCount < arraySize) {
                // The rest is empty
                System.arraycopy(palette, 0, this.palette = createArray(palette.length + 1), 0, palette.length);
                paletteSize = palette.length + 1;
                allocate();
                for (int i = valueCount; i < arraySize; i++) {
                    setIndex(i, palette.length);
                }
            }
            for (int i = 0; i < valueCount; i++) {
                setIndex(i, checkIndex((int) ((data[i / wordsPerLong] >>> ((i % wordsPerLong) * wordSize)) & mask), palette.length));
            }
        }
    }

    public T getValue(int x, int y, int z) {
        return palette[getIndex(offset(x, y, z))];
    }

    public void setValue(int x, int y, int z, T value) {
        int index = lastIndex;
        if ((index >= paletteSize) || (palette[index] != value)) {
            index = findOrAdd(value);
            lastIndex = index;
        }
        if (data == null) {
            if (index == 0) {
                return;
            }
            allocate();
        } else if (dataShared) {
            data = data.clone();
            dataShared = false;
        }
        setIndex(offset(x, y, z), index);
    }

    public void fill(T value) {
        palette = createArray(1);
        palette[0] = value;
        paletteSize = 1;
        data = null;
        dataShared = false;
        setWordShift(0);
    }

    public boolean isEmpty() {
        if (data == null) {
            return palette[0] == null;
        }
        for (int i = 0; i < arraySize; i++) {
            if (palette[getIndex(i)] != null) {
                return false;
            }
        }
        return true;
    }

    /**
     * Pack the data into a palette and a {@code long} array. {@code null} values are not replaced and if any of the
     * values are {@code null}, the palette will contain a {@code null} entry.
     *
     * @return The packed data.
     */
    public PackedData pack() {
        return pack(null);
    }

    /**
     * Pack the data into a palette and a {@code long} array.
     *
     * @param nullSubstitute The value to replace {@code null} values with, if any. May be {@code null}, in which case
     *                       one of the palette entries may be {@code null}.
     * @return The packed data.
     */
    public PackedData pack(T nullSubstitute) {
        // Create the palette, containing only the values that are actually in use, in the order in which they occur. We
        // have to do this first, because otherwise we don't know how many bits the indices will be and therefore how
        // big to make the data array
        final List<T> packedPalette = new ArrayList<>();
        final int[] packedIndices = new int[paletteSize];
        Arrays.fill(packedIndices, -1);
        for (int i = 0; i < arraySize; i++) {
            final int index = getIndex(i);
            if (packedIndices[index] == -1) {
                final T value = (palette[index] == null) ? nullSubstitute : palette[index];
                int packedIndex = packedPalette.indexOf(value);
                if (packedIndex == -1) {
                    packedIndex = packedPalette.size();
                    packedPalette.add(value);
                }
                packedIndices[index] = packedIndex;
            }
        }

        // Create the data array and fill it, using the appropriate length palette indices so that it just fits
        final int packedWordSize = Math.max(getWordSize(packedPalette.size()), minimumWordSize);
        final long[] packedData;
        if (straddleLongs) {
            packedData = new long[(arraySize * packedWordSize + 63) >> 6];
            for (int i = 0; i < arraySize; i++) {
                final long index = packedIndices[getIndex(i)];
                final int bit = i * packedWordSize, shift = bit & 63;
                packedData[bit >> 6] |= index << shift;
                if (shift + packedWordSize > 64) {
                    packedData[(bit >> 6) + 1] |= index >>> (64 - shift);
                }
            }
        } else {
            final int wordsPerLong = 64 / packedWordSize;
            packedData = new long[(arraySize + wordsPerLong - 1) / wordsPerLong];
            for (int i = 0, offset = 0; offset < arraySize; i++) {
                long value = 0;
                for (int shift = 0; (shift < wordsPerLong * packedWordSize) && (offset < arraySize); shift += packedWordSize) {
                    value |= (long) packedIndices[getIndex(offset++)] << shift;
                }
                packedData[i] = value;
            }
        }
        return new PackedData(packedData, packedPalette.toArray(createArray(packedPalette.size())));
    }

    private int offset(int x, int y, int z) {
        return x | ((y | (z << bitsPerCoordinate)) << bitsPerCoordinate);
    }

    private int getIndex(int offset) {
        final long[] data = this.data;
        return (data == null) ? 0 : ((int) (data[offset >> longShift] >>> ((offset & longMask) << wordShift)) & wordMask);
    }

    private void setIndex(int offset, int index) {
        final int shift = (offset & longMask) << wordShift;
        data[offset >> longShift] = (data[offset >> longShift] & ~((long) wordMask << shift)) | ((long) index << shift);
    }

    private static int checkIndex(int index, int paletteSize) {
        if (index >= paletteSize) {
            throw new ArrayIndexOutOfBoundsException("Index " + index + " out of bounds for palette of length " + paletteSize);
        }
        return index;
    }

    /**
     * Get the index in the palette of a value, adding it, and making room for it, if necessary.
     */
    private int findOrAdd(T value) {
        for (int i = 0; i < paletteSize; i++) {
            if (palette[i] == value) {
                return i;
            }
        }
        if (value != null) {
            for (int i = 0; i < paletteSize; i++) {
                if (value.equals(palette[i])) {
                    return i;
                }
            }
        }
        if ((data != null) && (paletteSize > wordMask)) {
            // Values that have been overwritten may still be in the palette. If there are only a few of those then don't
            // bother, otherwise this might have to be done over and over again
            removeUnused();
            if (paletteSize > (wordMask + 1) / 4 * 3) {
                widen();
            }
        }
        if (paletteSize == palette.length) {
            palette = Arrays.copyOf(palette, paletteSize * 2);
        }
        palette[paletteSize] = value;
        return paletteSize++;
    }

    private void removeUnused() {
        final int[] newIndices = new int[paletteSize];
        Arrays.fill(newIndices, -1);
        final T[] newPalette = createArray(palette.length);
        final long[] newData = new long[data.length];
        int newSize = 0;
        for (int i = 0; i < arraySize; i++) {
            final int index = getIndex(i);
            if (newIndices[index] == -1) {
                newPalette[newSize] = palette[index];
                newIndices[index] = newSize++;
            }
            newData[i >> longShift] |= (long) newIndices[index] << ((i & longMask) << wordShift);
        }
        palette = newPalette;
        paletteSize = newSize;
        data = newData;
        dataShared = false;
    }

    /**
     * Double the size of the indices.
     */
    private void widen() {
        final int[] indices = new int[arraySize];
        for (int i = 0; i < arraySize; i++) {
            indices[i] = getIndex(i);
        }
        setWordShift(wordShift + 1);
        data = new long[(arraySize + longMask) >> longShift];
        dataShared = false;
        for (int i = 0; i < arraySize; i++) {
            setIndex(i, indices[i]);
        }
    }

    /**
     * Create the indices, all of them zero, with room for at least the current palette.
     */
    private void allocate() {
        setWordShift((paletteSize <= 16) ? 2 : ((paletteSize <= 256) ? 3 : 4));
        data = new long[(arraySize + longMask) >> longShift];
        dataShared = false;
    }

    private void setWordShift(int wordShift) {
        this.wordShift = wordShift;
        longShift = 6 - wordShift;
        longMask = (1 << longShift) - 1;
        wordMask = (1 << (1 << wordShift)) - 1;
    }

    @SuppressWarnings("unchecked") // Guaranteed by Java library
    private T[] createArray(int length) {
        return (T[]) Array.newInstance(type, length);
    }

    /**
     * Get the number of bits needed to distinguish between a number of values.
     */
    private static int getWordSize(int valueCount) {
        return (valueCount > 1) ? (32 - Integer.numberOfLeadingZeros(valueCount - 1)) : 0;
    }

    private final Class<T> type;
    private final int arraySize, minimumWordSize, bitsPerCoordinate;
    private final boolean straddleLongs;
    /** The values that may be in use. */
    private T[] palette;
    private int paletteSize, lastIndex;
    /** The indices in the palette, or {@code null} if all of them are zero. */
    private long[] data;
    /** Whether the indices belong to someone else, and should be copied before changing them. */
    private boolean dataShared;
    /** The size in bits of an index is {@code 1 << wordShift}, and the number of indices in a long {@code 1 << longShift}. */
    private int wordShift, longShift, longMask, wordMask;

    public class PackedData {
        public PackedData(long[] data, T[] palette) {
            this.data = data;
            this.palette = palette;
        }

        public final long[] data;
        public final T[] palette;
    }
}
