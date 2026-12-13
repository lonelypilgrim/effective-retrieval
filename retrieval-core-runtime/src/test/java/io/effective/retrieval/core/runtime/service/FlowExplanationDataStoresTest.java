package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 072 — {@code dataStoresReached} is computed from the FULL accepted traversal and is
 * therefore independent of step pagination, with per-table access-mode aggregation, deterministic
 * order, and a truncation diagnostic.
 */
class FlowExplanationDataStoresTest {

    @TempDir
    Path projectRoot;

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private FlowExplanationResult explain(List<Artifact> artifacts, List<Link> links, String entry,
            int maxResults) {
        RetrievalService service = indexedService(projectRoot, "gen-1", artifacts, links);
        return service.explainFlow(new FlowExplanationQuery(entry, controls(maxResults), null));
    }

    @Test
    void reachedTableIsSurfacedEvenWhenPaginatedOffThePage() {
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("spring.bean:b1", "spring.bean", "b1", "b1", "role.service"),
                artifact("spring.bean:b2", "spring.bean", "b2", "b2", "role.service"),
                artifact("spring.bean:svc", "spring.bean", "svc", "svc", "role.service"),
                artifact("spring.bean:dao", "spring.bean", "dao", "dao", "role.data_access"),
                artifact("db.table:T", "db.table", "T", "T", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "spring.bean:b1", "calls"),
                link("struts.action:A", "spring.bean:b2", "calls"),
                link("struts.action:A", "spring.bean:svc", "calls"),
                link("spring.bean:svc", "spring.bean:dao", "injects"),
                link("spring.bean:dao", "db.table:T", "reads"));

        // maxResults=2 → the table hop (last in BFS order) is paginated off page 1.
        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 2);

        assertThat(r.steps()).hasSize(2);
        assertThat(r.steps()).extracting(s -> s.artifactId()).doesNotContain("db.table:T");
        assertThat(r.dataStoresReached()).extracting(FlowDataStore::artifactId).containsExactly("db.table:T");
        FlowDataStore ds = r.dataStoresReached().get(0);
        assertThat(ds.kind()).isEqualTo("db.table");
        assertThat(ds.name()).isEqualTo("T");
        assertThat(ds.accessMode()).isEqualTo("read");
    }

    @Test
    void accessModeAggregatesReadAndWriteToBoth() {
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("db.table:T", "db.table", "T", "T", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "db.table:T", "reads"),
                link("struts.action:A", "db.table:T", "writes"));

        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 20);

        assertThat(r.dataStoresReached()).extracting(FlowDataStore::artifactId).containsExactly("db.table:T");
        assertThat(r.dataStoresReached().get(0).accessMode()).isEqualTo("both");
    }

    @Test
    void accessModeReadOnlyWriteOnlyAndNonAccessNull() {
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("db.table:T1", "db.table", "T1", "T1", "role.data_store"),
                artifact("db.table:T2", "db.table", "T2", "T2", "role.data_store"),
                artifact("db.table:T3", "db.table", "T3", "T3", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "db.table:T1", "reads"),
                link("struts.action:A", "db.table:T2", "writes"),
                link("struts.action:A", "db.table:T3", "renders"));

        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 20);

        // deterministic id order T1,T2,T3
        assertThat(r.dataStoresReached()).extracting(FlowDataStore::artifactId)
                .containsExactly("db.table:T1", "db.table:T2", "db.table:T3");
        assertThat(r.dataStoresReached()).extracting(FlowDataStore::accessMode)
                .containsExactly("read", "write", null);
    }

    @Test
    void tableReachedAtMultipleDistancesYieldsSingleAggregatedEntry() {
        // T reached directly (reads, depth 1) AND via a dao hop (writes, depth 2): one entry, "both".
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("spring.bean:dao", "spring.bean", "dao", "dao", "role.data_access"),
                artifact("db.table:T", "db.table", "T", "T", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "db.table:T", "reads"),
                link("struts.action:A", "spring.bean:dao", "injects"),
                link("spring.bean:dao", "db.table:T", "writes"));

        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 20);

        assertThat(r.dataStoresReached()).extracting(FlowDataStore::artifactId).containsExactly("db.table:T");
        assertThat(r.dataStoresReached().get(0).accessMode()).isEqualTo("both");
    }

    @Test
    void dataStoresReachedRespectsAllowedArtifactKindsFilter() {
        // dataStoresReached is computed from the ACCEPTED traversal, so when a caller restricts
        // allowedArtifactKinds to exclude db.table, the table hop is never accepted and the list
        // is empty — the summary reflects exactly the (filtered) flow the agent asked for.
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("spring.bean:svc", "spring.bean", "svc", "svc", "role.service"),
                artifact("db.table:T", "db.table", "T", "T", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "spring.bean:svc", "calls"),
                link("spring.bean:svc", "db.table:T", "reads"));
        RetrievalService service = indexedService(projectRoot, "gen-1", artifacts, links);

        FlowExplanationResult r = service.explainFlow(new FlowExplanationQuery("struts.action:A",
                controls(20), Set.of("struts.action", "spring.bean"), null));

        assertThat(r.dataStoresReached()).isEmpty();
    }

    @Test
    void noTableReachedYieldsEmptyDataStores() {
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("spring.bean:b1", "spring.bean", "b1", "b1", "role.service"));
        List<Link> links = List.of(link("struts.action:A", "spring.bean:b1", "calls"));

        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 20);

        assertThat(r.dataStoresReached()).isEmpty();
    }

    @Test
    void dataStoresListIsCappedAtMaxResultsWithTruncationDiagnostic() {
        List<Artifact> artifacts = List.of(
                artifact("struts.action:A", "struts.action", "A", "A", "role.entrypoint"),
                artifact("db.table:T1", "db.table", "T1", "T1", "role.data_store"),
                artifact("db.table:T2", "db.table", "T2", "T2", "role.data_store"),
                artifact("db.table:T3", "db.table", "T3", "T3", "role.data_store"));
        List<Link> links = List.of(
                link("struts.action:A", "db.table:T1", "reads"),
                link("struts.action:A", "db.table:T2", "reads"),
                link("struts.action:A", "db.table:T3", "reads"));

        FlowExplanationResult r = explain(artifacts, links, "struts.action:A", 2);

        // cap=2 → first two by sorted id; T3 truncated.
        assertThat(r.dataStoresReached()).extracting(FlowDataStore::artifactId)
                .containsExactly("db.table:T1", "db.table:T2");
        List<io.effective.retrieval.core.api.model.Diagnostic> trunc = r.diagnostics().stream()
                .filter(d -> "flow.data_stores_truncated".equals(d.code())).toList();
        assertThat(trunc).hasSize(1);
        assertThat(trunc.get(0).details()).containsEntry("reached", 3).containsEntry("returned", 2);
    }
}
