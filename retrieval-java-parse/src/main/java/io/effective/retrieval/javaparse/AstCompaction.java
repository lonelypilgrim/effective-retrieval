package io.effective.retrieval.javaparse;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.SimpleName;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Feature 486 (FR-001, research R3/R4): points each parsed node's empty child, orphan-comment and
 * observer lists at the one shared {@link CompactedEmptyList}, so a cached tree stops paying 24 bytes
 * per empty list.
 *
 * <p>Only {@code Node}'s three lists are written. They are {@code private}, non-final
 * {@code ArrayList} fields, reached through {@link VarHandle}s from
 * {@link MethodHandles#privateLookupIn}. No final field is ever written (FR-003), and
 * {@code NodeList}'s internals are untouched (FR-002).
 *
 * <p>The mode is decided once per class loader ({@link #forProcess()}). If the fields are not as
 * expected, or the JVM refuses the access, the mode is {@link Mode#OFF}, one WARNING is logged, and
 * the parse cache budgets with the uncompacted ratio (FR-007). The system property
 * {@value #FORCE_OFF_PROPERTY}{@code =off} forces {@code OFF} with no WARNING.
 */
final class AstCompaction {

    /** {@code NODES}: the three {@code Node} lists are compacted; {@code OFF}: nothing is. */
    enum Mode {
        NODES, OFF;

        /** The value of the INFO record's {@code astCompaction} detail. */
        String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    static final String FORCE_OFF_PROPERTY = "er.parse.astCompaction";

    static final AstCompaction NONE = new AstCompaction(Mode.OFF, List.of());

    private static final List<String> FIELDS = List.of("childNodes", "orphanComments", "observers");

    private static final Logger LOG = Logger.getLogger(ParseService.class.getName());

    /** Builds the handle for one {@code Node} field; a test seam lets the check fail on purpose. */
    @FunctionalInterface
    interface HandleFactory {
        VarHandle handle(Field field) throws ReflectiveOperationException;
    }

    static final HandleFactory PRIVATE_LOOKUP = field ->
            MethodHandles.privateLookupIn(Node.class, MethodHandles.lookup()).unreflectVarHandle(field);

    private final Mode mode;
    private final List<VarHandle> handles;

    private AstCompaction(Mode mode, List<VarHandle> handles) {
        this.mode = mode;
        this.handles = handles;
    }

    /** The instance for this class loader, decided once (R4). */
    static AstCompaction forProcess() {
        return ProcessHolder.PROCESS;
    }

    /** For tests: {@code OFF} gives {@link #NONE}; {@code NODES} the working compactor, or fails. */
    static AstCompaction forTesting(Mode mode) {
        if (mode == Mode.OFF) {
            return NONE;
        }
        AstCompaction compaction = resolve(null, PRIVATE_LOOKUP, LOG);
        if (compaction.mode != Mode.NODES) {
            throw new IllegalStateException("compaction is unavailable in this JVM");
        }
        return compaction;
    }

    /**
     * Decides the mode. {@code forceOffValue} is the {@value #FORCE_OFF_PROPERTY} property: exactly
     * {@code off} gives {@code OFF} with nothing logged. Otherwise the fields are checked and a
     * throwaway node is written and read back; any failure gives {@code OFF} and one WARNING.
     */
    static AstCompaction resolve(String forceOffValue, HandleFactory factory, Logger logger) {
        if ("off".equals(forceOffValue)) {
            return NONE;
        }
        String current = FIELDS.getFirst();
        try {
            List<VarHandle> resolved = new ArrayList<>(FIELDS.size());
            for (String name : FIELDS) {
                current = name;
                Field field = Node.class.getDeclaredField(name);
                requireCompactable(field);
                resolved.add(factory.handle(field));
            }
            // Every handle must read an empty list from a fresh leaf and write the shared list back,
            // or compact() would fail inside every parse instead of falling back here.
            SimpleName probe = new SimpleName("x");
            for (int i = 0; i < FIELDS.size(); i++) {
                current = FIELDS.get(i);
                VarHandle handle = resolved.get(i);
                if (!(handle.get(probe) instanceof ArrayList<?> list && list.isEmpty())) {
                    throw new IllegalStateException("a fresh leaf's Node." + current + " is not an empty ArrayList");
                }
                handle.set(probe, CompactedEmptyList.INSTANCE);
                if (handle.get(probe) != CompactedEmptyList.INSTANCE) {
                    throw new IllegalStateException("a write to Node." + current + " did not read back");
                }
            }
            return new AstCompaction(Mode.NODES, List.copyOf(resolved));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            logger.log(Level.WARNING, "Java parse cache: AST compaction is unavailable (Node." + current + ": "
                    + e.getClass().getName() + ": " + e.getMessage() + "); parsed trees are not compacted and"
                    + " the cache budgets with " + ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED
                    + " retained bytes per source byte.");
            return NONE;
        }
    }

    /**
     * Refuses a field compaction must not write: anything but a non-final, non-static
     * {@code ArrayList}. A final field would need JEP 500's final-field mutation (FR-003).
     */
    static void requireCompactable(Field field) {
        int modifiers = field.getModifiers();
        if (field.getType() != ArrayList.class || Modifier.isFinal(modifiers) || Modifier.isStatic(modifiers)) {
            throw new IllegalStateException("Node." + field.getName() + " is " + Modifier.toString(modifiers) + " "
                    + field.getType().getName() + ", expected a non-final, non-static ArrayList");
        }
    }

    Mode mode() {
        return mode;
    }

    /**
     * Points each empty list field of {@code node} at the shared list. Non-empty lists are never
     * replaced, copied or reordered (C2), and a second call writes nothing (C4).
     */
    void compact(Node node) {
        for (VarHandle handle : handles) {
            Object list = handle.get(node);
            if (list != CompactedEmptyList.INSTANCE && list instanceof ArrayList<?> arrayList && arrayList.isEmpty()) {
                handle.set(node, CompactedEmptyList.INSTANCE);
            }
        }
    }

    private static final class ProcessHolder {
        static final AstCompaction PROCESS = resolve(System.getProperty(FORCE_OFF_PROPERTY), PRIVATE_LOOKUP, LOG);
    }
}
