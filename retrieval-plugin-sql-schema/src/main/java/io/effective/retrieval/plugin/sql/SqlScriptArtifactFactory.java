package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 509 (FR-003, plan D3): the {@code sql.script} artifact for one SQL file. It exists only when the
 * file has at least one {@code ALTER TABLE}, {@code CREATE INDEX} or {@code MERGE} statement, so a
 * CREATE-only file keeps exactly its pre-509 output.
 *
 * <p>{@code tableRefs} is the whole per-table record the link pass needs (FR-004, FR-008): the links are
 * built from it alone, never by re-reading the file.
 */
final class SqlScriptArtifactFactory {

    static final String KIND = "sql.script";
    static final String ID_PREFIX = KIND + ":";
    static final String ROLE_CREATES = "creates";
    static final String ROLE_REFERENCES = "references";
    /** Statement ranges kept per table (and so evidence records per link). */
    static final int MAX_LINES_PER_TABLE = 8;

    private static final Set<String> SCRIPT_VERBS = Set.of(SqlScriptStatements.ALTER_TABLE,
            SqlScriptStatements.CREATE_INDEX, SqlScriptStatements.MERGE);
    private static final Pattern NAME_COMPONENT = Pattern.compile(SqlScriptStatements.IDENTIFIER);

    private SqlScriptArtifactFactory() {
    }

    /** One classified statement of a file, in file order. {@code indexName} is null unless it names an index. */
    record ScriptStatement(String verb, DatabaseTableIdentity target, List<DatabaseTableIdentity> references,
            String indexName, int lineStart, int lineEnd, boolean terminated) {
        ScriptStatement {
            references = List.copyOf(references);
        }
    }

    static Optional<Artifact> build(String relativePath, List<ScriptStatement> statements) {
        if (statements.stream().noneMatch(s -> SCRIPT_VERBS.contains(s.verb()))) {
            return Optional.empty();
        }
        Map<String, TableRef> refs = new LinkedHashMap<>();
        Set<String> created = new LinkedHashSet<>();
        Set<String> indexes = new LinkedHashSet<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        boolean allTerminated = true;
        for (ScriptStatement statement : statements) {
            counts.merge(statement.verb(), 1, Integer::sum);
            allTerminated &= statement.terminated();
            if (statement.verb().equals(SqlScriptStatements.CREATE_TABLE)) {
                created.add(statement.target().id());
            }
            if (statement.indexName() != null) {
                indexes.add(statement.indexName());
            }
            Set<String> touched = new LinkedHashSet<>();
            List<DatabaseTableIdentity> tables = new ArrayList<>();
            tables.add(statement.target());
            tables.addAll(statement.references());
            for (DatabaseTableIdentity table : tables) {
                if (touched.add(table.id())) {
                    refs.computeIfAbsent(table.id(), id -> new TableRef(table)).add(statement);
                }
            }
        }

        List<String> createsTables = new ArrayList<>();
        List<String> referencesTables = new ArrayList<>();
        List<String> createdBare = new ArrayList<>();
        List<String> referencedBare = new ArrayList<>();
        List<Map<String, Object>> tableRefs = new ArrayList<>();
        for (TableRef ref : refs.values()) {
            boolean creates = created.contains(ref.identity.id());
            (creates ? createsTables : referencesTables).add(SqlSchemaExtractor.qualifiedName(ref.identity));
            (creates ? createdBare : referencedBare).add(ref.identity.table().original());
            tableRefs.add(ref.toFields(creates ? ROLE_CREATES : ROLE_REFERENCES));
        }
        List<String> indexBare = indexes.stream().map(SqlScriptArtifactFactory::bareName).toList();

        Map<String, Integer> statementCounts = new LinkedHashMap<>();
        for (String verb : SqlScriptStatements.VERBS) {
            Integer count = counts.get(verb);
            if (count != null) {
                statementCounts.put(verb, count);
            }
        }
        List<String> defining = distinct(createdBare, indexBare);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("scriptPath", relativePath);
        fields.put("createsTables", List.copyOf(createsTables));
        fields.put("referencesTables", List.copyOf(referencesTables));
        fields.put("createsIndexes", List.copyOf(indexes));
        fields.put("statementCounts", Collections.unmodifiableMap(statementCounts));
        fields.put("tableRefs", List.copyOf(tableRefs));
        fields.put(SearchContentTokens.FIELD, distinct(createdBare, referencedBare, indexBare));
        if (!defining.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, defining);
        }
        fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, "PRIMARY");

        StringBuilder snippet = new StringBuilder();
        statementCounts.forEach((verb, count) -> snippet.append(snippet.isEmpty() ? "" : " ")
                .append(verb).append('=').append(count));
        Evidence evidence = new Evidence("sql-schema", relativePath, statements.get(0).lineStart(),
                statements.get(statements.size() - 1).lineEnd(), snippet.toString(), "SQL script statements",
                allTerminated ? Confidence.EXACT : Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        int total = statementCounts.values().stream().mapToInt(Integer::intValue).sum();
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        String searchable = defining.isEmpty() ? relativePath : relativePath + " " + String.join(" ", defining);
        return Optional.of(new Artifact(ID_PREFIX + relativePath, KIND, "root", name, relativePath,
                "SQL script " + relativePath + ": " + total + " statement(s) over " + refs.size() + " table(s)",
                searchable, relativePath, Collections.unmodifiableMap(fields), "sql-schema", "artifacts-1",
                List.of(evidence)));
    }

    /** The last name component without its quotes: {@code acme.IDX_AUDIT_ID} → {@code IDX_AUDIT_ID}. */
    static String bareName(String rawName) {
        Matcher m = NAME_COMPONENT.matcher(rawName);
        String last = rawName;
        while (m.find()) {
            last = m.group();
        }
        boolean quoted = last.length() >= 2 && (last.startsWith("\"") || last.startsWith("`") || last.startsWith("["));
        return quoted ? last.substring(1, last.length() - 1) : last;
    }

    @SafeVarargs
    private static List<String> distinct(List<String>... lists) {
        Set<String> out = new LinkedHashSet<>();
        for (List<String> list : lists) {
            out.addAll(list);
        }
        return List.copyOf(out);
    }

    private static final class TableRef {
        private final DatabaseTableIdentity identity;
        private final Set<String> verbs = new LinkedHashSet<>();
        private final List<List<Integer>> lines = new ArrayList<>();
        private int statementCount;
        private boolean exact = true;

        TableRef(DatabaseTableIdentity identity) {
            this.identity = identity;
        }

        void add(ScriptStatement statement) {
            verbs.add(statement.verb());
            statementCount++;
            exact &= statement.terminated();
            if (lines.size() < MAX_LINES_PER_TABLE) {
                lines.add(List.of(statement.lineStart(), statement.lineEnd()));
            }
        }

        Map<String, Object> toFields(String role) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("tableId", identity.id());
            fields.put("role", role);
            fields.put("verbs", List.copyOf(verbs));
            fields.put("lines", List.copyOf(lines));
            fields.put("statementCount", statementCount);
            fields.put("exact", exact);
            return Collections.unmodifiableMap(fields);
        }
    }
}
