package org.mcserver.acceleration;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.ByteOrder;
import java.nio.file.Path;
import static java.lang.foreign.ValueLayout.*;

final class NativeLibrary {
    static final int ABI = 1;
    private final MethodHandle pack;
    private final MethodHandle readout;
    private final MethodHandle growth;
    private final MethodHandle count4;
    private final NativeBufferPool pool = new NativeBufferPool();
    final String kernel;

    NativeLibrary(Path library, String kernel) {
        if (ADDRESS.byteSize() != 8 || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN)
            throw new IllegalStateException("64-bit little-endian host required");
        Linker linker = Linker.nativeLinker();
        SymbolLookup symbols = SymbolLookup.libraryLookup(library.toAbsolutePath(), Arena.global());
        MethodHandle version = linker.downcallHandle(symbols.findOrThrow("mc_native_abi_version"),
            FunctionDescriptor.of(JAVA_INT));
        int actual;
        try {
            actual = (int) version.invokeExact();
        } catch (Throwable failure) {
            throw propagate(failure);
        }
        if (actual != ABI) throw new IllegalStateException("mc_native ABI " + actual + " expected " + ABI);
        this.kernel = kernel;
        String symbol = switch (kernel) {
            case "neon", "scalar" -> "mc_pack_palette4_" + kernel;
            case "auto" -> "mc_pack_palette4";
            default -> throw new IllegalArgumentException("Unknown kernel " + kernel);
        };
        pack = linker.downcallHandle(symbols.findOrThrow(symbol),
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
        String readSymbol = kernel.equals("scalar") ? "mc_readout_palette4_scalar" : "mc_readout_palette4";
        readout = symbols.find(readSymbol).map(address -> linker.downcallHandle(address,
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG))).orElse(null);
        String growSymbol = kernel.equals("scalar") ? "mc_grow_palette4_scalar" : "mc_grow_palette4";
        growth = symbols.find(growSymbol).map(address -> linker.downcallHandle(address,
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG))).orElse(null);
        String countSymbol = switch (kernel) {
            case "scalar" -> "mc_count_palette4_scalar";
            case "neon" -> "mc_count_palette4_neon";
            default -> "mc_count_palette4";
        };
        count4 = symbols.find(countSymbol).map(address -> linker.downcallHandle(address,
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG))).orElse(null);
    }

    boolean hasReadout() { return readout != null; }
    boolean hasGrowth() { return growth != null; }
    boolean hasBlockCount() { return count4 != null; }

    // Reuse the existing 18 KiB pool slot: output (2 KiB) holds private words copy,
    // input[0..64) holds counts16, input[64..8256) holds up to 4096 tagged u16 coords.
    int count4(long[] raw, int rtMask, int[] counts, short[] rtCoords) {
        if (raw.length != 256 || counts.length < 16 || (rtMask != 0 && rtCoords.length < 4096))
            throw new IllegalArgumentException("Invalid count4 buffers");
        if ((rtMask & ~0xFFFF) != 0)
            throw new IllegalArgumentException("Invalid rtMask " + rtMask);
        var buffers = pool.borrow();
        if (buffers == null) return -1;
        try {
            MemorySegment words = buffers.output();
            MemorySegment countsSeg = buffers.countOut();
            MemorySegment coordsSeg = rtMask == 0 ? MemorySegment.NULL : buffers.coordsOut();
            MemorySegment.copy(raw, 0, words, JAVA_LONG, 0, 256);
            int rtCount;
            try {
                rtCount = (int) count4.invokeExact(words, 256L, rtMask, countsSeg, 16L, coordsSeg, rtMask == 0 ? 0L : 4096L);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
            if (rtCount < 0 || rtCount > 4096 || (rtMask == 0 && rtCount != 0))
                throw new IllegalStateException("mc_count_palette4 status=" + rtCount);
            MemorySegment.copy(countsSeg, JAVA_INT, 0, counts, 0, 16);
            if (rtCount > 0) {
                MemorySegment.copy(coordsSeg, JAVA_SHORT, 0, rtCoords, 0, rtCount);
            }
            return rtCount;
        } finally {
            pool.release(buffers);
        }
    }

    // Reuse the packing buffers in reverse. Only the private word copy is overwritten.
    // For a shadow call the Java mapping is ID -> index. A native call returns index -> ID.
    int grow4(long[] raw, long[] words, int[] order) {
        if (raw.length != 256 || words.length != 342 || order.length < 16)
            throw new IllegalArgumentException("Invalid growth buffers");
        var buffers = pool.borrow();
        if (buffers == null) return 0;
        try {
            var scratch = buffers.output();
            var result = buffers.input();
            MemorySegment.copy(raw, 0, scratch, JAVA_LONG, 0, 256);
            int count;
            try {
                count = (int) growth.invokeExact(scratch, 256L, result, 342L);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
            if (count < 1 || count > 16) throw new IllegalStateException("Invalid growth count " + count);
            int seen = 0;
            for (int i = 0; i < count; ++i) {
                int id = Byte.toUnsignedInt(scratch.get(JAVA_BYTE, i));
                if (id >= 16 || (seen & (1 << id)) != 0) throw new IllegalStateException("Invalid growth order");
                seen |= 1 << id;
                order[i] = id;
            }
            MemorySegment.copy(result, JAVA_LONG, 0, words, 0, 342);
            return count;
        } finally {
            pool.release(buffers);
        }
    }

    int readout4(long[] raw, int[] output, int[] mapping, int javaCount) {
        if (raw.length != 256 || output.length != 4096 || mapping.length < 16)
            throw new IllegalArgumentException("Invalid readout buffers");
        var buffers = pool.borrow();
        if (buffers == null) return 0;
        try {
            MemorySegment scratch = buffers.output();
            MemorySegment indices = buffers.input();
            MemorySegment.copy(raw, 0, scratch, JAVA_LONG, 0, 256);
            int count;
            try {
                count = (int) readout.invokeExact(scratch, 256L, indices, 4096L);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
            if (count < 1 || count > 16) throw new IllegalStateException("Invalid readout count " + count);
            int seen = 0;
            for (int i = 0; i < count; i++) {
                int id = Byte.toUnsignedInt(scratch.get(JAVA_BYTE, i));
                if (id >= 16 || (seen & (1 << id)) != 0) throw new IllegalStateException("Invalid palette order");
                seen |= 1 << id;
                if (javaCount != 0 && mapping[id] != i) return -1;
            }
            if (javaCount != 0) {
                return count == javaCount && indices.mismatch(MemorySegment.ofArray(output)) == -1 ? count : -1;
            }
            MemorySegment.copy(indices, JAVA_INT, 0, output, 0, 4096);
            for (int i = 0; i < count; i++) mapping[i] = scratch.get(JAVA_BYTE, i);
            return count;
        } finally {
            pool.release(buffers);
        }
    }

    long[] pack(int[] input) {
        if (input.length != 4096) throw new IllegalArgumentException("Expected 4096 indices");
        var buffers = pool.borrow();
        if (buffers == null) return null;
        try {
            MemorySegment.copy(input, 0, buffers.input(), JAVA_INT, 0, 4096);
            int status;
            try {
                status = (int) pack.invokeExact(buffers.input(), 4096L, buffers.output(), 256L);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
            if (status != 0) throw new IllegalStateException("mc_pack_palette4 status=" + status);
            return buffers.output().toArray(JAVA_LONG);
        } finally {
            pool.release(buffers);
        }
    }

    int allocatedBytes() { return pool.allocatedBytes(); }

    private static RuntimeException propagate(Throwable t) {
        if (t instanceof Error e) throw e;
        if (t instanceof RuntimeException e) return e;
        return new IllegalStateException("FFM call failed", t);
    }
}
