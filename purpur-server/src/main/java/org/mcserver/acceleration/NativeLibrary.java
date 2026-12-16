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
    }

    boolean hasReadout() { return readout != null; }

    // Reuse the packing buffers in reverse. Only the private word copy is overwritten.
    // For a shadow call the Java mapping is ID -> index. A native call returns index -> ID.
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
