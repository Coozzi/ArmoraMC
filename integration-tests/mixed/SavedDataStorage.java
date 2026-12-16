package net.minecraft.world.level.storage;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

/** Isolated agent fixture. Never include this class in the plugin or server. */
public final class SavedDataStorage {
    public static void main(String[] args) {
        AtomicReference<Runnable> next = new AtomicReference<>();
        Executor executor = next::set;
        var first = CompletableFuture.runAsync(() -> {}, executor);
        if (first.isDone()) throw new AssertionError("wrong executor");
        next.getAndSet(null).run();
        first.join();
        var failure = CompletableFuture.runAsync(() -> { throw new IllegalArgumentException(); }, executor);
        next.getAndSet(null).run();
        try {
            failure.join();
            throw new AssertionError("lost failure");
        } catch (CompletionException expected) {
            if (!(expected.getCause() instanceof IllegalArgumentException)) throw expected;
        }
    }
}
