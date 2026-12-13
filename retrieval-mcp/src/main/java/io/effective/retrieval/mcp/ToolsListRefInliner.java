package io.effective.retrieval.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serve-time conformance fix for {@code tools/list}: the emitted {@code inputSchema} must be
 * <strong>self-contained</strong>.
 *
 * <p><strong>The defect.</strong> MCP's normative schema types a tool's input schema as exactly
 * three root keys:
 *
 * <pre>{@code inputSchema: { type: "object"; properties?: { [key: string]: object }; required?: string[] }}</pre>
 *
 * <p>A root-level {@code definitions} / {@code $defs} is therefore <em>outside the declared type</em>.
 * Any client that deserializes into that type legitimately drops it — and ER was serving
 * {@code structural_search.match} as {@code {"$ref": "#/definitions/predicate"}}, i.e. a pointer into
 * a section the protocol says is not there. That is ER's bug, not any one client's: it is dangling
 * for every spec-faithful reader, not merely for strict ones.
 *
 * <p><strong>What this deliberately does NOT do.</strong> It does not touch {@code type}, and it does
 * not rewrite {@code oneOf}. Values under {@code properties} are typed {@code object} — opaque — by
 * the same normative schema, so a JSON-Schema type union ({@code ["string","array"]}) and a nested
 * {@code oneOf} are both valid and both stay. A client that calls {@code jsonPrimitive} on a nested
 * {@code type} is reading past what the protocol declares; that is an upstream defect and is not
 * accommodated here. Preserving {@code type} is also what keeps feature 177's contract
 * ({@code SlimServedSchemaTest}) intact.
 *
 * <p><strong>Soundness of the depth cap.</strong> {@code predicate} is recursive, so it cannot be
 * fully inlined. Inlining is bounded and the tail is {@code {"type": "object"}}, which <em>accepts</em>
 * any object — including predicates nested deeper than the cap. The projection therefore never
 * rejects a legal request; past the cap it stops describing structure rather than forbidding it.
 * The schema documents the real limits ({@code maximum depth 8}, 64 nodes) and
 * {@code StructuralSearchTool} enforces them with a loud {@code structural_search.invalid_match}.
 *
 * <p>Canonical schema files and {@code get_tool_docs} are unchanged — only the listing payload.
 */
final class ToolsListRefInliner {

    /**
     * Levels of recursive structure described before the open-ended tail. Three keeps the common
     * shapes machine-checkable while leaving the payload small; raising it costs roughly 2^depth
     * copies of the definition, and the tools/list payload is read by every client on every connect.
     */
    static final int MAX_REF_DEPTH = 3;

    private ToolsListRefInliner() {
    }

    /** Returns {@code schema} with local {@code $ref}s inlined and {@code definitions} removed. */
    static Object inline(Object schema) {
        if (!(schema instanceof Map<?, ?> rootMap)) {
            return schema;
        }
        Map<String, Object> root = castMap(rootMap);
        Map<String, Object> definitions = new LinkedHashMap<>();
        collectDefinitions(root.get("definitions"), definitions);
        collectDefinitions(root.get("$defs"), definitions);
        if (definitions.isEmpty()) {
            return root;
        }
        Object inlined = inlineRefs(root, definitions, new ArrayList<>(), 0);
        if (inlined instanceof Map<?, ?> inlinedMap) {
            Map<String, Object> out = castMap(inlinedMap);
            out.remove("definitions");
            out.remove("$defs");
            return out;
        }
        return inlined;
    }

    private static void collectDefinitions(Object node, Map<String, Object> into) {
        if (node instanceof Map<?, ?> map) {
            into.putAll(castMap(map));
        }
    }

    private static Object inlineRefs(Object node, Map<String, Object> definitions,
                                     List<String> stack, int depth) {
        if (node instanceof Map<?, ?> mapNode) {
            Map<String, Object> map = castMap(mapNode);
            Object ref = map.get("$ref");
            if (ref instanceof String refPath) {
                Object target = resolveRef(refPath, definitions);
                if (target == null || depth >= MAX_REF_DEPTH || stack.contains(refPath)) {
                    return openTail(map);
                }
                stack.add(refPath);
                try {
                    Object expanded = inlineRefs(target, definitions, stack, depth + 1);
                    return mergeSiblings(map, expanded);
                } finally {
                    stack.remove(stack.size() - 1);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                out.put(entry.getKey(), inlineRefs(entry.getValue(), definitions, stack, depth));
            }
            return out;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object element : list) {
                out.add(inlineRefs(element, definitions, stack, depth));
            }
            return out;
        }
        return node;
    }

    /**
     * The open-ended tail: an unconstrained object, so a predicate nested past the cap still
     * validates. Sibling keywords alongside the {@code $ref} (a {@code description}, a
     * {@code default}) are preserved; only the pointer itself is replaced.
     */
    private static Map<String, Object> openTail(Map<String, Object> refNode) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "object");
        for (Map.Entry<String, Object> entry : refNode.entrySet()) {
            if (!"$ref".equals(entry.getKey())) {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }

    /** Expanded target first, then any sibling keywords that sat next to the {@code $ref}. */
    private static Object mergeSiblings(Map<String, Object> refNode, Object expanded) {
        if (!(expanded instanceof Map<?, ?> expandedMap)) {
            return expanded;
        }
        Map<String, Object> out = castMap(expandedMap);
        for (Map.Entry<String, Object> entry : refNode.entrySet()) {
            if (!"$ref".equals(entry.getKey())) {
                out.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }

    private static Object resolveRef(String refPath, Map<String, Object> definitions) {
        String name = refPath;
        if (name.startsWith("#/definitions/")) {
            name = name.substring("#/definitions/".length());
        } else if (name.startsWith("#/$defs/")) {
            name = name.substring("#/$defs/".length());
        } else if (name.startsWith("#/")) {
            name = name.substring(2);
        } else {
            return null; // a remote or non-local pointer is not ours to resolve
        }
        return definitions.get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            out.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return out;
    }

    /** Test helper: true when any node in the tree still carries a {@code $ref}. */
    static boolean containsRef(Object node) {
        if (node instanceof Map<?, ?> map) {
            if (map.containsKey("$ref")) {
                return true;
            }
            for (Object value : map.values()) {
                if (containsRef(value)) {
                    return true;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object element : list) {
                if (containsRef(element)) {
                    return true;
                }
            }
        }
        return false;
    }
}
