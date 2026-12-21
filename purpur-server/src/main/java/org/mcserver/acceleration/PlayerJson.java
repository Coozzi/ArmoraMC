package org.mcserver.acceleration;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stat;
import net.minecraft.util.FileUtil;

/** Only used in the player pass of an explicitly forced flush. */
public final class PlayerJson {
    private PlayerJson() {}

    private static long now() {
        return FileFlush.TRACK_JSON ? System.nanoTime() : 0;
    }

    private static <T> Identifier key(Stat<T> stat) {
        var registry = stat.getType().getRegistry();
        var name = registry.getKey(stat.getValue());
        return name != null && registry.getValue(name) == stat.getValue() ? name : null;
    }

    // The stock codec groups by type and then writes registry names and integer values.
    // Retain the codec for any noncanonical or unregistered entry.
    static JsonObject stats(Object2IntMap<Stat<?>> values) {
        var groups = new JsonObject();
        synchronized (values) {
            for (var entry : values.object2IntEntrySet()) {
                var stat = entry.getKey();
                var type = BuiltInRegistries.STAT_TYPE.getKey(stat.getType());
                var key = key(stat);
                if (type == null || BuiltInRegistries.STAT_TYPE.getValue(type) != stat.getType() || key == null) return null;
                String groupName = type.toString();
                var group = groups.getAsJsonObject(groupName);
                if (group == null) {
                    group = new JsonObject();
                    groups.add(groupName, group);
                }
                String name = key.toString();
                if (group.has(name)) return null;
                group.addProperty(name, entry.getIntValue());
            }
        }
        var result = new JsonObject();
        result.add("stats", groups);
        result.addProperty("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        return result;
    }

    public static void saveStats(Path path, Gson gson, Object2IntMap<Stat<?>> values,
                                 Supplier<JsonElement> original) throws IOException {
        long start = now();
        JsonElement json = FileFlush.FAST_JSON ? stats(values) : null;
        boolean fast = json != null;
        if (!fast) json = original.get();
        write(path, gson, json, start, true, fast);
    }

    private static void write(Path path, Gson gson, JsonElement json, long start, boolean stats, boolean fast)
            throws IOException {
        long encoding = now() - start;
        FileUtil.createDirectoriesSafe(path.getParent());
        try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            long render = now();
            gson.toJson(json, gson.newJsonWriter(writer));
            encoding += now() - render;
        }
        FileFlush.jsonSaved(stats, start, encoding, fast);
    }

    /** Per player, no mutable progress references. Network dirty flags are unrelated to persistence. */
    public static final class Advancements {
        private static final int MAX_BYTES = 16 * 1024;
        private static final int MAX_FIELDS = 256;
        private ArrayList<Object> previous;
        private byte[] saved;

        private static ArrayList<Object> snapshot(Map<Identifier, AdvancementProgress> progress) {
            if (progress.size() > MAX_FIELDS / 3) return null;
            var state = new ArrayList<>();
            state.add(SharedConstants.getCurrentVersion().dataVersion().version());
            state.add(ZoneId.systemDefault());
            for (var entry : progress.entrySet()) {
                var value = entry.getValue();
                if (state.size() + 2 > MAX_FIELDS) return null;
                state.add(entry.getKey());
                state.add(value.isDone());
                for (String name : value.getCompletedCriteria()) {
                    if (state.size() + 2 > MAX_FIELDS) return null;
                    state.add(name);
                    state.add(value.getCriterion(name).getObtained());
                }
            }
            return state;
        }

        private boolean matches(Path path) {
            try {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
                try (var in = Files.newInputStream(path)) {
                    return Arrays.equals(saved, in.readNBytes(saved.length + 1));
                }
            } catch (IOException | SecurityException ignored) {
                return false;
            }
        }

        public void save(Path path, Gson gson, Map<Identifier, AdvancementProgress> progress,
                         Supplier<JsonElement> codec, long start) throws IOException {
            var state = FileFlush.FAST_JSON ? snapshot(progress) : null;
            long read = 0;
            if (state != null && state.equals(previous)) {
                long check = now();
                if (matches(path)) {
                    FileFlush.jsonSaved(false, start, check - start, true);
                    return;
                }
                read = now() - check;
            }
            previous = null;
            saved = null;
            var json = codec.get();
            if (state == null) {
                write(path, gson, json, start, false, false);
                return;
            }
            var bytes = gson.toJson(json).getBytes(StandardCharsets.UTF_8);
            long encoding = now() - start - read;
            FileUtil.createDirectoriesSafe(path.getParent());
            Files.write(path, bytes);
            if (bytes.length <= MAX_BYTES) {
                previous = state;
                saved = bytes;
            }
            FileFlush.jsonSaved(false, start, encoding, false);
        }
    }
}
