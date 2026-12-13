package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 288 (T005, FR-006/FR-011, AC-006/AC-011/AC-011a) — link-phase emission: {@code reads}/
 * {@code writes} link shape, evidence, cross-property dedupe/sort, and the
 * {@code sqlconfig.dynamic_sql_unresolved}/{@code sqlconfig.value_truncated} diagnostics emitted at the
 * LINK layer (guards a wiring regression that only the shared util is exercised — case (g)).
 */
class SqlConfigTableLinkExtractorTest {

    private static final String CMS_RESOURCES_ID =
            "db.table:catalog=@missing;schema=@missing;table=u:CMS_RESOURCES";

    @Test
    void cleanReadEmitsOneReadsLinkWithExactShapeAndEvidence() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.resources",
                "SELECT id FROM CMS_RESOURCES", "src/main/resources/opencms.properties", 12, 12);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(property)));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.sourceId()).isEqualTo(property.id());
            assertThat(link.targetId()).isEqualTo(CMS_RESOURCES_ID);
            assertThat(link.id()).isEqualTo(property.id() + ":reads:" + CMS_RESOURCES_ID);
            assertThat(link.producer()).isEqualTo("sqlconfig");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.reason()).contains("CMS_RESOURCES");
            assertThat(link.evidence()).singleElement().satisfies(ev -> {
                assertThat(ev.sourcePath()).isEqualTo("src/main/resources/opencms.properties");
                assertThat(ev.lineStart()).isEqualTo(12);
                assertThat(ev.lineEnd()).isEqualTo(12);
                assertThat(ev.snippet()).contains("CMS_RESOURCES");
            });
        });
    }

    @Test
    void cleanWriteEmitsOneWritesLink() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.audit.log",
                "INSERT INTO CMS_LOG (id) VALUES (1)", "src/main/resources/opencms.properties", 4, 4);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(property)));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("writes");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:CMS_LOG");
        });
    }

    @Test
    void dynamicTablePositionEmitsZeroLinksAndOneDiagnostic() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.dynamic",
                "SELECT * FROM ${tableName}", "src/main/resources/opencms.properties", 7, 7);

        LinkContext context = context(List.of(property));
        List<Link> links = new SqlConfigTableLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED);
            assertThat(diagnostic.severity().name()).isEqualTo("WARN");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(property.id());
        });
    }

    @Test
    void dynamicTablePositionDiagnosticCarriesFullDetailsForAgentTriage() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.dynamic",
                "SELECT * FROM ${tableName}", "src/main/resources/opencms.properties", 7, 8);

        LinkContext context = context(List.of(property));
        new SqlConfigTableLinkExtractor().extract(context);

        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.details()).containsEntry("propertyId", property.id());
            assertThat(diagnostic.details()).containsEntry("token", "${tableName}");
            assertThat(diagnostic.details())
                    .containsEntry("sourcePath", "src/main/resources/opencms.properties");
            assertThat(diagnostic.details()).containsEntry("lineStart", 7);
            assertThat(diagnostic.details()).containsEntry("lineEnd", 8);
            assertThat(diagnostic.details()).containsEntry("targetEmitted", false);
            assertThat(diagnostic.producer()).isEqualTo("sqlconfig");
            assertThat(diagnostic.generationId()).isEqualTo("graph-1");
            assertThat(diagnostic.recommendedAction()).isNotBlank();
        });
    }

    @Test
    void redactedOrNonSqlValueEmitsZeroLinksAndZeroDiagnostics() {
        Artifact redacted = SqlConfigTableArtifactFactoryTest.property("db.password", "[REDACTED]",
                "src/main/resources/app.properties", 1, 1);
        Artifact plain = SqlConfigTableArtifactFactoryTest.property("feature.flag", "enabled",
                "src/main/resources/app.properties", 2, 2);

        LinkContext context = context(List.of(redacted, plain));
        List<Link> links = new SqlConfigTableLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void shuffledInputYieldsIdenticalSortedDedupedLinkList() {
        Artifact a = SqlConfigTableArtifactFactoryTest.property("db.query.a", "SELECT * FROM ALPHA",
                "src/main/resources/a.properties", 1, 1);
        Artifact b = SqlConfigTableArtifactFactoryTest.property("db.query.b", "SELECT * FROM BETA",
                "src/main/resources/b.properties", 2, 2);

        List<Link> order1 = new SqlConfigTableLinkExtractor().extract(context(List.of(a, b)));
        List<Link> order2 = new SqlConfigTableLinkExtractor().extract(context(List.of(b, a)));

        assertThat(order1).extracting(Link::id).isEqualTo(order2.stream().map(Link::id).toList());
        assertThat(order1).extracting(Link::sourceId).isSorted();
    }

    @Test
    void twoDistinctPropertiesNamingSameTableProduceTwoDistinctReadsLinksNotCollapsed() {
        Artifact first = SqlConfigTableArtifactFactoryTest.property("db.query.resources.one",
                "SELECT id FROM CMS_RESOURCES", "src/main/resources/a.properties", 1, 1);
        Artifact second = SqlConfigTableArtifactFactoryTest.property("db.query.resources.two",
                "SELECT name FROM CMS_RESOURCES", "src/main/resources/b.properties", 2, 2);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(first, second)));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsOnly(CMS_RESOURCES_ID);
        assertThat(links).extracting(Link::sourceId)
                .containsExactlyInAnyOrder(first.id(), second.id());
    }

    @Test
    void onePropertyReadingAndAnotherWritingTheSameTableProduceOneReadsAndOneWritesLink() {
        // Mixed-direction convergence AT THE LINK LAYER: two distinct properties naming the SAME table
        // via DIFFERENT verbs must each keep their own link type — not collapsed, not cross-contaminated.
        Artifact reader = SqlConfigTableArtifactFactoryTest.property("db.query.resources.reader",
                "SELECT id FROM CMS_RESOURCES", "src/main/resources/a.properties", 1, 1);
        Artifact writer = SqlConfigTableArtifactFactoryTest.property("db.audit.resources.writer",
                "UPDATE CMS_RESOURCES SET dirty = 1", "src/main/resources/b.properties", 2, 2);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(reader, writer)));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsOnly(CMS_RESOURCES_ID);
        assertThat(links).filteredOn(l -> l.sourceId().equals(reader.id())).singleElement()
                .satisfies(l -> assertThat(l.type()).isEqualTo("reads"));
        assertThat(links).filteredOn(l -> l.sourceId().equals(writer.id())).singleElement()
                .satisfies(l -> assertThat(l.type()).isEqualTo("writes"));
    }

    @Test
    void boundaryTruncatedValueEmitsZeroLinkAndExactlyOneTruncatedDiagnosticAtTheLinkLayer() {
        // 2000 mirrors feature 282's PropertiesArtifactExtractor.MAX_VALUE_LENGTH (a scrubbed value
        // never exceeds this cap); a table token abutting exactly this boundary is the FR-009 guard.
        int maxValueLength = 2_000;
        String prefix = "SELECT * FROM ";
        String table = "A".repeat(maxValueLength - prefix.length());
        String value = prefix + table;
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.truncated", value,
                "src/main/resources/opencms.properties", 9, 9);

        LinkContext context = context(List.of(property));
        List<Link> links = new SqlConfigTableLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic ->
                assertThat(diagnostic.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_VALUE_TRUNCATED));
    }

    @Test
    void perRefBandIsIndependentOfNodeBandDynamicPropertyLinkStaysHeuristic() {
        Artifact clean = SqlConfigTableArtifactFactoryTest.property("db.query.resources.clean",
                "SELECT id FROM CMS_RESOURCES", "src/main/resources/a.properties", 1, 1);
        Artifact dynamic = SqlConfigTableArtifactFactoryTest.property("db.query.resources.dynamic",
                "SELECT id FROM CMS_RESOURCES WHERE parent = ${parentId}",
                "src/main/resources/b.properties", 2, 2);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(clean, dynamic)));

        assertThat(links).hasSize(2);
        assertThat(links).filteredOn(l -> l.sourceId().equals(clean.id())).singleElement()
                .satisfies(l -> assertThat(l.confidence()).isEqualTo(Confidence.INFERRED));
        assertThat(links).filteredOn(l -> l.sourceId().equals(dynamic.id())).singleElement()
                .satisfies(l -> {
                    assertThat(l.confidence()).isEqualTo(Confidence.HEURISTIC);
                    // FR-007/AC-007: the reason text itself must note reduced precision, not merely
                    // the confidence enum value.
                    assertThat(l.reason()).containsIgnoringCase("reduced precision");
                });
    }

    @Test
    void deterministicSortOrdersByTheFullSourceTargetTupleNotSourceIdAlone() {
        // FR-011: dedupe/emission order is the FULL (sourceId, targetId) tuple. A single property
        // naming TWO tables (via a comma-join list, so both links share the SAME sourceId) must still
        // come out targetId-ordered — a sourceId-only sort would leave their relative order undefined
        // and this regression would go undetected by a sourceId-only isSorted() check.
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.multi",
                "SELECT * FROM zeta, alpha", "src/main/resources/opencms.properties", 1, 1);

        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(property)));

        assertThat(links).extracting(Link::targetId).containsExactly(
                "db.table:catalog=@missing;schema=@missing;table=u:ALPHA",
                "db.table:catalog=@missing;schema=@missing;table=u:ZETA");
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
