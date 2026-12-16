package org.mcserver.benchmark;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.ProtectionDomain;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/** Test JVM only. Preserve the original executor, future and completion semantics. */
public final class QueueAgent implements ClassFileTransformer {
    private static final String STORAGE = "net/minecraft/world/level/storage/SavedDataStorage";
    private static final AtomicInteger count = new AtomicInteger();
    private static final long[] times = new long[3 * 32768];

    public static void premain(String args, Instrumentation instrumentation) {
        if (QueueAgent.class.getClassLoader() != null) throw new IllegalStateException("use -Xbootclasspath/a");
        instrumentation.addTransformer(new QueueAgent());
        Runtime.getRuntime().addShutdownHook(new Thread(QueueAgent::write));
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> type,
                                      ProtectionDomain domain, byte[] bytes) {
        if (!STORAGE.equals(name)) return null;
        ClassFile cf = ClassFile.of();
        return cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethodBodies((code, element) -> {
            if (element instanceof InvokeInstruction call && call.name().equalsString("runAsync")
                    && call.owner().asInternalName().equals("java/util/concurrent/CompletableFuture")
                    && call.type().equalsString("(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")) {
                code.invokestatic(ClassDesc.of("org.mcserver.benchmark.QueueAgent"), "submit", call.typeSymbol());
            } else code.with(element);
        }));
    }

    public static CompletableFuture<Void> submit(Runnable task, Executor executor) {
        int slot = count.getAndIncrement() * 3;
        if (slot >= times.length) return CompletableFuture.runAsync(task, executor);
        times[slot] = System.nanoTime();
        return CompletableFuture.runAsync(() -> {
            times[slot + 1] = System.nanoTime();
            try {
                task.run();
            } finally {
                times[slot + 2] = System.nanoTime();
            }
        }, executor);
    }

    private static void write() {
        int size = count.get() * 3;
        if (size <= 0 || size > times.length) return;
        try (var out = Files.newBufferedWriter(Path.of("write-times.txt"), StandardOpenOption.CREATE_NEW)) {
            for (int i = 0; i < size; i += 3) {
                out.write(times[i] + " " + times[i+1] + " " + times[i+2]);
                out.newLine();
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
