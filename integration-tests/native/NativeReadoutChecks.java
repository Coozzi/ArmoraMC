package org.mcserver.acceleration;

import java.nio.file.Path;
import java.util.Arrays;

/** Run the existing Moonrise differential suite in an isolated JVM per mode. */
public final class NativeReadoutChecks {
    public static void main(String[] args) {
        var mode = NativeEngine.Mode.valueOf(args[0]);
        Path file = Path.of(args[1]);
        String kernel = args[2];
        var engine = NativeEngine.INSTANCE;
        engine.start(mode, file, kernel, 1);
        ReadoutChecks.main(Arrays.copyOfRange(args, 3, args.length));
        String status = engine.status();
        if (!status.startsWith("mode=" + mode + " ") || !status.contains("fallback=0 mismatch=0 ")
                || status.endsWith("readouts=0") != (mode == NativeEngine.Mode.OFF))
            throw new AssertionError(status);
        if (mode == NativeEngine.Mode.SHADOW) {
            // Seed a wrong mapping, then a wrong remapped index. Java buffers must remain untouched.
            for (boolean mappingError : new boolean[]{true, false}) {
                var test = new NativeEngine();
                test.start(mode, file, kernel, 1);
                int[] output = new int[4096];
                int[] mapping = new int[16];
                if (mappingError) mapping[0] = 1;
                else output[4095] = 1;
                if (test.readout4(new long[256], output, mapping, 1) != 0
                        || !test.status().startsWith("mode=OFF ") || !test.status().contains("mismatch=1 ")
                        || mapping[0] + output[4095] != 1)
                    throw new AssertionError("shadow mismatch handling");
            }
        }
    }
}
