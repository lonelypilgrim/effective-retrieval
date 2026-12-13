package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.AUDIT_LOG;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.DELTA;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.INVOICE;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.LEGACY;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.LINE;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.ORDER;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.SHIPMENT;
import static io.effective.retrieval.plugin.sql.SqlScriptFixtures.STOCK;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 509 (FR-004, FR-008): the script links come from the materialised {@code tableRefs} alone. The
 * fixture is extracted, its directory deleted, and only then is the link pass run, so a re-parse would
 * find nothing.
 */
class SqlScriptLinkFactoryTest {

    private static final String V2 = "sql.script:db/V2__orders.sql";
    private static final String V3 = "sql.script:db/V3__stock.sql";
    private static final String V6 = "sql.script:db/V6__same_file.sql";

    @TempDir
    Path work;

    @Test
    void referencesResolveOnlyToIndexedTablesByExactId() throws IOException {
        List<Link> links = scriptLinks(materialised());

        assertThat(links).filteredOn(l -> l.sourceId().equals(V2)).extracting(Link::targetId)
                .containsExactly(ORDER, LINE, STOCK, DELTA, AUDIT_LOG);
        // ACME_LEGACY is declared nowhere; the unqualified ACME_INVOICE is not PUBLIC.ACME_INVOICE.
        assertThat(links).extracting(Link::targetId).doesNotContain(LEGACY, INVOICE);
        assertThat(links).filteredOn(l -> l.sourceId().equals(V2)).extracting(Link::type)
                .containsOnly("script.references_table");
    }

    @Test
    void aReferenceLinkCarriesItsVerbsCountAndStatementRanges() throws IOException {
        Link order = only(scriptLinks(materialised()), V2, ORDER);

        assertThat(order.id()).isEqualTo(V2 + ":script.references_table:" + ORDER);
        assertThat(order.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(order.reason()).isEqualTo("SQL script references table");
        assertThat(order.producer()).isEqualTo("sql-schema");
        assertThat(order.fields()).isEqualTo(Map.of("verbs", List.of("alter_table", "create_index"),
                "statementCount", 4));
        assertThat(order.evidence()).containsExactly(
                evidence("db/V2__orders.sql", 1, 1, Confidence.EXACT),
                evidence("db/V2__orders.sql", 2, 3, Confidence.EXACT),
                evidence("db/V2__orders.sql", 5, 5, Confidence.EXACT),
                evidence("db/V2__orders.sql", 11, 11, Confidence.EXACT));
    }

    @Test
    void anUnterminatedStatementMakesTheLinkInferred() throws IOException {
        List<Link> links = scriptLinks(materialised());

        assertThat(only(links, V3, STOCK).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(only(links, V3, STOCK).evidence()).extracting(Evidence::confidence).containsOnly(Confidence.INFERRED);
        assertThat(only(links, V3, DELTA).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void aCreatedTableGetsOnlyACreatesLinkAndTheEvidenceIsBoundedAtEight() throws IOException {
        List<Link> links = scriptLinks(materialised());

        Link shipment = only(links, V6, SHIPMENT);
        assertThat(shipment.type()).isEqualTo("script.creates_table");
        assertThat(shipment.id()).isEqualTo(V6 + ":script.creates_table:" + SHIPMENT);
        assertThat(shipment.reason()).isEqualTo("SQL script creates table");
        assertThat(shipment.fields()).isEqualTo(Map.of("verbs", List.of("create_table", "create_index"),
                "statementCount", 2));
        assertThat(links).filteredOn(l -> l.sourceId().equals(V6) && l.targetId().equals(SHIPMENT)).hasSize(1);
        Link order = only(links, V6, ORDER);
        assertThat(order.fields().get("statementCount")).isEqualTo(10);
        assertThat(order.evidence()).hasSize(8);
        assertThat(order.evidence().get(7).lineStart()).isEqualTo(10);
    }

    @Test
    void theLinkOrderIsScriptIdThenTableRefOrderAndRepeatable() throws IOException {
        List<Artifact> artifacts = materialised();

        List<Link> first = scriptLinks(artifacts);
        List<Link> second = scriptLinks(artifacts);

        assertThat(first).extracting(Link::sourceId).isSortedAccordingTo(Comparator.naturalOrder());
        assertThat(second).isEqualTo(first);
    }

    @Test
    void withoutAnyDbTableArtifactOnlyCreatesLinksRemain() throws IOException {
        List<Artifact> scriptsOnly = materialised().stream().filter(a -> a.kind().equals("sql.script")).toList();

        assertThat(scriptLinks(scriptsOnly)).extracting(Link::type).containsOnly("script.creates_table");
    }

    /** The fixture's artifacts, extracted and then detached from disk. */
    private List<Artifact> materialised() throws IOException {
        Path project = SqlScriptFixtures.copy("scripts", work.resolve("scripts"));
        List<Artifact> artifacts = new SqlSchemaExtractor().extract(project, SqlSchemaConfig.DEFAULT);
        try (Stream<Path> walk = Files.walk(project)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        assertThat(project).doesNotExist();
        return artifacts;
    }

    private static List<Link> scriptLinks(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("gone"), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "test");
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        new SqlSchemaRetrievalPlugin().linkExtractors().forEach(e -> links.addAll(e.extract(context)));
        return links.stream().filter(l -> l.type().startsWith("script.")).toList();
    }

    private static Link only(List<Link> links, String source, String target) {
        List<Link> matching = links.stream()
                .filter(l -> l.sourceId().equals(source) && l.targetId().equals(target)).toList();
        assertThat(matching).hasSize(1);
        return matching.get(0);
    }

    private static Evidence evidence(String path, int start, int end, Confidence confidence) {
        return new Evidence("sql-schema", path, start, end, "SQL script statement", "SQL script statement",
                confidence, EvidencePrecision.EXACT_RANGE);
    }
}
