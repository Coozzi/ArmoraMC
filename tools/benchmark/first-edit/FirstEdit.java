package org.mcserver.benchmark;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.stream.Collectors;

/** Separate diagnostic JVM only. Sample the main thread during the probe's first edits. */
public final class FirstEdit {
    public static void premain(String args) {
        Thread.ofPlatform().name("First edit sampler").daemon().start(() -> {
            try {
                Path trigger = Path.of("sample.start");
                while (!Files.exists(trigger)) Thread.sleep(100);
                Thread server = Thread.getAllStackTraces().keySet().stream()
                        .filter(t -> t.getName().equals("Server thread")).findFirst().orElseThrow();
                var rows = new ArrayList<String>();
                long start = System.nanoTime();
                while (System.nanoTime() - start < 7_000_000_000L) {
                    var frames = server.getStackTrace();
                    for (int i = 0; i < frames.length; i++) {
                        if (!frames[i].getClassName().equals("org.mcserver.test.MixedProbe")
                                || !frames[i].getMethodName().equals("edits")) continue;
                        String stack = Arrays.stream(frames, 0, i + 1)
                                .map(f -> f.getClassName() + "." + f.getMethodName())
                                .collect(Collectors.joining(" "));
                        rows.add((System.nanoTime() - start) + " " + stack);
                        break;
                    }
                    Thread.sleep(5);
                }
                Files.write(Path.of("edit-stacks.txt"), rows, StandardOpenOption.CREATE_NEW);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }
}
