package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 509 (FR-004, FR-005, FR-008, plan D4): the script edges, built from each materialised
 * {@code sql.script}'s {@code tableRefs} alone, so the link pass never re-reads a file.
 *
 * <p>A table the script creates always gets {@code script.creates_table}: the script made it, in the same
 * file. A referenced table gets {@code script.references_table} only when a {@code db.table} with exactly
 * that id is indexed. There is no unqualified-to-qualified fallback and no diagnostic for a miss (spec
 * clarification), and since nothing dangling is emitted, the snapshot has nothing to drop.
 */
final class SqlScriptLinkFactory {

    static final String CREATES_TABLE = "script.creates_table";
    static final String REFERENCES_TABLE = "script.references_table";

    private SqlScriptLinkFactory() {
    }

    static List<Link> links(List<Artifact> scripts, Set<String> tableIds) {
        List<Artifact> ordered = new ArrayList<>(scripts);
        ordered.sort(Comparator.comparing(Artifact::id));
        List<Link> links = new ArrayList<>();
        for (Artifact script : ordered) {
            String path = String.valueOf(script.fields().get("scriptPath"));
            Object refs = script.fields().get("tableRefs");
            if (!(refs instanceof List<?> list)) {
                continue;
            }
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> ref)) {
                    continue;
                }
                String tableId = String.valueOf(ref.get("tableId"));
                boolean creates = SqlScriptArtifactFactory.ROLE_CREATES.equals(ref.get("role"));
                if (!creates && !tableIds.contains(tableId)) {
                    continue;
                }
                String type = creates ? CREATES_TABLE : REFERENCES_TABLE;
                Confidence confidence = Boolean.TRUE.equals(ref.get("exact")) ? Confidence.EXACT : Confidence.INFERRED;
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("verbs", ref.get("verbs"));
                fields.put("statementCount", ref.get("statementCount"));
                links.add(new Link(script.id() + ":" + type + ":" + tableId, script.id(), tableId, type, confidence,
                        creates ? "SQL script creates table" : "SQL script references table",
                        java.util.Collections.unmodifiableMap(fields), "sql-schema", "graph-1",
                        evidence(path, ref.get("lines"), confidence)));
            }
        }
        return links;
    }

    private static List<Evidence> evidence(String path, Object lines, Confidence confidence) {
        List<Evidence> evidence = new ArrayList<>();
        if (lines instanceof List<?> ranges) {
            for (Object range : ranges) {
                if (range instanceof List<?> pair && pair.size() == 2
                        && pair.get(0) instanceof Number start && pair.get(1) instanceof Number end) {
                    evidence.add(new Evidence("sql-schema", path, start.intValue(), end.intValue(),
                            "SQL script statement", "SQL script statement", confidence, EvidencePrecision.EXACT_RANGE));
                }
            }
        }
        return List.copyOf(evidence);
    }
}
