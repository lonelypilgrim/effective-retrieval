package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Feature 106: materializes the {@code liquibase.changeset} provenance artifact and the
 * {@code changeset.creates_table} link (changeset -&gt; db.table) per {@code <createTable>}. The changeset id
 * {@code liquibase.changeset:<author>:<id>:<file>} is deterministic so an included changelog re-reached via
 * {@code <include>} re-produces a byte-identical artifact that exact-id dedup collapses (exactly-once).
 */
final class LiquibaseChangesetArtifactFactory {
    static final String KIND = "liquibase.changeset";
    static final String LINK_CREATES_TABLE = "changeset.creates_table";
    static final String ID_PREFIX = "liquibase.changeset:";
    private static final String PRODUCER = LiquibaseDiagnosticCodes.PRODUCER;

    private LiquibaseChangesetArtifactFactory() {
    }

    /** Additive field on the changeset artifact listing the {@code db.table} ids it creates (in order). */
    static final String CREATED_TABLE_IDS_FIELD = "createdTableIds";
    /** Additive field carrying each created table's 1-based createTable line (parallel to ids). */
    static final String CREATED_TABLE_LINES_FIELD = "createdTableLines";
    /**
     * Feature 108: additive field carrying the created tables' human <em>display names</em> (ordered,
     * de-duplicated, parallel in membership to {@link #CREATED_TABLE_IDS_FIELD}) so a table-name query finds
     * the creating changeset. The names are the faithful {@code createTable.tableName()} originals (original
     * case for unquoted identifiers), NOT the normalized/uppercased form recoverable from the encoded id.
     */
    static final String CREATES_TABLES_FIELD = "createsTables";
    /**
     * Feature 145: additive field carrying the tables this changeSet REFERENCES but does not create
     * (ordered, de-duplicated, DISJOINT from {@link #CREATES_TABLES_FIELD}), for auditability. Omitted when
     * empty. Sourced from {@link ParsedChangelog.ParsedChangeSet#referencedTables()}.
     */
    static final String REFERENCES_TABLES_FIELD = "referencesTables";

    static String changesetId(ParsedChangelog.ParsedChangeSet changeSet) {
        return ID_PREFIX + changeSet.author() + ":" + changeSet.id() + ":" + changeSet.file();
    }

