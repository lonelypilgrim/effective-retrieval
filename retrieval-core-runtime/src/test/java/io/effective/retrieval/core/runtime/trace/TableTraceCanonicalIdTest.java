package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T024, Q1, 149-trap guard) — the canonical {@code db.table} id is the resolver's pick and
 * is the one carrying the {@code table.read_by}/{@code table.written_by} links; a non-canonical same-named
 * twin carries ZERO reverse links; an ambiguous name surfaces {@code table.ambiguous} with no silent root.
 */
class TableTraceCanonicalIdTest {

    @TempDir
    Path projectRoot;

    private static List<Link> linksFrom(GraphSnapshot snapshot, String id) {
        List<Link> links = new ArrayList<>();
        snapshot.linksFrom(id).forEach(links::add);
        return links;
    }

    @Test
    void resolverPicksCanonicalIdAndThatIdCarriesTheReverseLinksWhileTheTwinCarriesNone() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.tableCanonicalId());
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // (a) resolver pick (via the legacy id) == the fixture's expected canonical id.
        TableTraceResult result = service.traceFromTable(TraceFixtures.ACCOUNT_LEGACY_ID,
                RetrievalControls.defaults(), null);
        assertThat(result.envelope().subject()).isEqualTo(TraceFixtures.CANONICAL_ACCOUNT_ID);

        // (b) linksFrom(canonical) contains the table.read_by reverse link to the statement.
        assertThat(linksFrom(snapshot, TraceFixtures.CANONICAL_ACCOUNT_ID))
                .anySatisfy(link -> {
                    assertThat(link.type()).isEqualTo("table.read_by");
                    assertThat(link.targetId()).isEqualTo("mybatis.statement:AccountMapper.selectById");
                });
        // The MyBatis section is non-empty from the canonical root.
        assertThat(result.statementReadersWriters()).extracting(r -> r.statement().artifactId())
                .containsExactly("mybatis.statement:AccountMapper.selectById");

        // (c) the non-canonical same-named twin carries ZERO reverse links.
        assertThat(linksFrom(snapshot, TraceFixtures.NON_CANONICAL_ACCOUNT_TWIN_ID)).isEmpty();
    }

    @Test
    void mapperTypeIsReachedFromTheStatementViaClassImplementsStatement() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.tableCanonicalId());
        TableTraceResult result = service.traceFromTable(TraceFixtures.ACCOUNT_LEGACY_ID,
                RetrievalControls.defaults(), null);
        StatementReaderWriter row = result.statementReadersWriters().get(0);
        assertThat(row.mapperType()).isNotNull();
        assertThat(row.mapperType().artifactId()).isEqualTo("java.interface:AccountMapper");
        assertThat(row.mapperType().linkType()).isEqualTo("class.implements_statement");
    }

    @Test
    void ambiguousTableNameSurfacesTheDiagnosticWithNoSilentRoot() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.tableAmbiguous());
        // "ledger" matches two distinct qualified tables -> AMBIGUOUS, no silent root.
        TableTraceResult result = service.traceFromTable("ledger", RetrievalControls.defaults(), null);

        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code).contains("table.ambiguous");
        assertThat(result.statementReadersWriters()).isEmpty();
        assertThat(result.entityRepositoryMappers()).isEmpty();
    }
}
