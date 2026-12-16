package org.mcserver.benchmark;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.ProtectionDomain;
import java.util.Map;

import static java.lang.constant.ConstantDescs.*;

/** Test JVM only. Time synchronous calls inside MCProbe's measured dispatches. */
public final class FlushAgent implements ClassFileTransformer {
    private static final ClassDesc SELF = FlushAgent.class.describeConstable().orElseThrow();
    private static final String MOONRISE = "ca/spottedleaf/moonrise/patches/chunk_system/";
    private static final String STORAGE = "net/minecraft/world/level/";
    private static final String SERVER = "net/minecraft/server/";

    // Caller class -> caller method -> invocation name -> timer index.
    private static final Map<String, Map<String, Map<String, Integer>>> SITES = Map.of(
        "org/mcserver/test/Probe$ProfileRun", Map.of("performStep", Map.of("dispatchCommand", 0)),
        SERVER + "commands/SaveAllCommand", Map.of("saveAll", Map.of("saveEverything", 1)),
        SERVER + "MinecraftServer", Map.of(
            "saveEverything", Map.of("saveAll", 2, "warnOnLowDiskSpace", 3),
            "saveAllChunks", Map.of("saveGlobalData", 4, "save", 5),
            "saveGlobalData", Map.of("saveDataTag", 6, "saveAndJoin", 7)),
        STORAGE + "storage/LevelStorageSource$LevelStorageAccess", Map.of(
            "saveLevelData", Map.of("writeCompressed", 8, "safeReplaceFile", 9)),
        SERVER + "level/ServerLevel", Map.of("save", Map.of("saveLevelData", 10, "save", 11, "callEvent", 12)),
        MOONRISE + "scheduling/ChunkHolderManager", Map.of(
            "saveAllChunks", Map.of("flush", 13, "flushRegionStorages", 14)),
        MOONRISE + "io/MoonriseRegionFileIO", Map.of("flushRegionStorages", Map.of("flush", 15)),
        STORAGE + "chunk/storage/RegionFile", Map.of("flush", Map.of("force", 16)),
        STORAGE + "storage/SavedDataStorage", Map.of(
            "saveAndJoin", Map.of("scheduleSave", 19, "join", 20),
            "scheduleSave", Map.of("collectDirtyTagsToSave", 21),
            "encodeUnchecked", Map.of("encodeStart", 22))
    );
    private static final String[] LABELS = {
        "dispatch", "saveEverything", "players", "diskCheck", "global", "world", "levelDat", "globalJoin",
        "writeLevel", "replaceLevel", "worldData", "chunks", "worldEvent", "drain", "storage", "cache",
        "chunkForce", "poiForce", "entityForce", "schedule", "join", "collect",
        "clocks", "weather", "overrides", "random", "raids", "dragon", "timers", "border", "other", "tickets"
    };
    private static final int WIDTH = LABELS.length;
    private static final int MAX = 1200;
    private static final long[] times = new long[MAX * WIDTH];
    private static final int[] calls = new int[MAX * WIDTH];
    private static final long[] start = new long[WIDTH];
    private static volatile Thread owner;
    private static volatile int completed;
    private static volatile boolean invalid;
    private static int force = -1;
    private static int tag = -1;

