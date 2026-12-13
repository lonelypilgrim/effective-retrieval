package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.plugin.mybatis.ClassImplementsStatementLinkExtractor;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 C4 — {@code class.implements_statement} emitted by the mybatis
 * plugin against the synthetic chain fixture.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClassImplementsStatementContractTest {

    private Path projectRoot;
    private ChainFixtureLoader.Loaded loaded;

    @BeforeAll
    void indexFixture() throws IOException {
        projectRoot = Files.createTempDirectory("060-chain-c4-");
        loaded = ChainFixtureLoader.loadInto(projectRoot);
    }

    @AfterAll
    void cleanup() throws IOException {
        if (projectRoot == null) return;
        Files.walkFileTree(projectRoot, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Test
    void emitsExactlyOneClassImplementsStatementLinkPerStatementOnTheChainFixture() {
        List<Link> classImplementsStatementLinks = chainLinks().stream()
                .filter(l -> "class.implements_statement".equals(l.type()))
                .toList();

        // Two MyBatis statements (getDocuments + markRead) → two links from
        // java.class:DocumentDao.
        assertThat(classImplementsStatementLinks).hasSize(2);
        assertThat(classImplementsStatementLinks)
                .extracting(Link::sourceId, Link::confidence, Link::producer)
                .containsOnly(
                        tuple(loaded.constants().javaClassDocumentDao(), Confidence.EXACT, "mybatis"));
        assertThat(classImplementsStatementLinks)
                .extracting(Link::targetId)
                .containsExactlyInAnyOrder(loaded.constants().stmtGetDocuments(),
                        loaded.constants().stmtMarkRead());
    }

    @Test
    void linksCarryEvidenceFromTheMapperXml() {
        Link sample = chainLinks().stream()
                .filter(l -> "class.implements_statement".equals(l.type()))
                .findFirst().orElseThrow();
        assertThat(sample.evidence()).hasSize(1);
        assertThat(sample.evidence().get(0).sourcePath()).endsWith("DocumentMapper.xml");
        assertThat(sample.evidence().get(0).producer()).isEqualTo("mybatis");
        assertThat(sample.evidence().get(0).lineStart()).isPositive();
    }

    /**
     * Round 2 F1 (post-impl test-quality review): pin case-sensitive namespace
     * matching. A regression that lower-cased the lookup key would still pass
     * the happy-path assertions above (the chain fixture uses mixed-case
     * "com.example.chain.DocumentDao" for both the mapper namespace AND the
     * java.class FQN). This scenario uses a mini in-process fixture where the
     * mapper namespace differs only in case from the java.class FQN: no link
     * should be emitted, and {@code mybatis.class_unresolved} fires.
     */
    @Test
    void mapperNamespaceCaseMismatchedAgainstJavaClassFqnEmitsZeroLinksAndUnresolvedDiagnostic() {
        Artifact javaClass = new Artifact(
                "java.class:com.example.chain.DocumentDao",
                "java.class", "com.example.chain",
                "DocumentDao", "com.example.chain.DocumentDao",
                "Java class DocumentDao", "DocumentDao",
                "src/main/java/com/example/chain/DocumentDao.java",
                java.util.Map.of(), "java-source", "g1",
                java.util.List.of(new Evidence("java-source",
                        "src/main/java/com/example/chain/DocumentDao.java", 1, 1, "",
                        "java-source fixture", Confidence.EXACT)));
        // Same FQN with a different case in the namespace — Java FQNs are
        // case-sensitive, so the linker MUST treat this as unresolved.
        Artifact statement = new Artifact(
                "mybatis.statement:com.example.chain.documentdao.getDocuments",
                "mybatis.statement", "root", "getDocuments",
                "com.example.chain.documentdao.getDocuments",
                "mybatis statement getDocuments", "getDocuments",
                "src/main/resources/mappers/DocumentMapper.xml",
                java.util.Map.of("namespace", "com.example.chain.documentdao"),
                "mybatis", "g1",
                java.util.List.of(new Evidence("mybatis",
                        "src/main/resources/mappers/DocumentMapper.xml", 4, 4, "",
                        "mybatis fixture", Confidence.EXACT)));

        ProjectProfile profile = new ProjectProfile("test-profile",
                java.nio.file.Path.of("."), java.util.List.of(), java.util.List.of(),
                java.util.Map.of(), java.util.List.of(), java.util.Map.of(), "default");
        LinkContext ctx = new LinkContext(profile, id -> null,
                java.util.List.of(javaClass, statement), null);
        java.util.List<Diagnostic> sink = new java.util.ArrayList<>();
        java.util.List<Link> links = new ClassImplementsStatementLinkExtractor().extract(ctx, sink::add);

        assertThat(links)
                .as("Java FQNs are case-sensitive; mismatched case MUST NOT emit a link")
                .isEmpty();
        assertThat(sink)
                .extracting(Diagnostic::code)
                .containsExactly("mybatis.class_unresolved");
    }

    private List<Link> chainLinks() {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(
                IndexingCoordinator.graphSnapshotPath(projectRoot));
        List<Link> all = new ArrayList<>();
        // GraphSnapshot exposes links via linksFrom — iterate via the artifact
        // set and accumulate outgoing links per source.
        StreamSupport.stream(snapshot.artifacts().spliterator(), false).forEach(a -> {
            for (Link link : snapshot.linksFrom(a.id())) {
                all.add(link);
            }
        });
        return all;
    }
}
