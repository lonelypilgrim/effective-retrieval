package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-005a) — {@code class.implements_statement} evidence never bounds the
 * {@code <mapper namespace="...">} declaration it cites: the line it records is BORROWED from the
 * statement element, so it is a nearest line the mapper declaration extends beyond. Per
 * {@code site-classification.md} the site declares {@code PARTIAL_LINE}.
 *
 * <p>The extractor also carries a {@code FILE_LEVEL} branch for a statement with no evidence at all.
 * That branch is <strong>structurally unreachable</strong>: {@link Artifact} rejects an empty
 * evidence list in its compact constructor, so no {@code mybatis.statement} can reach the extractor
 * without evidence. {@link #theFileLevelBranchIsUnreachableBecauseArtifactsRequireEvidence()} pins
 * that, so the day the guard is relaxed this test fails and the branch gets real coverage.
 */
class ClassImplementsStatementLinkExtractorPrecisionTest {

    private static final String NAMESPACE = "com.example.orders.OrderMapper";
    private static final String MAPPER_XML = "src/main/resources/OrderMapper.xml";

    @Test
    void borrowedStatementLineIsDeclaredPartialLineNotAnExactSpan() {
        Evidence evidence = onlyEvidence(statement(List.of(new Evidence("mybatis", MAPPER_XML, 17, 25,
                "<select id=\"selectOrder\">", "MyBatis select statement", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE))));

        // The statement's own (17, 25) EXACT_RANGE is narrowed to (17, 17) for a DIFFERENT fact.
        assertThat(evidence.lineStart()).isEqualTo(17);
        assertThat(evidence.lineEnd()).isEqualTo(17);
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.FILE_LEVEL);
    }

    @Test
    void aBorrowedLineOfOneIsStillPartialLineNotAnExactSpan() {
        // The (1, 1) shape alone proves nothing: this one is a borrowed real line, and the site says
        // PARTIAL_LINE for it just as it does for line 17. Only the member distinguishes regimes.
        Evidence evidence = onlyEvidence(statement(List.of(new Evidence("mybatis", MAPPER_XML, 1, 1, "",
                "MyBatis select statement", Confidence.EXACT, EvidencePrecision.EXACT_LINE))));

        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
    }

    @Test
    void theFileLevelBranchIsUnreachableBecauseArtifactsRequireEvidence() {
        // Feature 338: the extractor's FILE_LEVEL construction is guarded on an empty evidence list.
        // Artifact forbids exactly that, so the guard can never open through the public surface.
        assertThatThrownBy(() -> statement(List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence is required");
    }

    private static Evidence onlyEvidence(Artifact statement) {
        Artifact mapperInterface = new Artifact(ArtifactIds.javaInterface(NAMESPACE), "java.interface",
                "root", "OrderMapper", NAMESPACE, "Mapper interface", NAMESPACE,
                "src/main/java/com/example/orders/OrderMapper.java", Map.of(), "java-source",
                "artifacts-1", List.of(new Evidence("java-source",
                        "src/main/java/com/example/orders/OrderMapper.java", 3, 9, "",
                        "Mapper interface declaration", Confidence.EXACT,
                        EvidencePrecision.EXACT_RANGE)));
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new ClassImplementsStatementLinkExtractor()
                .extract(linkContext(List.of(mapperInterface, statement)), diagnostics::add);
        assertThat(diagnostics).isEmpty();
        assertThat(links).hasSize(1);
        assertThat(links.get(0).type()).isEqualTo(ClassImplementsStatementLinkExtractor.LINK_TYPE);
        assertThat(links.get(0).evidence()).hasSize(1);
        return links.get(0).evidence().get(0);
    }

    private static Artifact statement(List<Evidence> evidence) {
        return new Artifact("mybatis.statement:" + NAMESPACE + ".selectOrder", "mybatis.statement",
                "root", "selectOrder", NAMESPACE + ".selectOrder", "Select order",
                "SELECT * FROM ORDERS", MAPPER_XML,
                Map.of("namespace", NAMESPACE, "sql", "SELECT * FROM ORDERS"), "mybatis",
                "artifacts-1", evidence);
    }

    private static LinkContext linkContext(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup was not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
