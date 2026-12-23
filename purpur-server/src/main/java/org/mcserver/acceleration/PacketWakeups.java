package org.mcserver.acceleration;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.AbstractEventExecutor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;

/**
 * Hands the packets of one connection to its network thread. Packets sent during a tick wait for one flush at its end, but
 * each of them used to wake the network thread, which costs the server thread a system call when that thread sleeps. Now only
 * the flush and every {@value #MOST_WAITING}th packet wake it. The network thread takes its tasks in the same order as before,
 * and may run them earlier when something else wakes it.
 *
 * <p>The limit keeps work off the end of the tick: a protocol switch lets the server thread wait until the network thread
 * has handled everything before it. For the same reason chunks wake it at once, because they take the longest to compress.
 *
 * <p>{@code -Darmoramc.disableBatchedWakeups=true} wakes the network thread for every packet again.
 */
public final class PacketWakeups {
    public static final boolean ENABLED = !Boolean.getBoolean("armoramc.disableBatchedWakeups");
    static final int MOST_WAITING = 32;

    private int waiting; // not exact when several threads send, which only moves a wakeup

    /** {@code flush} is false when the caller will flush the connection later. */
    public void execute(final EventLoop loop, final Packet<?> packet, final boolean flush, final Runnable write) {
        if (ENABLED && !flush && !(packet instanceof ClientboundLevelChunkWithLightPacket)
            && loop instanceof final AbstractEventExecutor lazy && ++this.waiting < MOST_WAITING) {
            lazy.lazyExecute(write);
        } else {
            this.waiting = 0;
            loop.execute(write);
        }
    }
}
