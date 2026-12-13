package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClustersSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.CountList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Generation;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.RootList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.TestsSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Totals;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.UncertaintySummary;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 — the {@code get_architecture} MCP tool maps the bounded {@link ArchitectureOverview} to the
 * JSON payload declared by {@code get_architecture.schema.json}: totals + capped lists + status (T016).
 * The descriptor exposes the explicit, bounded schema; the not-indexed envelope renders the
 * {@code architecture.not_indexed} status.
 */
class GetArchitectureToolTest {

    @Test
    void descriptorReferencesTheExplicitBoundedSchema() {
        GetArchitectureTool tool = new GetArchitectureTool();
        var descriptor = tool.descriptor();
        assertThat(descriptor.name()).isEqualTo("get_architecture");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/get_architecture.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/get_architecture.schema.json");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144);
    }

    @Test
    void schemaResourceIsPresentAndDeclaresBoundedShape() throws Exception {
        Path schema = root().resolve("retrieval-mcp/src/main/resources/mcp/tools/get_architecture.schema.json");
        String text = Files.readString(schema);
        assertThat(text).contains(
                "\"get_architecture\"",
                "\"status\"",
                "\"totals\"",
                "\"entrypoints\"",
                "\"persistence\"",
                "\"uncertainty\"",
                "\"truncated\"",
                "\"omittedCount\"",
                "architecture.not_indexed",
                "\"maxResponseBytes\": 262144");
    }