    public static void premain(String args, Instrumentation instrumentation) {
        if (FlushAgent.class.getClassLoader() != null) throw new IllegalStateException("use -Xbootclasspath/a");
        Runtime.getRuntime().addShutdownHook(new Thread(FlushAgent::write));
        instrumentation.addTransformer(new FlushAgent());
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
        if (name == null || !SITES.containsKey(name)) return null;
        try {
            // Paperclip and the plugin each have their own class loader. Resolve stack
            // map types from class resources without loading game classes recursively.
            var cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(loader)));
            var model = cf.parse(bytes);
            var sites = SITES.get(name);
            return cf.transformClass(model, ClassTransform.transformingMethods(
                m -> sites.containsKey(m.methodName().stringValue()), (builder, part) -> {
                    if (part instanceof CodeModel body) {
                        var method = body.parent().orElseThrow().methodName().stringValue();
                        builder.transformCode(body, timers(sites.get(method)));
                    } else builder.with(part);
                }));
        } catch (RuntimeException ex) {
            invalid = true;
            throw ex;
        }
    }

    private static CodeTransform timers(Map<String, Integer> targets) {
        return (code, element) -> {
            if (element instanceof InvokeInstruction call) {
                Integer id = targets.get(call.name().stringValue());
                if (id != null) {
                    if (id == 15) {
                        // Static flushRegionStorages(world, type) selects one of three caches.
                        code.aload(1).invokestatic(SELF, "cache", MethodTypeDesc.of(CD_void, ClassDesc.of("java.lang.Enum")));
                    } else if (id == 22) {
                        // encodeUnchecked(type, data, ops) has the type in local 1.
                        code.aload(1).invokevirtual(ClassDesc.of("net.minecraft.world.level.saveddata.SavedDataType"),
                            "id", MethodTypeDesc.of(ClassDesc.of("net.minecraft.resources.Identifier")))
                            .invokestatic(SELF, "tag", MethodTypeDesc.of(CD_void, CD_Object));
                    }
                    var signature = MethodTypeDesc.of(CD_void, CD_int);
                    code.loadConstant(id).invokestatic(SELF, "begin", signature);
                    code.with(element);
                    code.loadConstant(id).invokestatic(SELF, "end", signature);
                    return;
                }
            }
            code.with(element);
        };
    }

    public static void cache(Enum<?> type) {
        if (Thread.currentThread() != owner) return;
        force = switch (type.name()) {
            case "CHUNK_DATA" -> 16;
            case "POI_DATA" -> 17;
            case "ENTITY_DATA" -> 18;
            default -> -1;
        };
    }

    public static void tag(Object identifier) {
        if (Thread.currentThread() != owner || start[10] == 0) return;
        // Only emit fixed categories. Do not retain game objects or custom data keys.
        tag = switch (identifier.toString()) {
            case "minecraft:world_clocks" -> 22;
            case "minecraft:weather" -> 23;
            case "paper:level_overrides" -> 24;
            case "minecraft:random_sequences" -> 25;
            case "minecraft:raids" -> 26;
            case "minecraft:ender_dragon_fight" -> 27;
            case "minecraft:scheduled_events" -> 28;
            case "minecraft:world_border" -> 29;
            case "minecraft:chunk_tickets" -> 31;
            default -> 30;
        };
    }

    public static void begin(int id) {
        if (id == 0) {
            if (owner != null || completed >= MAX || !Thread.currentThread().getName().equals("Server thread")) {
                invalid = true;
                return;
            }
            owner = Thread.currentThread();
        }
        if (Thread.currentThread() != owner || invalid) return;
        // The global data save also uses SavedDataStorage. Keep it in globalJoin.
        if (id >= 19 && start[10] == 0) return;
        if (id == 22) id = tag;
        if (id == 16) id = force;
        if (id < 0 || start[id] != 0) {
            invalid = true;
            return;
        }
        start[id] = System.nanoTime();
    }

    public static void end(int id) {
        if (Thread.currentThread() != owner || invalid) return;
        if (id >= 19 && start[10] == 0) return;
        long now = System.nanoTime();
        if (id == 22) id = tag;
        if (id == 16) id = force;
        if (start[id] == 0) {
            invalid = true;
            return;
        }
        int index = completed * WIDTH + id;
        times[index] += now - start[id];
        calls[index]++;
        start[id] = 0;
        if (id == 15) force = -1;
        if (id >= 22) tag = -1;
        if (id == 0) {
            completed++;
            owner = null;
        }
    }

    // Keep console, allocation and file writes out of the measured path.
    private static void write() {
        if (invalid || owner != null || completed == 0) {
            System.err.println("Incomplete flush profile, completed=" + completed + ", invalid=" + invalid);
            return;
        }
        for (long value : start) if (value != 0) return;
        StringBuilder out = new StringBuilder("save");
        for (String label : LABELS) out.append(',').append(label).append("Ns,").append(label).append("Calls");
        for (int i = 0; i < completed; i++) {
            out.append('\n').append(i + 1);
            for (int j = i * WIDTH; j < (i + 1) * WIDTH; j++) out.append(',').append(times[j]).append(',').append(calls[j]);
        }
        try {
            Files.writeString(Path.of("flush-phases.csv"), out.append('\n'), StandardOpenOption.CREATE_NEW);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
