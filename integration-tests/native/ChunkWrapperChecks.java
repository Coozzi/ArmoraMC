import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.reflect.AccessFlag;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The wrapper that a loaded chunk keeps for its neighbours has no sections and no ticks of its own. This reads the compiled classes and fails
 * if a method that uses these fields of the parent classes can still run on a wrapper. A new Minecraft version could add one.
 */
public final class ChunkWrapperChecks {
    private static final String PACKAGE = "net/minecraft/world/level/chunk/";
    private static final Set<String> FIELDS = Set.of("sections", "blockTicks", "fluidTicks");
    /** The constructors, the method that fills the sections, and two that only read ticks of a chunk that is not loaded yet. */
    private static final Set<String> ALLOWED = Set.of("<init>", "replaceMissingSections", "unpackBlockTicks", "unpackFluidTicks");

    private record Use(MethodModel method, Set<String> fields, Set<String> calls) {}

    private static String key(final String name, final String descriptor) {
        return name + descriptor;
    }

    private static Map<String, Use> read(final String name) throws IOException {
        final ClassModel model;
        try (var in = ChunkWrapperChecks.class.getResourceAsStream("/" + PACKAGE + name + ".class")) {
            model = ClassFile.of().parse(in.readAllBytes());
        }
        final Map<String, Use> uses = new LinkedHashMap<>();
        for (final MethodModel method : model.methods()) {
            final Use use = new Use(method, new TreeSet<>(), new TreeSet<>());
            method.code().ifPresent(code -> code.forEach(element -> {
                switch (element) {
                    case FieldInstruction field when FIELDS.contains(field.name().stringValue()) && field.owner().asInternalName().startsWith(PACKAGE) -> use.fields.add(field.name().stringValue());
                    case InvokeInstruction call when call.owner().asInternalName().startsWith(PACKAGE) -> use.calls.add((call.opcode() == java.lang.classfile.Opcode.INVOKESPECIAL ? "super." : "") + key(call.name().stringValue(), call.type().stringValue()));
                    case InvokeDynamicInstruction call -> call.bootstrapArgs().forEach(arg -> {
                        if (arg instanceof DirectMethodHandleDesc handle && handle.owner().descriptorString().startsWith("L" + PACKAGE)) use.calls.add(key(handle.methodName(), handle.lookupDescriptor()));
                    });
                    default -> { }
                }
            }));
            uses.put(key(method.methodName().stringValue(), method.methodType().stringValue()), use);
        }
        return uses;
    }

    public static void main(final String[] args) throws IOException {
        final Map<String, Use> wrapper = read("ImposterProtoChunk");
        final Map<String, Use> parents = new TreeMap<>(read("ChunkAccess"));
        parents.putAll(read("ProtoChunk"));
        // A method uses the fields if it reads them or calls a method that does and that the wrapper does not replace.
        final Map<String, String> using = new TreeMap<>();
        for (boolean more = true; more; ) {
            more = false;
            for (final var entry : parents.entrySet()) {
                if (using.containsKey(entry.getKey())) continue;
                String reason = entry.getValue().fields.isEmpty() ? null : "field " + entry.getValue().fields;
                for (final String call : entry.getValue().calls) {
                    final boolean direct = call.startsWith("super.");
                    final String target = direct ? call.substring(6) : call;
                    if (reason == null && using.containsKey(target) && (direct || !wrapper.containsKey(target))) reason = "calls " + target;
                }
                if (reason != null) {
                    using.put(entry.getKey(), reason);
                    more = true;
                }
            }
        }
        int problems = 0, checked = 0;
        for (final var entry : using.entrySet()) {
            final MethodModel method = parents.get(entry.getKey()).method;
            final String name = method.methodName().stringValue();
            // Private and static helpers, such as lambdas, are covered by the methods that call them.
            if (ALLOWED.contains(name) || method.flags().has(AccessFlag.PRIVATE) || method.flags().has(AccessFlag.STATIC)) continue;
            checked++;
            if (!wrapper.containsKey(entry.getKey())) {
                System.out.println("the wrapper inherits " + entry.getKey() + ": " + entry.getValue());
                problems++;
            }
        }
        // The wrapper itself may use them only where it creates the sections first.
        for (final var entry : wrapper.entrySet()) {
            final String name = entry.getValue().method.methodName().stringValue();
            if (name.equals("<init>")) continue;
            final Set<String> direct = new TreeSet<>(entry.getValue().fields);
            for (final String call : entry.getValue().calls) if (call.startsWith("super.") && using.containsKey(call.substring(6))) direct.add(call);
            if (!direct.isEmpty()) {
                System.out.println("  " + entry.getKey() + " uses " + direct);
                if (!name.equals("collectBiomesInPalette") && !name.equals("setNoiseBiome")) problems++;
            }
        }
        if (checked < 5) throw new AssertionError("only " + checked + " methods use the fields, so the check does not see them");
        if (problems != 0) throw new AssertionError(problems + " methods can use the missing sections or ticks of a wrapper");
        System.out.println("PASS " + checked + " methods of the parent classes use the fields and the wrapper replaces all of them");
    }
}