    /**
     * Build the changeset artifact. {@code createdTableIds}/{@code createdTableLines} carry the (ordered,
     * deduplicated) {@code db.table} ids this changeSet creates and their createTable lines, so the link pass
     * can emit {@code changeset.creates_table} links purely from the materialized artifacts (no re-parse).
     */
    static Artifact changesetArtifact(ParsedChangelog.ParsedChangeSet changeSet, List<String> createdTableIds,
            List<Integer> createdTableLines, List<String> createdTableNames, String generationId) {
        String id = changesetId(changeSet);
        String name = changeSet.author() + ":" + changeSet.id();
        String qualifiedName = changeSet.file() + "::" + name;
        Evidence evidence = new Evidence(PRODUCER, changeSet.file(), changeSet.line(), changeSet.line(),
                "changeSet id=" + changeSet.id() + " author=" + changeSet.author(), "Liquibase changeSet",
                Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("changesetId", changeSet.id());
        fields.put("changesetAuthor", changeSet.author());
        fields.put("changesetFile", changeSet.file());
        fields.put("createsTableCount", createdTableIds.size());
        fields.put(CREATED_TABLE_IDS_FIELD, List.copyOf(createdTableIds));
        fields.put(CREATED_TABLE_LINES_FIELD, List.copyOf(createdTableLines));
        fields.put(CREATES_TABLES_FIELD, List.copyOf(createdTableNames));
        // Feature 145: the tables this changeSet REFERENCES but does not create — disjoint from the created
        // display names (safety net against any display-vs-raw divergence), de-duplicated, order preserved.
        List<String> referencedTables = new ArrayList<>();
        for (String tableName : changeSet.referencedTables()) {
            if (!createdTableNames.contains(tableName) && !referencedTables.contains(tableName)) {
                referencedTables.add(tableName);
            }
        }
        if (!referencedTables.isEmpty()) {
            fields.put(REFERENCES_TABLES_FIELD, List.copyOf(referencedTables));
        }
        // Feature 144 + 145: publish the UNION of created-table names (first, existing order) and referenced
        // table names (first-appearance) as generic deterministically-searchable content tokens, so a query
        // equal to ANY created OR referenced table name matches this changeset at MatchPhase.CONTENT instead
        // of via BM25. De-duplicated on first appearance; omitted entirely when the union is empty.
        List<String> contentTokens = new ArrayList<>();
        for (String tableName : createdTableNames) {
            if (!contentTokens.contains(tableName)) {
                contentTokens.add(tableName);
            }
        }
        contentTokens.addAll(referencedTables);
        if (!contentTokens.isEmpty()) {
            fields.put(SearchContentTokens.FIELD, List.copyOf(contentTokens));
        }
        // Feature 146: publish the DEFINING subset — the table names this changeset CREATES (deduped,
        // created-first, no HashSet ⇒ byte-stable order, mirroring 145). A search-time CONTENT match
        // whose value is in this set is labelled DEFINES, else REFERENCES. Omitted when empty.
        List<String> definingTokens = new ArrayList<>();
        for (String tableName : createdTableNames) {
            if (!definingTokens.contains(tableName)) {
                definingTokens.add(tableName);
            }
        }
        if (!definingTokens.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, List.copyOf(definingTokens));
        }
        fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, sourceStatus(changeSet).name());
        // 106 base (author id file); 108 appends the CREATED table display names, single-space-joined, with
        // no trailing space / empty token when no table is created (FR-001/FR-003). Feature 145 (FR-013):
        // referenced names are NOT appended here — CONTENT is the authoritative path; a BM25 copy would only
        // enlarge the lexical false-positive surface.
        String base = changeSet.author() + " " + changeSet.id() + " " + changeSet.file();
        String searchable = createdTableNames.isEmpty()
                ? base
                : base + " " + String.join(" ", createdTableNames);
        return new Artifact(id, KIND, "root", name, qualifiedName,
                "Liquibase changeSet " + name + " in " + changeSet.file(), searchable, changeSet.file(),
                Map.copyOf(fields), PRODUCER, generationId, List.of(evidence));
    }

    private static ContentSourceStatus sourceStatus(ParsedChangelog.ParsedChangeSet changeSet) {
        return isGeneratedSnapshot(changeSet) ? ContentSourceStatus.GENERATED : ContentSourceStatus.PRIMARY;
    }

    private static boolean isGeneratedSnapshot(ParsedChangelog.ParsedChangeSet changeSet) {
        return isSchemaOnlySnapshotPath(changeSet.file())
                || hasGeneratedMarker(changeSet.author())
                || hasGeneratedMarker(changeSet.id());
    }

    private static boolean isSchemaOnlySnapshotPath(String file) {
        if (file == null || file.isBlank()) {
            return false;
        }
        String normalized = file.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.contains("/snapshots/schema-only/")
                || normalized.startsWith("snapshots/schema-only/");
    }

    private static boolean hasGeneratedMarker(String value) {
        return value != null && value.trim().toLowerCase(Locale.ROOT).endsWith("(generated)");
    }

    /** Reconstruct the {@code changeset.creates_table} links from a materialized changeset artifact. */
    @SuppressWarnings("unchecked")
    static List<Link> createsTableLinks(Artifact changesetArtifact) {
        Object idsRaw = changesetArtifact.fields().get(CREATED_TABLE_IDS_FIELD);
        Object linesRaw = changesetArtifact.fields().get(CREATED_TABLE_LINES_FIELD);
        if (!(idsRaw instanceof List<?> ids) || ids.isEmpty()) {
            return List.of();
        }
        List<?> lines = linesRaw instanceof List<?> l ? l : List.of();
        String changesetId = changesetArtifact.id();
        String file = String.valueOf(changesetArtifact.fields().get("changesetFile"));
        String generationId = changesetArtifact.generationId();
        return java.util.stream.IntStream.range(0, ids.size())
                .mapToObj(i -> {
                    String tableId = String.valueOf(ids.get(i));
                    int line = i < lines.size() && lines.get(i) instanceof Number n ? n.intValue() : 1;
                    String linkId = changesetId + ":creates_table:" + tableId;
                    Evidence evidence = new Evidence(PRODUCER, file, line, line, "createTable",
                            "changeSet createTable", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
                    return new Link(linkId, changesetId, tableId, LINK_CREATES_TABLE, Confidence.EXACT,
                            "changeSet createTable", Map.of(), PRODUCER, generationId, List.of(evidence));
                })
                .collect(Collectors.toList());
    }
}