    @Test
    void payloadMapsTheModelTotalsCappedListsAndStatus() {
        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", null, "2026-06-02T00:00:00Z"),
                new Totals(10L, 7L, 3, 2, 2, 1),
                new CountList(List.of(new KindCount("java.class", 5), new KindCount("db.table", 2)), true, 1),
                new CountList(List.of(new KindCount("calls", 4)), false, 0),
                new CountList(List.of(new KindCount("role.controller", 3)), false, 0),
                new RootList(Map.of("src/main/java", 8), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Ctrl", "java.class", "Ctrl",
                        "role.controller", 6L, null, null)), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("db.table:orders", "db.table", "orders",
                        null, 3L, 1, 1)), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Ctrl", "java.class", "Ctrl",
                        null, 6L, null, null)), false, 0),
                new TestsSummary(4L, 2L, 0.5, 0.5),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of("WARN", 2), List.of(new DiagnosticCodeCount("x.code", 2)),
                        false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);

        assertThat(payload.get("status")).isEqualTo("ok");
        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) payload.get("totals");
        assertThat(totals.get("artifactCount")).isEqualTo(10L);
        assertThat(totals.get("distinctKinds")).isEqualTo(3);

        @SuppressWarnings("unchecked")
        Map<String, Object> kinds = (Map<String, Object>) payload.get("kinds");
        assertThat(kinds.get("truncated")).isEqualTo(true);
        assertThat(kinds.get("omittedCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> kindEntries = (List<Map<String, Object>>) kinds.get("entries");
        assertThat(kindEntries).extracting(e -> e.get("name")).containsExactly("java.class", "db.table");
        assertThat(kindEntries.get(0).get("count")).isEqualTo(5);

        @SuppressWarnings("unchecked")
        Map<String, Object> persistence = (Map<String, Object>) payload.get("persistence");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> persistenceAnchors = (List<Map<String, Object>>) persistence.get("anchors");
        assertThat(persistenceAnchors.get(0).get("id")).isEqualTo("db.table:orders");
        assertThat(persistenceAnchors.get(0).get("entityCount")).isEqualTo(1);
        assertThat(persistenceAnchors.get(0).get("changesetCount")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> clusters = (Map<String, Object>) payload.get("clusters");
        assertThat(clusters.get("note")).isEqualTo("clustering.not_indexed");

        @SuppressWarnings("unchecked")
        Map<String, Object> tests = (Map<String, Object>) payload.get("tests");
        assertThat(tests.get("coverageRatio")).isEqualTo(0.5);
        // Feature 207 (I-3): graphLinkedTestRatio is the renamed primary key, identical value.
        assertThat(tests.get("graphLinkedTestRatio")).isEqualTo(0.5);
    }

    @Test
    void payloadEmitsBothGraphLinkedTestRatioAndCoverageRatioWithIdenticalValue() {
        // Feature 207 (I-3 / AC3): the hand-built payload carries BOTH the renamed key and the deprecated
        // alias, with the identical value (the record-level test alone is insufficient — toPayload is manual).
        double ratio = 6.0 / 8.0;
        ArchitectureOverview overview = overviewWithTests(new TestsSummary(8L, 6L, ratio, ratio));

        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);

        @SuppressWarnings("unchecked")
        Map<String, Object> tests = (Map<String, Object>) payload.get("tests");
        assertThat(tests)
                .containsEntry("graphLinkedTestRatio", ratio)
                .containsEntry("coverageRatio", ratio);
    }

    @Test
    void payloadMapsRootsTopDegreeSecurityAndUncertaintySectionsExactly() {
        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", "FRESH", "2026-06-02T00:00:00Z"),
                new Totals(20L, 15L, 4, 3, 2, 2),
                new CountList(List.of(), false, 0),
                new CountList(List.of(new KindCount("calls", 9)), true, 5),
                new CountList(List.of(), false, 0),
                new RootList(new java.util.LinkedHashMap<>(Map.of("src/main/java", 12)), true, 3),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("security.rule:auth", "security.rule", "auth",
                        "role.security", 4L, null, null)), false, 0),
                new AnchorList(List.of(new ArchitectureAnchor("java.class:Hub", "java.class", "Hub", null,
                        11L, null, null)), true, 7),
                new TestsSummary(8L, 6L, 0.75, 0.75),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(new java.util.LinkedHashMap<>(Map.of("WARN", 3, "ERROR", 1)),
                        List.of(new DiagnosticCodeCount("a.code", 3)), true, 2),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);

        // generation
        @SuppressWarnings("unchecked")
        Map<String, Object> generation = (Map<String, Object>) payload.get("generation");
        assertThat(generation).containsEntry("generationId", "generation-1")
                .containsEntry("freshness", "FRESH").containsEntry("completedAt", "2026-06-02T00:00:00Z");

        // linkTypes truncation metadata flows through.
        @SuppressWarnings("unchecked")
        Map<String, Object> linkTypes = (Map<String, Object>) payload.get("linkTypes");
        assertThat(linkTypes).containsEntry("truncated", true).containsEntry("omittedCount", 5);

        // roots
        @SuppressWarnings("unchecked")
        Map<String, Object> roots = (Map<String, Object>) payload.get("roots");
        assertThat(roots).containsEntry("truncated", true).containsEntry("omittedCount", 3);
        @SuppressWarnings("unchecked")
        Map<String, Object> originCounts = (Map<String, Object>) roots.get("originCounts");
        assertThat(originCounts).containsEntry("src/main/java", 12);

        // security anchor with role + degree.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> security =
                (List<Map<String, Object>>) ((Map<String, Object>) payload.get("security")).get("anchors");
        assertThat(security.get(0)).containsEntry("id", "security.rule:auth")
                .containsEntry("role", "role.security").containsEntry("degree", 4L);

        // topDegree truncation + the hub.
        @SuppressWarnings("unchecked")
        Map<String, Object> topDegree = (Map<String, Object>) payload.get("topDegree");
        assertThat(topDegree).containsEntry("truncated", true).containsEntry("omittedCount", 7);

        // uncertainty histogram + codes + truncation.
        @SuppressWarnings("unchecked")
        Map<String, Object> uncertainty = (Map<String, Object>) payload.get("uncertainty");
        @SuppressWarnings("unchecked")
        Map<String, Object> bySeverity = (Map<String, Object>) uncertainty.get("countsBySeverity");
        assertThat(bySeverity).containsEntry("WARN", 3).containsEntry("ERROR", 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> codes = (List<Map<String, Object>>) uncertainty.get("codes");
        assertThat(codes.get(0)).containsEntry("code", "a.code").containsEntry("count", 3);
        assertThat(uncertainty).containsEntry("truncated", true).containsEntry("omittedCount", 2);

        // tests coverageRatio
        @SuppressWarnings("unchecked")
        Map<String, Object> tests = (Map<String, Object>) payload.get("tests");
        assertThat(tests).containsEntry("testMethodCount", 8L).containsEntry("linkedTestCount", 6L)
                .containsEntry("coverageRatio", 0.75);
    }

    @Test
    void payloadIsJacksonSerializableWithinTheSizeCeilingAndPreservesNullableFields() throws Exception {
        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                null,                                       // null generation must serialize as JSON null
                new Totals(3L, 1L, 2, 1, 1, 0),
                new CountList(List.of(new KindCount("java.class", 2)), false, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(new KindCount("role.unknown", 3)), false, 0),
                new RootList(Map.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                // a persistence anchor with explicit zero entity/changeset counts (absent plugins)
                new AnchorList(List.of(new ArchitectureAnchor("db.table:t", "db.table", "t", null, 0L, 0, 0)),
                        false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new TestsSummary(0L, 0L, null, null),      // null ratios must serialize as JSON null
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);

        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);
        byte[] bytes = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(payload);

        assertThat(bytes.length).isLessThanOrEqualTo(262_144);
        assertThat(payload.get("generation")).isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> tests = (Map<String, Object>) payload.get("tests");
        assertThat(tests).containsEntry("coverageRatio", null);
        @SuppressWarnings("unchecked")
        Map<String, Object> persistence = (Map<String, Object>) payload.get("persistence");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> anchors = (List<Map<String, Object>>) persistence.get("anchors");
        assertThat(anchors.get(0).get("entityCount")).isEqualTo(0);
        assertThat(anchors.get(0).get("role")).isNull();
    }

    @Test
    void handleWithoutAFacadeFailsLoudly() {
        assertThat(new GetArchitectureTool().name()).isEqualTo("get_architecture");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new GetArchitectureTool().handle(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("facade");
    }

    @Test
    void notIndexedEnvelopeRendersTheArchitectureNotIndexedStatus() {
        ArchitectureOverview notIndexed = new io.effective.retrieval.core.runtime.architecture
                .ArchitectureReadModel().overview(null, null, null);
        Map<String, Object> payload = GetArchitectureTool.toPayload(notIndexed);
        assertThat(payload.get("status")).isEqualTo("architecture.not_indexed");
        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) payload.get("totals");
        assertThat(totals.get("artifactCount")).isEqualTo(0L);
    }

    private static Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }

    /** A minimal OK overview carrying only the given {@link TestsSummary} (other sections empty). */
    private static ArchitectureOverview overviewWithTests(TestsSummary tests) {
        return new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                new Generation("generation-1", null, "2026-06-02T00:00:00Z"),
                new Totals(0L, 0L, 0, 0, 0, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new RootList(Map.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                tests,
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);
    }
}
