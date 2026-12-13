package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GraphFactVerifierTest {

    @Test
    void verifiesArtifactIdentityGenerationConfidenceProducerAndEvidence() {
        GraphSnapshot snapshot = snapshot(
                artifact("java.class:com.acme.OrderService", "java.class", "OrderService",
                        "java-source", "artifacts-1",
                        evidence("java-source", "src/main/java/com/acme/OrderService.java", 4, 8,
                                Confidence.EXACT)),
                List.of());

        GraphFactVerifier.of(snapshot).assertArtifact("service class",
                GraphFactVerifier.artifact("java.class:com.acme.OrderService")
                        .kind("java.class")
                        .producer("java-source")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 4, 8));
    }

    @Test
    void reportsSpecificArtifactMismatchLabels() {
        GraphSnapshot snapshot = snapshot(
                artifact("java.class:com.acme.OrderService", "java.class", "OrderService",
                        "java-source", "artifacts-1",
                        evidence("java-source", "src/main/java/com/acme/OrderService.java", 4, 8,
                                Confidence.EXACT)),
                List.of());

        assertThatThrownBy(() -> GraphFactVerifier.of(snapshot).assertArtifact("service class",
                GraphFactVerifier.artifact("java.class:com.acme.OrderService")
                        .kind("java.class")
                        .producer("spring-beans")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 4, 8)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("service class")
                .hasMessageContaining("producer")
                .hasMessageContaining("spring-beans")
                .hasMessageContaining("java-source");
    }

    @Test
    void verifiesLinkIdentityGenerationConfidenceProducerAndEvidence() {
        Artifact source = artifact("spring.bean:workspaceAction", "spring.bean", "workspaceAction",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 7, 9,
                        Confidence.EXACT));
        Artifact target = artifact("spring.bean:documentService", "spring.bean", "documentService",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 11, 13,
                        Confidence.EXACT));
        Link link = link("spring.bean:workspaceAction:injects:spring.bean:documentService:L8",
                source.id(), target.id(), "injects", "spring-beans", "graph-1", Confidence.EXACT,
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 8, 8,
                        Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(source, target, List.of(link));

        GraphFactVerifier.of(snapshot).assertLink("workspace injects service",
                GraphFactVerifier.link(source.id(), target.id(), "injects")
                        .producer("spring-beans")
                        .generationId("graph-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/resources/applicationContext-services.xml", 8, 8));
    }

    @Test
    void verifiesExactNegativeArtifactsAndLinks() {
        Artifact source = artifact("spring.bean:workspaceAction", "spring.bean", "workspaceAction",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 7, 9,
                        Confidence.EXACT));
        Artifact target = artifact("spring.bean:documentService", "spring.bean", "documentService",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 11, 13,
                        Confidence.EXACT));
        Link link = link("spring.bean:workspaceAction:injects:spring.bean:documentService:L8",
                source.id(), target.id(), "injects", "spring-beans", "graph-1", Confidence.EXACT,
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 8, 8,
                        Confidence.EXACT));
        GraphFactVerifier verifier = GraphFactVerifier.of(snapshot(source, target, List.of(link)));

        verifier.assertNoArtifact("missing sibling property", "config.property:app.timeout");
        verifier.assertNoLink("reverse injection must not materialize",
                target.id(), source.id(), "injects");

        assertThatThrownBy(() -> verifier.assertNoLink("existing injection forbidden",
                source.id(), target.id(), "injects"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("existing injection forbidden")
                .hasMessageContaining("must be absent");
    }

    @Test
    void detectsEvidenceGenerationAndConfidenceMismatches() {
        GraphSnapshot snapshot = snapshot(
                artifact("config.property:app.timeout.seconds", "config.property", "app.timeout.seconds",
                        "properties", "artifacts-1",
                        evidence("properties", "src/main/resources/application.properties", 2, 2,
                                Confidence.EXACT)),
                List.of());

        assertThatThrownBy(() -> GraphFactVerifier.of(snapshot).assertArtifact("timeout property",
                GraphFactVerifier.artifact("config.property:app.timeout.seconds")
                        .kind("config.property")
                        .producer("properties")
                        .generationId("artifacts-2")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/application.properties", 3, 3)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("timeout property")
                .hasMessageContaining("generationId")
                .hasMessageContaining("confidence")
                .hasMessageContaining("lineStart");
    }

    @Test
    void reportsSpecificLinkMismatchLabels() {
        Artifact source = artifact("spring.bean:workspaceAction", "spring.bean", "workspaceAction",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 7, 9,
                        Confidence.EXACT));
        Artifact target = artifact("spring.bean:documentService", "spring.bean", "documentService",
                "spring-beans", "artifacts-1",
                evidence("spring-beans", "src/main/resources/applicationContext-services.xml", 11, 13,
                        Confidence.EXACT));
        Link link = link("spring.bean:workspaceAction:injects:spring.bean:documentService:L8",
                source.id(), target.id(), "injects", "spring.xml", "graph-1", Confidence.EXACT,
                evidence("spring.xml", "src/main/resources/applicationContext-services.xml", 8, 8,
                        Confidence.EXACT));
        GraphFactVerifier verifier = GraphFactVerifier.of(snapshot(source, target, List.of(link)));

        assertThatThrownBy(() -> verifier.assertLink("workspace injects service",
                GraphFactVerifier.link(source.id(), target.id(), "injects")
                        .producer("spring-beans")
                        .generationId("graph-2")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/applicationContext-services.xml", 9, 9)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("workspace injects service")
                .hasMessageContaining("producer")
                .hasMessageContaining("generationId")
                .hasMessageContaining("confidence")
                .hasMessageContaining("evidence expected");
    }

    @Test
    void acceptsAnyEvidenceRecordMatchingTheExpectedPathLineAndConfidence() {
        Artifact source = artifact("db.table:catalog=@missing;schema=@missing;table=u:DOCUMENT",
                "db.table", "DOCUMENT", "sql-schema", "artifacts-1",
                evidence("sql-schema", "src/main/resources/mappers/DocumentMapper.xml", 5, 5,
                        Confidence.INFERRED));
        Artifact target = artifact("mybatis.statement:com.example.chain.DocumentDao.getDocuments",
                "mybatis.statement", "getDocuments", "mybatis", "artifacts-1",
                evidence("mybatis", "src/main/resources/mappers/DocumentMapper.xml", 5, 7,
                        Confidence.EXACT));
        Link link = new Link("table.read_by", source.id(), target.id(), "table.read_by",
                Confidence.INFERRED, "reverse table read", Map.of(), "sql-schema", "graph-1", List.of(
                        evidence("sql-schema", "src/main/resources/mappers/DocumentMapper.xml", 4, 4,
                                Confidence.HEURISTIC),
                        evidence("sql-schema", "src/main/resources/mappers/DocumentMapper.xml", 5, 5,
                                Confidence.INFERRED)));

        GraphFactVerifier.of(snapshot(source, target, List.of(link))).assertLink("table read reverse evidence",
                GraphFactVerifier.link(source.id(), target.id(), "table.read_by")
                        .producer("sql-schema")
                        .generationId("graph-1")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/mappers/DocumentMapper.xml", 5, 5));
    }

    @Test
    void supportsFileOnlyEvidenceWithoutInventingLines() {
        GraphSnapshot snapshot = snapshot(
                artifact("java.class:com.acme.Generated", "java.class", "Generated",
                        "java-source", "artifacts-1",
                        evidence("java-source", "target/generated/Generated.java", null, null,
                                Confidence.HEURISTIC)),
                List.of());

        GraphFactVerifier.of(snapshot).assertArtifact("file-only generated class",
                GraphFactVerifier.artifact("java.class:com.acme.Generated")
                        .kind("java.class")
                        .producer("java-source")
                        .generationId("artifacts-1")
                        .confidence(Confidence.HEURISTIC)
                        .evidencePathOnly("target/generated/Generated.java"));
    }

    @Test
    void rejectsDuplicateMatchingLinksBeforeAcceptingAPositiveAssertion() {
        Artifact source = artifact("mybatis.statement:Mapper.find", "mybatis.statement", "find",
                "mybatis", "artifacts-1",
                evidence("mybatis", "src/main/resources/Mapper.xml", 4, 6, Confidence.EXACT));
        Artifact target = artifact("db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table", "ORDERS", "mybatis", "artifacts-1",
                evidence("mybatis", "src/main/resources/Mapper.xml", 5, 5, Confidence.INFERRED));
        Link first = link("l1", source.id(), target.id(), "reads", "mybatis", "graph-1", Confidence.INFERRED,
                evidence("mybatis", "src/main/resources/Mapper.xml", 5, 5, Confidence.INFERRED));
        Link second = link("l2", source.id(), target.id(), "reads", "mybatis", "graph-1", Confidence.INFERRED,
                evidence("mybatis", "src/main/resources/Mapper.xml", 5, 5, Confidence.INFERRED));
        GraphSnapshot snapshot = snapshot(List.of(source, target), List.of(first, second));

        assertThatThrownBy(() -> GraphFactVerifier.of(snapshot).assertLink("statement reads table",
                GraphFactVerifier.link(source.id(), target.id(), "reads")
                        .producer("mybatis")
                        .generationId("graph-1")
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/resources/Mapper.xml", 5, 5)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("statement reads table")
                .hasMessageContaining("duplicate");
    }

    private static GraphSnapshot snapshot(Artifact artifact, List<Link> links) {
        return snapshot(List.of(artifact), links);
    }

    private static GraphSnapshot snapshot(Artifact first, Artifact second, List<Link> links) {
        return snapshot(List.of(first, second), links);
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new SimpleGraphSnapshot(artifacts, links);
    }

    private static Artifact artifact(String id, String kind, String name, String producer,
            String generationId, Evidence evidence) {
        return new Artifact(id, kind, "root", name, name, "summary", name,
                evidence.sourcePath(), Map.of(), producer, generationId, List.of(evidence));
    }

    private static Link link(String id, String sourceId, String targetId, String type,
            String producer, String generationId, Confidence confidence, Evidence evidence) {
        return new Link(id, sourceId, targetId, type, confidence, "test link",
                Map.of(), producer, generationId, List.of(evidence));
    }

    private static Evidence evidence(String producer, String path, Integer start, Integer end,
            Confidence confidence) {
        return new Evidence(producer, path, start, end, "", "test evidence", confidence);
    }

    private static final class SimpleGraphSnapshot implements GraphSnapshot {
        private final List<Artifact> artifacts;
        private final List<Link> links;

        private SimpleGraphSnapshot(List<Artifact> artifacts, List<Link> links) {
            this.artifacts = List.copyOf(artifacts);
            this.links = List.copyOf(links);
        }

        @Override public String schemaVersion() { return "graph-snapshot.v1"; }
        @Override public String artifactGenerationId() { return "artifacts-1"; }
        @Override public String graphGenerationId() { return "graph-1"; }
        @Override public long artifactCount() { return artifacts.size(); }
        @Override public long linkCount() { return links.size(); }
        @Override public Optional<Artifact> artifact(String id) {
            return artifacts.stream().filter(a -> a.id().equals(id)).findFirst();
        }
        @Override public boolean exists(String id) { return artifact(id).isPresent(); }
        @Override public Iterable<Artifact> artifacts() { return artifacts; }
        @Override public Iterable<String> neighborsOut(String id) {
            return links.stream().filter(link -> link.sourceId().equals(id)).map(Link::targetId).toList();
        }
        @Override public Iterable<String> neighborsIn(String id) {
            return links.stream().filter(link -> link.targetId().equals(id)).map(Link::sourceId).toList();
        }
        @Override public Iterable<Link> linksFrom(String id) {
            return links.stream().filter(link -> link.sourceId().equals(id)).toList();
        }
        @Override public Iterable<Link> linksTo(String id) {
            return links.stream().filter(link -> link.targetId().equals(id)).toList();
        }
        @Override public Iterable<Link> linksUnboundedScan() { return links; }
    }
}
