package org.mcserver.test;

import io.netty.buffer.Unpooled;
import io.papermc.paper.configuration.WorldConfiguration;
import io.papermc.paper.configuration.type.EngineMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;
import org.spigotmc.WatchdogThread;

/**
 * Builds the packets of a square of chunks as for a player and reads them back like a client. Every block must be the real one, or
 * one that the anti-xray settings show instead of it. In every second round the server changes blocks in the same chunks while
 * other threads still hide blocks in the packets. The checksums cover the packets of the quiet rounds: one the chunks with their
 * heights and block entities, the other the light.
 */
public final class ChunkPacketProbe extends JavaPlugin {
    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        final ServerLevel level = ((CraftWorld) Bukkit.getWorlds().get(Integer.parseInt(args[0]))).getHandle();
        final int x0 = Integer.parseInt(args[1]), z0 = Integer.parseInt(args[2]), radius = Integer.parseInt(args[3]), rounds = Integer.parseInt(args[4]);
        final Random random = new Random(Long.parseLong(args[5]));
        final PalettedContainerFactory factory = PalettedContainerFactory.create(level.registryAccess());
        final WorldConfiguration.Anticheat.AntiXray settings = level.paperConfig().anticheat.antiXray;
        final boolean hide = settings.engineMode == EngineMode.HIDE;
        final Set<BlockState> instead = new HashSet<>();
        final Set<Block> hidden = new HashSet<>();
        if (settings.enabled) {
            hidden.addAll(settings.hiddenBlocks);
            if (hide) {
                for (final Block block : List.of(Blocks.STONE, Blocks.DEEPSLATE, Blocks.NETHERRACK, Blocks.END_STONE)) instead.add(block.defaultBlockState());
            } else {
                hidden.removeIf(EntityBlock.class::isInstance);
                for (final Block block : hidden) instead.add(block.defaultBlockState());
                hidden.addAll(settings.replacementBlocks);
            }
        }
        final List<BlockState> states = new ArrayList<>();
        for (final Block block : BuiltInRegistries.BLOCK) if (!(block instanceof EntityBlock)) states.add(block.defaultBlockState());
        final List<LevelChunk> chunks = new ArrayList<>();
        for (int z = -radius - 1; z <= radius + 1; z++) {
            for (int x = -radius - 1; x <= radius + 1; x++) {
                final LevelChunk chunk = level.getChunk(x0 + x, z0 + z);
                if (Math.max(Math.abs(x), Math.abs(z)) <= radius) chunks.add(chunk);
            }
        }
        final CRC32 sum = new CRC32(), light = new CRC32();
        long read = 0, different = 0, wrong = 0, late = 0;
        String first = "";
        for (int round = 0; round < rounds; round++) {
            final boolean busy = (round & 1) == 1;
            final List<List<PalettedContainer<BlockState>>> real = new ArrayList<>();
            final List<ClientboundLevelChunkWithLightPacket> packets = new ArrayList<>();
            for (final LevelChunk chunk : chunks) {
                final List<PalettedContainer<BlockState>> copies = new ArrayList<>();
                for (final LevelChunkSection section : chunk.getSections()) copies.add(section.getStates().copy());
                real.add(copies);
                packets.add(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null, settings.enabled));
                if (!packets.getLast().isReady()) late++;
                for (int i = 0; busy && i < 600; i++) {
                    final LevelChunk other = random.nextInt(4) == 0 ? chunks.get(random.nextInt(chunks.size())) : chunk;
                    final BlockPos at = other.getPos().getBlockAt(random.nextInt(16), level.getMinY() + random.nextInt(level.getHeight() / 2), random.nextInt(16));
                    // Mostly two kinds of blocks, so that some palettes stay small.
                    final BlockState next = random.nextInt(4) == 0 ? states.get(random.nextInt(states.size())) : random.nextBoolean() ? Blocks.AIR.defaultBlockState() : Blocks.IRON_ORE.defaultBlockState();
                    if (!other.getBlockState(at).hasBlockEntity()) other.getSection(other.getSectionIndex(at.getY())).setBlockState(at.getX() & 15, at.getY() & 15, at.getZ() & 15, next);
                }
            }
            for (int i = 0; i < packets.size(); i++) {
                final ClientboundLevelChunkWithLightPacket packet = packets.get(i);
                for (int waits = 0; !packet.isReady(); waits++) {
                    if (waits > 30_000) throw new IllegalStateException("a packet did not get ready");
                    LockSupport.parkNanos(1_000_000L);
                }
                if (!busy) {
                    // The packet keeps its height maps in a map whose order changes with every start.
                    final StringBuilder extras = new StringBuilder();
                    for (final Heightmap.Types type : Heightmap.Types.values()) extras.append(type).append(Arrays.toString(packet.chunkData().getHeightmaps().get(type)));
                    final List<String> entities = new ArrayList<>();
                    packet.chunkData().forEachBlockEntityTag(packet.x(), packet.z(), (at, type, tag) -> entities.add(at + " " + BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type) + " " + tag));
                    entities.sort(null);
                    sum.update(extras.append(entities).toString().getBytes(StandardCharsets.UTF_8));
                    sum.update(packet.chunkData().getReadBuffer().nioBuffer());
                    final RegistryFriendlyByteBuf whole = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
                    ClientboundLightUpdatePacketData.STREAM_CODEC.encode(whole, packet.lightData());
                    light.update(whole.nioBuffer());
                }
                final FriendlyByteBuf data = packet.chunkData().getReadBuffer();
                for (final PalettedContainer<BlockState> copy : real.get(i)) {
                    final LevelChunkSection section = new LevelChunkSection(factory);
                    section.read(data);
                    for (int at = 0; at < 4096; at++) {
                        final BlockState sent = section.getBlockState(at & 15, at >> 8, at >> 4 & 15), was = copy.get(at & 15, at >> 8, at >> 4 & 15);
                        read++;
                        if (sent == was) continue;
                        different++;
                        if (!(instead.contains(sent) && hidden.contains(was.getBlock())) && wrong++ == 0) {
                            first = " first: round " + round + " chunk " + chunks.get(i).getPos() + " shows " + sent + " instead of " + was;
                        }
                    }
                }
                if (data.isReadable()) throw new IllegalStateException(data.readableBytes() + " bytes left in a packet");
                WatchdogThread.tick();
            }
        }
        this.getLogger().info("PACKETS_READ chunks=" + sum.getValue() + " light=" + light.getValue() + " blocks=" + read + " different=" + different + " wrong=" + wrong + " late=" + late + first);
        return true;
    }
}
