package org.mcserver.acceleration;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;

/** Standalone server-codec checks. Run with both trackPlayerJson and fastPlayerJson enabled. */
public final class PlayerJsonChecks {
    private static final Gson GSON = new Gson();
    private static final PlayerJson.Advancements CACHE = new PlayerJson.Advancements();

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static <T> void addStats(StatType<T> type, Object2IntOpenHashMap<Stat<?>> values) {
        int count = 0;
        for (T value : type.getRegistry()) {
            values.put(type.get(value), switch (count++ % 4) {
                case 0 -> Integer.MAX_VALUE;
                case 1 -> Integer.MIN_VALUE;
                case 2 -> 0;
                default -> count;
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static int stats() throws ReflectiveOperationException {
        var field = ServerStatsCounter.class.getDeclaredField("STATS_CODEC");
        field.setAccessible(true);
        var codec = (Codec<Map<Stat<?>, Integer>>) field.get(null);
        var values = new Object2IntOpenHashMap<Stat<?>>();
        check(PlayerJson.stats(values).getAsJsonObject("stats").size() == 0);
        for (var type : BuiltInRegistries.STAT_TYPE) addStats(type, values);
        var fast = PlayerJson.stats(values);
        check(fast.get("DataVersion").getAsInt() == SharedConstants.getCurrentVersion().dataVersion().version());
        check(fast.get("stats").equals(codec.encodeStart(JsonOps.INSTANCE, values).getOrThrow()));
        check(codec.parse(JsonOps.INSTANCE, fast.get("stats")).getOrThrow().equals(values));
        check(values.size() > 1000);
        return values.size();
    }

    private static void save(Path path, AdvancementProgress progress, boolean skip) throws IOException {
        var id = Identifier.withDefaultNamespace("test");
        var map = Map.of(id, progress);
        var json = new JsonObject();
        json.add(id.toString(), AdvancementProgress.CODEC.encodeStart(JsonOps.INSTANCE, progress).getOrThrow());
        try (var flush = FileFlush.open(true, true)) {
            check(FileFlush.playerJson());
            CACHE.save(path, GSON, map, () -> {
                check(!skip);
                return json;
            }, System.nanoTime());
            flush.playersDone();
            check(!FileFlush.playerJson());
        }
        check(FileFlush.lastJsonSample()[6] == (skip ? 1 : 0));
        check(Files.readString(path).equals(GSON.toJson(json)));
    }

    public static void main(String[] args) throws Exception {
        var log = System.out;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        check(FileFlush.open(false, true) == null && FileFlush.open(true, false) == null);
        check(!FileFlush.playerJson());
        int size = stats();
        var folder = Files.createTempDirectory("player-json-check");
        var path = folder.resolve("advancements.json");
        var progress = new AdvancementProgress();
        progress.update(AdvancementRequirements.allOf(List.of("a", "b")));
        check(progress.grantProgress("a"));
        save(path, progress, false);
        save(path, progress, true);
        check(progress.grantProgress("b"));
        save(path, progress, false);
        check(progress.revokeProgress("a"));
        save(path, progress, false);
        save(path, progress, true);
        Files.writeString(path, "invalid");
        save(path, progress, false);
        Files.delete(path);
        save(path, progress, false);
        var original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+03:00"));
            save(path, progress, original.toZoneId().equals(TimeZone.getDefault().toZoneId()));
        } finally {
            TimeZone.setDefault(original);
        }
        String huge = "x".repeat(17000);
        progress.update(AdvancementRequirements.allOf(List.of(huge)));
        check(progress.grantProgress(huge));
        save(path, progress, false);
        save(path, progress, false);
        Files.delete(path);
        Files.delete(folder);
        log.println("PASS " + size + " stats, advancement changes, missing/invalid file, timezone and size bound");
    }
}
