package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Feature 247 — A1 per-reference salvage. Builds {@code reads}/{@code writes} links from the SHARED
 * {@link MyBatisTableSalvage} helper (single source of truth over the persisted {@code sql} field),
 * so every link's target id is byte-identical to the {@code db.table} node minted by
 * {@link MyBatisTableArtifactFactory} (INV-1).
 *
 * <p>C-1/FR-006a: the upstream-stamped {@code unsupported_statement_shape} reason is ignored (salvage
 * runs anyway, links banded {@code HEURISTIC}); only the genuine residue (table-position {@code ${}}
 * and include reasons) drives the {@code mybatis.dynamic_sql_unresolved} diagnostic.
 */
public class MyBatisTableLinkExtractor {
    // Feature 247: these QUALIFIED_IDENTIFIER-capturing patterns are retained for the in-extractor
    // MyBatisStatementMetadata.tables consumer (D8, unchanged). The salvage path (the actual link/node
    // source of truth) lives in MyBatisTableSalvage.
    private static final String IDENTIFIER = "(?:\"[^\"]+\"|`[^`]+`|\\[[^\\]]+\\]|[A-Za-z0-9_]+)";
    private static final String QUALIFIED_IDENTIFIER = "(" + IDENTIFIER + ")(?:\\s*\\.\\s*(" + IDENTIFIER
            + "))?(?:\\s*\\.\\s*(" + IDENTIFIER + "))?";
    static final Pattern FROM_TABLE = Pattern.compile("\\bFROM\\s+(?!\\()"
            + QUALIFIED_IDENTIFIER, Pattern.CASE_INSENSITIVE);
    static final Pattern JOIN_TABLE = Pattern.compile("\\b(?:(?:INNER|CROSS)\\s+|(?:LEFT|RIGHT|FULL)"
            + "(?:\\s+OUTER)?\\s+)?JOIN\\s+(?!\\()"
            + QUALIFIED_IDENTIFIER, Pattern.CASE_INSENSITIVE);
    static final Pattern UPDATE_TABLE = Pattern.compile("\\bUPDATE\\s+(?!\\()"
            + QUALIFIED_IDENTIFIER, Pattern.CASE_INSENSITIVE);
    static final Pattern INSERT_TABLE = Pattern.compile("\\bINSERT\\s+INTO\\s+(?!\\()"
            + QUALIFIED_IDENTIFIER, Pattern.CASE_INSENSITIVE);
    static final Pattern DELETE_TABLE = Pattern.compile("\\bDELETE\\s+FROM\\s+(?!\\()"
            + QUALIFIED_IDENTIFIER, Pattern.CASE_INSENSITIVE);

    static Link analyzedLink(String source, DatabaseTableIdentity identity, String direction,
            Confidence confidence, Map<String, Object> analysis, List<Evidence> support) {
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("table", identity.table().original());
        fields.put(MyBatisAnalysis.FIELD, analysis);
        List<Evidence> evidence = support.stream().distinct()
                .sorted(Comparator.comparingDouble((Evidence e) -> e.confidence().weight()).reversed()).toList();
        String target = identity.id();
        return new Link(source + ":" + direction + ":" + target, source, target, direction, confidence,
                "Statement " + direction + " " + identity.qualifiedName(), fields, "mybatis", "graph-1", evidence);
    }

