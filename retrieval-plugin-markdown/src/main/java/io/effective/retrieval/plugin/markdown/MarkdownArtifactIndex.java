package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Feature 161 (FR-008) — the plugin's OWN in-memory index over the passed-in artifact snapshot,
 * mirroring {@code JavadocJavaMethodIndex.from(...)} so the plugin needs NO runtime dependency on
 * java-source / sql-schema. Four buckets back the three v1 reference forms:
 *
 * <ul>
 *   <li>{@code typesByFqn} — {@code java.class}/interface/enum/record by dotted FQN (form a).</li>
 *   <li>{@code methodsByFqn} — {@code java.method} by dotted FQN ({@code FQCN#name(params)} → key
 *       {@code FQCN#name}) (form a, method case).</li>
 *   <li>{@code methodsBySimpleName} — {@code java.method} by simple method name (form c {@code name()}).</li>
 *   <li>{@code tablesByName} — {@code db.table} by lower-cased table name (form d snake_case).</li>
 * </ul>
 *
 * <p>There is deliberately NO {@code typesBySimpleName} bucket: a bare simple name (form b) is DEFERRED
 * (FR-007b), so a bare {@code `String`} correctly resolves to nothing. {@code doc.file} ids back
 * supersession resolution.
 */
final class MarkdownArtifactIndex {

    private static final List<String> TYPE_KINDS =
            List.of("java.class", "java.interface", "java.record", "java.enum");

    private final Map<String, List<Artifact>> typesByFqn;
    private final Map<String, List<Artifact>> methodsByFqn;
    private final Map<String, List<Artifact>> methodsBySimpleName;
    private final Map<String, List<Artifact>> tablesByName;
    private final Set<String> docFileIds;

    private MarkdownArtifactIndex(Map<String, List<Artifact>> typesByFqn,
            Map<String, List<Artifact>> methodsByFqn, Map<String, List<Artifact>> methodsBySimpleName,
            Map<String, List<Artifact>> tablesByName, Set<String> docFileIds) {
        this.typesByFqn = typesByFqn;
        this.methodsByFqn = methodsByFqn;
        this.methodsBySimpleName = methodsBySimpleName;
        this.tablesByName = tablesByName;
        this.docFileIds = docFileIds;
    }

    static MarkdownArtifactIndex from(List<Artifact> artifacts) {
        Map<String, List<Artifact>> types = new LinkedHashMap<>();
        Map<String, List<Artifact>> methodsByFqn = new LinkedHashMap<>();
        Map<String, List<Artifact>> methodsBySimple = new LinkedHashMap<>();
        Map<String, List<Artifact>> tables = new LinkedHashMap<>();
        Set<String> docFiles = new LinkedHashSet<>();
        for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
            String kind = artifact.kind();
            if ("java.method".equals(kind)) {
                String qn = artifact.qualifiedName();
                String fqnKey = methodFqnKey(qn);
                if (fqnKey != null) {
                    methodsByFqn.computeIfAbsent(fqnKey, k -> new ArrayList<>()).add(artifact);
                }
                String simple = methodSimpleName(qn);
                if (simple != null && !simple.isBlank()) {
                    methodsBySimple.computeIfAbsent(simple, k -> new ArrayList<>()).add(artifact);
                }
            } else if (TYPE_KINDS.contains(kind)) {
                String fqn = artifact.qualifiedName();
                if (fqn != null && !fqn.isBlank()) {
                    types.computeIfAbsent(fqn.replace('$', '.'), k -> new ArrayList<>()).add(artifact);
                }
            } else if ("db.table".equals(kind)) {
                String name = artifact.name();
                if (name != null && !name.isBlank()) {
                    tables.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                            .add(artifact);
                }
            } else if (MarkdownNames.KIND_FILE.equals(kind)) {
                docFiles.add(artifact.id());
            }
        }
        sortById(types);
        sortById(methodsByFqn);
        sortById(methodsBySimple);
        sortById(tables);
        return new MarkdownArtifactIndex(types, methodsByFqn, methodsBySimple, tables, docFiles);
    }

    private static void sortById(Map<String, List<Artifact>> map) {
        map.replaceAll((k, v) -> v.stream().sorted(Comparator.comparing(Artifact::id)).toList());
    }

    /** id-sorted type candidates for a dotted FQN (size 0/1/&gt;1). */
    List<Artifact> typesFor(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return List.of();
        }
        return typesByFqn.getOrDefault(fqn.replace('$', '.'), List.of());
    }

    /** id-sorted method candidates for a dotted FQN method key {@code FQCN#name}. */
    List<Artifact> methodsByFqn(String fqnKey) {
        if (fqnKey == null) {
            return List.of();
        }
        return methodsByFqn.getOrDefault(fqnKey, List.of());
    }

    /** id-sorted method candidates for a simple method name. */
    List<Artifact> methodsBySimpleName(String simpleName) {
        if (simpleName == null) {
            return List.of();
        }
        return methodsBySimpleName.getOrDefault(simpleName, List.of());
    }

    /** id-sorted table candidates for a snake_case token. */
    List<Artifact> tablesFor(String snakeCase) {
        if (snakeCase == null) {
            return List.of();
        }
        return tablesByName.getOrDefault(snakeCase.toLowerCase(Locale.ROOT), List.of());
    }

    boolean hasDocFile(String docFileId) {
        return docFileIds.contains(docFileId);
    }

    /** {@code FQCN#name(params)} → {@code FQCN#name}; an FQN-only string (no #) → itself. */
    private static String methodFqnKey(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return null;
        }
        String qn = qualifiedName.replace('$', '.');
        int hash = qn.indexOf('#');
        if (hash < 0) {
            return qn;
        }
        int paren = qn.indexOf('(', hash + 1);
        String name = paren < 0 ? qn.substring(hash + 1) : qn.substring(hash + 1, paren);
        return qn.substring(0, hash) + "#" + name;
    }

    private static String methodSimpleName(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        int hash = qualifiedName.indexOf('#');
        if (hash < 0) {
            return null;
        }
        int paren = qualifiedName.indexOf('(', hash + 1);
        return paren < 0 ? qualifiedName.substring(hash + 1) : qualifiedName.substring(hash + 1, paren);
    }
}
