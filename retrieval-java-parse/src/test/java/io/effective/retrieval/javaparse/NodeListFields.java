package io.effective.retrieval.javaparse;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.comments.Comment;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Feature 486 test helper: reads {@code Node}'s three list fields directly, so tests can see whether a
 * field holds the shared list without production carrying a test-only accessor.
 */
final class NodeListFields {

    static final List<String> NAMES = List.of("childNodes", "orphanComments", "observers");

    private static final List<VarHandle> HANDLES = handles();

    private NodeListFields() {
    }

    /** The three field values of {@code node}, in {@link #NAMES} order. */
    static List<Object> values(Node node) {
        List<Object> values = new ArrayList<>(HANDLES.size());
        for (VarHandle handle : HANDLES) {
            values.add(handle.get(node));
        }
        return values;
    }

    /** How many of {@code node}'s fields hold {@link CompactedEmptyList#INSTANCE}. */
    static int sharedCount(Node node) {
        int count = 0;
        for (Object value : values(node)) {
            if (value == CompactedEmptyList.INSTANCE) {
                count++;
            }
        }
        return count;
    }

    /** The fields of {@code node} that are empty yet not the shared list, by name. */
    static List<String> uncompactedEmpty(Node node) {
        List<String> names = new ArrayList<>();
        List<Object> values = values(node);
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) != CompactedEmptyList.INSTANCE && ((List<?>) values.get(i)).isEmpty()) {
                names.add(NAMES.get(i));
            }
        }
        return names;
    }

    /**
     * Every node of the unit, each once: the walk, every comment, and every node's orphan comments.
     * {@code walk} alone misses comments, which is why the releaser also visits them.
     */
    static List<Node> allNodes(CompilationUnit unit) {
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Node> nodes = new ArrayList<>();
        List<Node> pending = new ArrayList<>();
        unit.walk(pending::add);
        pending.addAll(unit.getAllComments());
        while (!pending.isEmpty()) {
            Node node = pending.removeLast();
            if (seen.add(node)) {
                nodes.add(node);
                pending.addAll(node.getChildNodes());
                for (Comment orphan : node.getOrphanComments()) {
                    pending.add(orphan);
                }
                node.getComment().ifPresent(pending::add);
            }
        }
        return nodes;
    }

    private static List<VarHandle> handles() {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(Node.class, MethodHandles.lookup());
            List<VarHandle> handles = new ArrayList<>();
            for (String name : NAMES) {
                handles.add(lookup.unreflectVarHandle(Node.class.getDeclaredField(name)));
            }
            return List.copyOf(handles);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
