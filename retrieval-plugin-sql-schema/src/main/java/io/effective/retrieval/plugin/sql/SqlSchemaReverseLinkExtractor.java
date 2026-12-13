package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Emits reverse links from {@code db.table} artifacts back to the
 * {@code mybatis.statement} artifacts that read or write them.
 *
 * <p>Per D12, the reverse type is SPLIT into two link types to preserve
 * directionality (mirrors mybatis plugin's forward {@code reads}/{@code writes}):
 * <ul>
 *   <li>{@code table.read_by} — reverse of {@code reads}
 *   <li>{@code table.written_by} — reverse of {@code writes}
 * </ul>
 *
 * <p>Current statements carry canonical dependencies and source support in
 * {@code mybatis.analysis}. Older statements use the legacy verb, bare table names, and statement
 * evidence locator.
 */
final class SqlSchemaReverseLinkExtractor {

    private static final String PRODUCER = "sql-schema";
    private static final String GENERATION_ID = "graph-1";
    private static final String ANALYSIS_FIELD = "mybatis.analysis";
    static final String LINK_TABLE_READ_BY = "table.read_by";
    static final String LINK_TABLE_WRITTEN_BY = "table.written_by";

    private static final Set<String> READ_VERBS = Set.of("SELECT");
    private static final Set<String> WRITE_VERBS = Set.of("INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE");

    @SuppressWarnings("unchecked")
    List<Link> extract(List<Artifact> tables, List<Artifact> statements) {
        if (tables.isEmpty() || statements.isEmpty()) {
            return List.of();
        }
        Map<String, Artifact> tablesByName = new HashMap<>();
        Set<String> tableIds = new HashSet<>();
        for (Artifact table : tables) {
            tableIds.add(table.id());
            String name = table.name();
            if (name != null && !name.isBlank()) {
                tablesByName.put(name.toUpperCase(), table);
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact statement : statements) {
            if (statement.fields().containsKey(ANALYSIS_FIELD)) {
                addAnalyzedLinks(statement, tableIds, links);
                continue;
            }
            Object sqlType = statement.fields().get("sqlType");
            Object tablesField = statement.fields().get("tables");
            if (!(sqlType instanceof String verb) || !(tablesField instanceof List<?> refs)) {
                continue;
            }
            String upperVerb = verb.toUpperCase();
            String linkType;
            if (READ_VERBS.contains(upperVerb)) {
                linkType = LINK_TABLE_READ_BY;
            } else if (WRITE_VERBS.contains(upperVerb)) {
                linkType = LINK_TABLE_WRITTEN_BY;
            } else {
                continue;
            }
            int line = firstEvidenceLine(statement);
            for (Object tableNameRaw : refs) {
                if (tableNameRaw == null) continue;
                String tableName = tableNameRaw.toString().toUpperCase();
                Artifact table = tablesByName.get(tableName);
                if (table == null) continue;
                // Feature 338: the line is the STATEMENT's first evidence line — a starting line the
                // referencing statement extends beyond, not a line that bounds the reference.
                Evidence evidence = new Evidence(PRODUCER, statement.sourceLocation(),
                        line, line, "",
                        "Statement " + upperVerb + " references table " + tableName,
                        Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE);
                String linkId = table.id() + ":" + linkType + ":" + statement.id();
                links.add(new Link(linkId, table.id(), statement.id(), linkType,
                        Confidence.INFERRED,
                        "Table " + tableName + " " + (linkType.equals(LINK_TABLE_READ_BY) ? "read by " : "written by ")
                                + statement.id(),
                        Map.of("sqlType", upperVerb, "tableName", tableName),
                        PRODUCER, GENERATION_ID, List.of(evidence)));
            }
        }
        return links;
    }

    private static void addAnalyzedLinks(Artifact statement, Set<String> tableIds, List<Link> links) {
        if (!(statement.fields().get(ANALYSIS_FIELD) instanceof Map<?, ?> analysis)
                || !(analysis.get("dependencies") instanceof List<?> dependencies)) {
            return;
        }
        for (Object value : dependencies) {
            if (!(value instanceof Map<?, ?> dependency)
                    || !(dependency.get("targetId") instanceof String targetId)
                    || !(dependency.get("direction") instanceof String direction)
                    || !(dependency.get("support") instanceof List<?> support)
                    || !tableIds.contains(targetId)) {
                continue;
            }
            String type = switch (direction) {
                case "reads" -> LINK_TABLE_READ_BY;
                case "writes" -> LINK_TABLE_WRITTEN_BY;
                default -> null;
            };
            Confidence confidence = band(dependency.get("confidence"));
            String tableName = canonicalTableName(targetId);
            if (type == null || confidence == null || tableName == null) {
                continue;
            }
            List<Evidence> evidence = support.stream().map(item -> sourceEvidence(statement, item))
                    .filter(Objects::nonNull).distinct()
                    .sorted(Comparator.comparingDouble((Evidence e) -> e.confidence().weight()).reversed())
                    .toList();
            if (evidence.isEmpty() || evidence.getFirst().confidence() != confidence) {
                continue;
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            if (statement.fields().get("sqlType") instanceof String verb && !verb.isBlank()) {
                fields.put("sqlType", verb.toUpperCase(Locale.ROOT));
            }
            fields.put("tableName", tableName);
            String access = type.equals(LINK_TABLE_READ_BY) ? "read" : "written";
            links.add(new Link(targetId + ":" + type + ":" + statement.id(), targetId, statement.id(), type,
                    confidence, "Table " + tableName + " " + access + " by " + statement.id(),
                    Map.copyOf(fields), PRODUCER, GENERATION_ID, evidence));
        }
    }

    private static String canonicalTableName(String id) {
        try {
            var table = DatabaseTableIdentity.parse(id, "mybatis.sql");
            return id.equals(table.id()) ? table.table().normalized() : null;
        } catch (IllegalArgumentException invalidIdentity) {
            return null;
        }
    }

    private static Evidence sourceEvidence(Artifact statement, Object value) {
        if (!(value instanceof Map<?, ?> support)
                || !(support.get("evidence") instanceof Map<?, ?> source)
                || !(source.get("path") instanceof String path)
                || !(source.get("precision") instanceof String precision)
                || !relativePath(path)) {
            return null;
        }
        Confidence confidence = band(support.get("confidence"));
        Object provenance = support.get("provenance");
        String reason;
        if (confidence == Confidence.INFERRED && "JSQLPARSER".equals(provenance)) {
            reason = "SQL table reference";
        } else if (confidence == Confidence.HEURISTIC && "REGEX_FALLBACK".equals(provenance)) {
            reason = "SQL table reference from guarded fallback";
        } else {
            return null;
        }
        int start = line(source.get("lineStart"));
        int end = line(source.get("lineEnd"));
        if (start < 1 || end < start) {
            return null;
        }
        try {
            return new Evidence(statement.producer(), path, start, end, null, reason, confidence,
                    EvidencePrecision.valueOf(precision));
        } catch (IllegalArgumentException invalidPrecision) {
            return null;
        }
    }

    private static boolean relativePath(String path) {
        return !path.isBlank() && !path.startsWith("/") && path.indexOf('\\') < 0
                && (path.length() < 2 || path.charAt(1) != ':')
                && path.chars().noneMatch(Character::isISOControl)
                && Arrays.stream(path.split("/")).noneMatch(".."::equals);
    }

    private static int line(Object value) {
        if (value instanceof Integer line) {
            return line;
        }
        if (value instanceof Long line && line >= 1 && line <= Integer.MAX_VALUE) {
            return line.intValue();
        }
        return -1;
    }

    private static Confidence band(Object value) {
        if ("INFERRED".equals(value)) {
            return Confidence.INFERRED;
        }
        return "HEURISTIC".equals(value) ? Confidence.HEURISTIC : null;
    }

    private static int firstEvidenceLine(Artifact artifact) {
        if (artifact.evidence() == null || artifact.evidence().isEmpty()) return 1;
        Integer line = artifact.evidence().get(0).lineStart();
        return line == null ? 1 : line;
    }
}