    /** Standalone SPI callers can project the same facts without sharing the per-run slot. */
    static List<Link> projectAnalyzed(List<Artifact> artifacts) {
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (!"mybatis.statement".equals(artifact.kind()) || !"mybatis".equals(artifact.producer())
                    || !(artifact.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> analysis)
                    || !(analysis.get("dependencies") instanceof List<?> dependencies)) {
                continue;
            }
            for (Object raw : dependencies) {
                if (raw instanceof Map<?, ?> dependency) {
                    project(artifact.id(), dependency, links);
                }
            }
        }
        return List.copyOf(links);
    }

    private static void project(String source, Map<?, ?> dependency, List<Link> links) {
        if (!(dependency.get("targetId") instanceof String target)
                || !(dependency.get("direction") instanceof String direction)
                || !("reads".equals(direction) || "writes".equals(direction))
                || !(dependency.get("confidence") instanceof String confidence)
                || !(dependency.get("support") instanceof List<?> support)) {
            return;
        }
        try {
            var identity = DatabaseTableIdentity.parse(target, "sql");
            var band = Confidence.valueOf(confidence);
            List<Evidence> evidence = new ArrayList<>();
            for (Object raw : support) {
                if (raw instanceof Map<?, ?> witness && witness.get("evidence") instanceof Map<?, ?> loc
                        && loc.get("path") instanceof String path && loc.get("lineStart") instanceof Number start
                        && loc.get("lineEnd") instanceof Number end && loc.get("precision") instanceof String precision
                        && witness.get("confidence") instanceof String weight) {
                    var origin = new MyBatisAnalysis.Origin(path, start.intValue(), end.intValue(),
                            EvidencePrecision.valueOf(precision));
                    evidence.add(origin.evidence(Confidence.valueOf(weight),
                            "REGEX_FALLBACK".equals(witness.get("provenance"))
                                    ? "SQL table reference from guarded fallback" : "SQL table reference"));
                }
            }
            if (!evidence.isEmpty()) {
                Map<String, Object> fields = new LinkedHashMap<>();
                dependency.forEach((key, value) -> {
                    if (key instanceof String name && value != null) {
                        fields.put(name, value);
                    }
                });
                links.add(analyzedLink(source, identity, direction, band, fields, evidence));
            }
        } catch (IllegalArgumentException invalid) {
            // A malformed or incomplete persisted entry cannot supply a standalone fact.
        }
    }

    public List<Link> extract(List<Artifact> statements) {
        List<Link> links = new ArrayList<>();
        for (Artifact statement : statements) {
            MyBatisTableSalvage.Result result = MyBatisTableSalvage.salvage(statement);
            for (MyBatisTableSalvage.SalvagedRef ref : result.refs()) {
                links.add(link(statement, ref));
            }
        }
        return links;
    }

    private Link link(Artifact statement, MyBatisTableSalvage.SalvagedRef ref) {
        DatabaseTableIdentity identity = ref.identity();
        String targetId = ArtifactIds.databaseTable(identity);
        String reasonNote = ref.confidence() == Confidence.HEURISTIC
                ? "SQL table reference (salvaged from dynamic SQL)"
                : "SQL table reference";
        Evidence evidence = new Evidence("mybatis", statement.sourceLocation(), lineStart(statement),
                lineEnd(statement), ref.fragment(), reasonNote, ref.confidence(),
                EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("table", identity.table().original());
        return new Link(statement.id() + ":" + ref.linkType() + ":" + targetId, statement.id(), targetId,
                ref.linkType(), ref.confidence(),
                "Statement " + ref.linkType() + " " + identity.qualifiedName(),
                Map.copyOf(fields), "mybatis", "graph-1", List.of(evidence));
    }

    public List<Diagnostic> diagnostics(List<Artifact> statements) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (Artifact statement : statements) {
            MyBatisTableSalvage.Result result = MyBatisTableSalvage.salvage(statement);
            // One diagnostic per distinct residue (table-position ${} deduped by token — M-4; or a
            // whole-statement include/${}-in-refid bail — M-3). NOTHING for a statement that salvaged
            // at least one ref and produced no residue (C-1).
            for (MyBatisTableSalvage.Residue residue : result.residues()) {
                diagnostics.add(diagnostic(statement, residue.reason()));
            }
        }
        return diagnostics;
    }

    private Diagnostic diagnostic(Artifact statement, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason);
        details.put("statementId", statement.id());
        details.put("statementKind", MyBatisTableSalvage.statementKind(statement,
                MyBatisTableSalvage.sql(statement)));
        details.put("sourcePath", statement.sourceLocation());
        details.put("lineStart", lineStart(statement));
        details.put("lineEnd", lineEnd(statement));
        details.put("targetEmitted", false);
        Object includeRef = statement.fields().get("includeRefId");
        if (includeRef != null && !String.valueOf(includeRef).isBlank()) {
            details.put("includeRefId", String.valueOf(includeRef));
        }
        return new Diagnostic("mybatis.dynamic_sql_unresolved", DiagnosticSeverity.WARN,
                "Dynamic or unsupported MyBatis SQL table target could not be resolved",
                List.of(statement.id()), statement.sourceLocation(), statement.evidence(),
                "Add a manual link or profile hint", "artifacts-1", "mybatis", details);
    }

    private int lineStart(Artifact statement) {
        return statement.evidence().isEmpty() || statement.evidence().getFirst().lineStart() == null
                ? 1
                : statement.evidence().getFirst().lineStart();
    }

    private int lineEnd(Artifact statement) {
        return statement.evidence().isEmpty() || statement.evidence().getFirst().lineEnd() == null
                ? lineStart(statement)
                : statement.evidence().getFirst().lineEnd();
    }
}
