package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 447 (GPH-16): {@code trace_from_table} keeps the lowest-id mapper type per statement and the
 * lowest-id repository per entity, and now SAYS how many other qualifying associations it left out --
 * a per-row count plus one whole-result INFO diagnostic. Selection, rows, paging and coverage subjects
 * are unchanged; single-association tables carry neither the count nor the diagnostic.
 */
class TableTraceSecondaryAssociationTest {
    private static final String CODE = "table.secondary_associations_omitted";

    @TempDir
    Path projectRoot;

    private TableTraceResult trace(TraceFixtures.Fixture fixture, String table) {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);
        return service.traceFromTable(table, RetrievalControls.defaults(), null);
    }

    private static List<Diagnostic> omissions(TableTraceResult result) {
        return result.envelope().diagnostics().stream().filter(d -> CODE.equals(d.code())).toList();
    }

    private static long linksInto(TraceFixtures.Fixture fixture, String targetId, String type) {
        return fixture.links().stream().filter(l -> l.targetId().equals(targetId) && l.type().equals(type))
                .map(Link::sourceId).distinct().count();
    }

    @Test
    void aSecondEntityRepositoryIsCountedNotListed() {
        TraceFixtures.Fixture fixture = TraceFixtures.jpaThreeRepositories();
        assertThat(linksInto(fixture, "jpa.entity:Order", "repository_for_entity")).isEqualTo(3);

        List<EntityRepositoryMapper> rows = trace(fixture, "orders").entityRepositoryMappers();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).repository().artifactId()).isEqualTo("springdata.repository:OrderRepository");
        assertThat(rows.get(0).omittedRepositories()).isEqualTo(2);
    }

    @Test
    void aSecondMapperTypeIsCountedNotListed() {
        TraceFixtures.Fixture fixture = TraceFixtures.myBatisTwoMapperTypes();
        assertThat(linksInto(fixture, "mybatis.statement:UserMapper.selectById", "class.implements_statement"))
                .isEqualTo(2);

        List<StatementReaderWriter> rows = trace(fixture, "users").statementReadersWriters();

        assertThat(rows).hasSize(1);
        // Lowest by String.compareTo: "java.class:" sorts before "java.interface:".
        assertThat(rows.get(0).mapperType().artifactId()).isEqualTo("java.class:UserMapperImpl");
        assertThat(rows.get(0).omittedMapperTypes()).isEqualTo(1);
    }

    @Test
    void oneDiagnosticCarriesTheWholeResultTotals() {
        TableTraceResult result = trace(TraceFixtures.secondaryAssociationsCombined(), "orders");

        assertThat(omissions(result)).hasSize(1);
        Diagnostic d = omissions(result).get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details()).isEqualTo(Map.of("omittedMapperTypes", 1, "omittedRepositories", 2));
        assertThat(d.affectedArtifactIds())
                .containsExactly("jpa.entity:Order", "mybatis.statement:OrderMapper.selectById");
        assertThat(d.message()).isEqualTo("Only the lowest-id mapper type per statement and repository per "
                + "entity is listed; 1 mapper type(s) and 2 repository(ies) are omitted. Covering tests were "
                + "looked up only for listed associations.");
        // Diff-gate fold (Opus): both associations point AT the affected id, so the advice must name
        // the non-default direction of each tool, or a caller using defaults gets nothing back.
        assertThat(d.recommendedAction()).contains("traverse").contains("direction=reverse")
                .contains("query_graph").contains("direction=incoming")
                .contains("class.implements_statement").contains("repository_for_entity");
    }

    @Test
    void aJpaOnlyOmissionStillCarriesBothDetailKeys() {
        Diagnostic d = omissions(trace(TraceFixtures.jpaThreeRepositories(), "orders")).get(0);

        assertThat(d.details()).isEqualTo(Map.of("omittedMapperTypes", 0, "omittedRepositories", 2));
    }

    @Test
    void singleAssociationTablesCarryNoCountAndNoDiagnostic() {
        assertNoOmission(trace(TraceFixtures.jpaOnly(), "patient"));
        assertNoOmission(trace(TraceFixtures.myBatisOnly(), "users"));
        assertNoOmission(trace(TraceFixtures.myBatisJpaCombined(), "orders"));
    }

    @Test
    void theDiagnosticRidesEveryPage() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.secondaryAssociationsCombined());
        RetrievalControls one = new RetrievalControls(0.0, 1, 65536, 8, 8, 200, true, Set.of(), Set.of());

        TableTraceResult first = service.traceFromTable("orders", one, null);
        assertThat(first.envelope().continuation()).isNotNull();
        TableTraceResult second = service.traceFromTable("orders", one, first.envelope().continuation().cursor());

        assertThat(first.statementReadersWriters()).hasSize(1);
        assertThat(first.entityRepositoryMappers()).isEmpty();
        assertThat(second.entityRepositoryMappers()).hasSize(1);
        for (TableTraceResult page : List.of(first, second)) {
            assertThat(omissions(page)).hasSize(1);
            assertThat(omissions(page).get(0).details())
                    .isEqualTo(Map.of("omittedMapperTypes", 1, "omittedRepositories", 2));
        }
    }

    @Test
    void selectionAndCountUseOnePredicate() {
        TraceFixtures.Fixture fixture = TraceFixtures.entityWithoutRepositoryAndForeignLink();
        assertThat(fixture.links()).anyMatch(l -> l.targetId().equals("jpa.entity:Audit") && l.type().equals("calls"));

        TableTraceResult result = trace(fixture, "audit");

        // The calls link neither becomes the repository nor counts as an omitted one.
        assertThat(result.entityRepositoryMappers()).hasSize(1);
        assertThat(result.entityRepositoryMappers().get(0).repository()).isNull();
        assertThat(result.entityRepositoryMappers().get(0).omittedRepositories()).isZero();
        assertThat(omissions(result)).isEmpty();

        // Diff-gate fold (Opus): with a real repository beside the calls link, a type-blind count would
        // report 1 omitted and a type-blind selection would pick the (lower-id) calls source.
        TraceFixtures.Fixture withRepository = TraceFixtures.entityWithRepositoryAndForeignLink();
        assertThat(withRepository.links()).filteredOn(l -> l.targetId().equals("jpa.entity:Audit")
                && !l.type().equals("maps_to")).hasSize(2);
        EntityRepositoryMapper row = trace(withRepository, "audit").entityRepositoryMappers().get(0);
        assertThat(row.repository().artifactId()).isEqualTo("springdata.repository:AuditRepository");
        assertThat(row.omittedRepositories()).isZero();
    }

    @Test
    void aStatementBothReadAndWrittenCountsOnceInTheTotals() {
        TableTraceResult result = trace(TraceFixtures.readAndWriteStatementTwoTypes(), "ledger");

        assertThat(result.statementReadersWriters()).extracting(StatementReaderWriter::access)
                .containsExactly(Access.READ, Access.WRITE);
        assertThat(result.statementReadersWriters()).extracting(StatementReaderWriter::omittedMapperTypes)
                .containsExactly(1, 1);
        Diagnostic d = omissions(result).get(0);
        assertThat(d.details()).isEqualTo(Map.of("omittedMapperTypes", 1, "omittedRepositories", 0));
        assertThat(d.affectedArtifactIds()).containsExactly("mybatis.statement:LedgerMapper.upsert");
    }

    @Test
    void duplicateLinksFromOneSourceCountOnce() {
        TraceFixtures.Fixture fixture = TraceFixtures.duplicateRepositoryLink();
        assertThat(fixture.links().stream().filter(l -> l.type().equals("repository_for_entity")).count())
                .as("two distinct link ids from ONE repository").isEqualTo(2);

        // The snapshot merges links on source|type|target, so the duplicate never reaches the walker
        // (this is why plan mutation M2 is equivalent) -- asserted, not assumed (diff-gate fold).
        GraphSnapshot snapshot = new GraphSnapshotStore().build("g", "g", fixture.artifacts(), fixture.links());
        assertThat(snapshot.linksTo("jpa.entity:Patient")).filteredOn(
                l -> l.type().equals("repository_for_entity")).hasSize(1);
        TableTraceResult result = trace(fixture, "patient");

        assertThat(result.entityRepositoryMappers().get(0).repository().artifactId())
                .isEqualTo("springdata.repository:PatientRepository");
        assertThat(result.entityRepositoryMappers().get(0).omittedRepositories()).isZero();
        assertThat(omissions(result)).isEmpty();
    }

    @Test
    void aNegativeCountIsRejected() {
        TraceHop hop = trace(TraceFixtures.jpaOnly(), "patient").entityRepositoryMappers().get(0).entity();
        org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
                .isThrownBy(() -> new EntityRepositoryMapper(hop, null, -1));
        org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
                .isThrownBy(() -> new StatementReaderWriter(hop, Access.READ, null, -1));
    }

    private static void assertNoOmission(TableTraceResult result) {
        assertThat(result.statementReadersWriters()).allMatch(r -> r.omittedMapperTypes() == 0);
        assertThat(result.entityRepositoryMappers()).allMatch(r -> r.omittedRepositories() == 0);
        assertThat(omissions(result)).isEmpty();
    }
}
