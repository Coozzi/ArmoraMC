package org.mcserver.acceleration;

import io.netty.channel.EventLoop;
import io.netty.channel.IoHandler;
import io.netty.channel.IoHandlerContext;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.IoHandle;
import io.netty.channel.IoRegistration;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.ThreadAwareExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Vector;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;

/** Sends random ticks of packets of several connections to one real Netty loop. Every packet must be written in order once the tick
 * ends with a flush, and without a flush only a few packets may go by before the loop is woken. The server and the epoll transport are not part of this check. */
public final class PacketWakeupChecks {
    private static final AtomicLong WAKEUPS = new AtomicLong();

    /** Counts how often the loop is woken from outside. */
    private record Counting(IoHandler handler) implements IoHandler {
        @Override public void initialize() { handler.initialize(); }
        @Override public int run(IoHandlerContext context) { return handler.run(context); }
        @Override public void prepareToDestroy() { handler.prepareToDestroy(); }
        @Override public void destroy() { handler.destroy(); }
        @Override public IoRegistration register(IoHandle handle) throws Exception { return handler.register(handle); }
        @Override public void wakeup() { WAKEUPS.incrementAndGet(); handler.wakeup(); }
        @Override public boolean isCompatible(Class<? extends IoHandle> type) { return handler.isCompatible(type); }
    }

    /** Fails unless the loop has written the packets 0 to count-1 of every connection in order, waiting up to five seconds. */
    private static void expect(List<List<Integer>> written, int[] sent) throws InterruptedException {
        for (long end = System.nanoTime() + 5_000_000_000L; ; Thread.sleep(1)) {
            boolean all = true;
            for (int c = 0; c < sent.length; c++) all &= written.get(c).size() >= sent[c];
            if (all) break;
            if (System.nanoTime() > end) throw new AssertionError("packets were left waiting");
        }
        for (var packets : written) {
            for (int i = 0, n = packets.size(); i < n; i++) if (packets.get(i) != i) throw new AssertionError("order at " + i);
        }
    }

    private static <T> T blank(Class<T> type) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(type));
    }

    public static void main(String[] args) throws Exception {
        IoHandlerFactory nio = NioIoHandler.newFactory();
        var group = new MultiThreadIoEventLoopGroup(1, new DefaultThreadFactory("check", true), executor -> new Counting(nio.newHandler((ThreadAwareExecutor) executor)));
        EventLoop loop = group.next();
        var random = new Random(26);
        int connections = 5, flushes = 0, total = 0;
        int[] sent = new int[connections];
        var wakeups = new PacketWakeups[connections];
        List<List<Integer>> written = new ArrayList<>(); // only the loop adds to them
        for (int c = 0; c < connections; c++) {
            wakeups[c] = new PacketWakeups();
            written.add(new Vector<>());
        }
        for (int tick = 0; tick < 300; tick++) {
            for (int i = random.nextInt(200); i > 0; i--) {
                int c = random.nextInt(connections), id = sent[c]++;
                boolean flush = random.nextInt(100) == 0;
                if (flush) flushes++;
                wakeups[c].execute(loop, null, flush, () -> written.get(c).add(id));
                total++;
                if (random.nextInt(20) == 0) Thread.sleep(0, 200_000);
            }
            loop.execute(() -> {}); // the flush at the end of a tick
            flushes++;
            if (tick % 20 == 0) expect(written, sent);
        }
        expect(written, sent);
        long woken = WAKEUPS.get();
        // Every 32nd packet of a connection may wake the loop as well.
        if (PacketWakeups.ENABLED ? woken > flushes + total / 32 + 5 : woken < total) throw new AssertionError(woken + " wakeups");

        // A flush, a chunk and every 32nd packet without either must wake the loop, and nothing else may. The loop also wakes by
        // itself once a second, so this counts instead of waiting for the packets.
        wakeups[0] = new PacketWakeups();
        int waiting = 0;
        for (int i = 0; i < 20_000; i++) {
            int id = sent[0]++;
            boolean flush = random.nextInt(60) == 0, chunk = random.nextInt(60) == 0;
            waiting = flush || chunk || waiting == 31 ? 0 : waiting + 1;
            boolean wakes = !PacketWakeups.ENABLED || waiting == 0;
            long before = WAKEUPS.get();
            wakeups[0].execute(loop, chunk ? blank(ClientboundLevelChunkWithLightPacket.class) : null, flush, () -> written.get(0).add(id));
            if (WAKEUPS.get() - before != (wakes ? 1 : 0)) throw new AssertionError("packet " + i + " should " + (wakes ? "" : "not ") + "wake the loop");
        }
        loop.execute(() -> {});
        expect(written, sent);
        System.out.println("PASS PacketWakeupChecks enabled=" + PacketWakeups.ENABLED + " packets=" + total + " flushes=" + flushes + " wakeups=" + woken);
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS);
    }
}
