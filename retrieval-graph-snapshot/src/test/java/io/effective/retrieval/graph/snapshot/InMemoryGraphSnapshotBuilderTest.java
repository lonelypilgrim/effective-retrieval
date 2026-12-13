package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T008 (FR-009 / FR-010 / FR-011).
 *
 * <p>Unit tests for {@link InMemoryGraphSnapshot.Builder}. The test is in the
 * same package as {@link InMemoryGraphSnapshot} (package-private) to allow
 * direct access to {@code InMemoryGraphSnapshot.builder()}.
 *
 * <p>Coverage:
 * <ul>
 *   <li>(a) Determinism — same inputs produce byte-identical
 *       {@link GraphSnapshotStore#save} output</li>
 *   <li>(b) {@code Link.merge} dedup correctness — two links sharing
 *       {@code (sourceId, type, targetId)} collapse to one</li>
 *   <li>(c) Insertion-order independence of the dedup'd link multiset</li>
 *   <li>(d) Builder single-threaded contract documentation (no thread-safety assertion)</li>
 *   <li>(e) Link content correctness (FR-011, critique S2): {@code linksFrom(id)} returns
 *       links that are field-for-field equal to the {@code addLink} input</li>
 *   <li>(f) Artifact content correctness (FR-011, critique S2): {@code artifact(id)}
 *       returns artifacts that are field-for-field equal to the {@code addArtifact} input,
 *       ignoring {@code searchableText} (054 FR-004 drop)</li>
 * </ul>
 */
class InMemoryGraphSnapshotBuilderTest {

    // ===== (a) Determinism =====

    @Test
    void sameInputsProduceByteIdenticalSaveOutput(@TempDir Path tempDir) throws IOException {
        Artifact a1 = MigrationFixtures.artifact("java.class:Alpha");
        Artifact a2 = MigrationFixtures.artifact("java.class:Beta");
        Artifact a3 = MigrationFixtures.artifact("java.class:Gamma");
        Link l1 = MigrationFixtures.link("java.class:Alpha", "java.class:Beta", "calls");
        Link l2 = MigrationFixtures.link("java.class:Beta", "java.class:Gamma", "calls");

        // Build twice with identical inputs in the same order
        InMemoryGraphSnapshot snap1 = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-1")
                .graphGenerationId("gen-1")
                .addArtifact(a1).addArtifact(a2).addArtifact(a3)
                .addLink(l1).addLink(l2)
                .build();

        InMemoryGraphSnapshot snap2 = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-1")
                .graphGenerationId("gen-1")
                .addArtifact(a1).addArtifact(a2).addArtifact(a3)
                .addLink(l1).addLink(l2)
                .build();

        Path file1 = tempDir.resolve("snap1.json");
        Path file2 = tempDir.resolve("snap2.json");
        new GraphSnapshotStore().save(file1, snap1);
        new GraphSnapshotStore().save(file2, snap2);

        byte[] bytes1 = Files.readAllBytes(file1);
        byte[] bytes2 = Files.readAllBytes(file2);

        assertThat(bytes1)
                .as("Two builds from the same inputs in the same order must produce byte-identical save output")
                .isEqualTo(bytes2);
    }

    // ===== (b) Link.merge dedup correctness =====

    @Test
    void addingDuplicateLinkProducesExactlyOneDeduplicatedLink() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        // L1 and L2 share (sourceId, type, targetId) — must be deduped via Link.merge
        Link l1 = new Link("A|calls|B-v1", "java.class:A", "java.class:B", "calls",
                Confidence.HEURISTIC, "first", Map.of(), "producer-1", "gen-1",
                List.of(new Evidence("producer-1", "src/A.java", 1, 5, "A->B evidence1", "dedup-test", Confidence.HEURISTIC)));
        Link l2 = new Link("A|calls|B-v2", "java.class:A", "java.class:B", "calls",
                Confidence.EXACT, "second", Map.of(), "producer-2", "gen-2",
                List.of(new Evidence("producer-2", "src/B.java", 10, 15, "A->B evidence2", "dedup-test", Confidence.EXACT)));

        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("dedup-test")
                .graphGenerationId("dedup-test")
                .addArtifact(a).addArtifact(b)
                .addLink(l1).addLink(l2)
                .build();

        assertThat(snap.linkCount())
                .as("Two links sharing (sourceId, type, targetId) must dedup to exactly 1 link via Link.merge")
                .isEqualTo(1);

        // Verify the merged link has combined evidence from both
        List<Link> links = new ArrayList<>();
        snap.linksFrom("java.class:A").forEach(links::add);
        assertThat(links).hasSize(1);
        // Link.merge picks the higher-confidence (EXACT > HEURISTIC) and merges evidence
        Link merged = links.get(0);
        assertThat(merged.confidence()).as("Link.merge selects highest-confidence (EXACT)").isEqualTo(Confidence.EXACT);
        assertThat(merged.evidence())
                .as("Link.merge combines evidence from both links")
                .hasSize(2);
    }

    // ===== (c) Insertion-order independence of the link multiset =====

    @Test
    void linkMultisetIsOrderIndependentAfterDedup() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Artifact c = MigrationFixtures.artifact("java.class:C");
        Link ab = MigrationFixtures.link("java.class:A", "java.class:B", "calls");
        Link bc = MigrationFixtures.link("java.class:B", "java.class:C", "calls");
        Link ac = MigrationFixtures.link("java.class:A", "java.class:C", "calls");

        // Build with links in one order
        InMemoryGraphSnapshot snap1 = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("order-test")
                .graphGenerationId("order-test")
                .addArtifact(a).addArtifact(b).addArtifact(c)
                .addLink(ab).addLink(bc).addLink(ac)
                .build();

        // Build with links in a different order
        InMemoryGraphSnapshot snap2 = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("order-test")
                .graphGenerationId("order-test")
                .addArtifact(a).addArtifact(b).addArtifact(c)
                .addLink(ac).addLink(ab).addLink(bc)
                .build();

        // The dedup'd multiset (identified by id) must be the same regardless of addLink order
        Set<String> ids1 = new HashSet<>();
        snap1.linksUnboundedScan().forEach(l -> ids1.add(l.id()));

        Set<String> ids2 = new HashSet<>();
        snap2.linksUnboundedScan().forEach(l -> ids2.add(l.id()));

        assertThat(ids1)
                .as("The dedup'd link multiset (by id) must be insertion-order independent")
                .isEqualTo(ids2);

        assertThat(snap1.linkCount())
                .as("Both builds must have the same link count")
                .isEqualTo(snap2.linkCount());
    }

    // ===== (d) Builder is single-threaded (documentation) =====
    /**
     * The {@link InMemoryGraphSnapshot.Builder} is intentionally single-threaded.
     * Calling {@code addArtifact}, {@code addLink}, or {@code build} from multiple
     * threads concurrently is <strong>undefined behavior</strong> — this test does
     * NOT assert thread-safety on the Builder (that would require synchronization
     * by the caller).
     *
     * <p>Thread-safety after {@code build()} returns is a separate contract, tested
     * by {@code InMemoryGraphSnapshotConcurrentReadTest} (T027).
     *
     * <p>This test method exists solely to document the single-threaded contract
     * in the test suite and to ensure a test method covers sub-case (d) in the
     * T008 task description.
     */
    @Test
    void builderIsSingleThreaded_documentationOnly() {
        // Single-threaded usage on the calling thread — no assertions about concurrent use.
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("single-thread-doc")
                .graphGenerationId("single-thread-doc")
                .addArtifact(MigrationFixtures.artifact("java.class:OnlyNode"))
                .build();

        assertThat(snap.artifactCount()).as("Single-threaded builder builds correctly").isEqualTo(1);
        assertThat(snap.linkCount()).as("Single-threaded builder with no links has linkCount 0").isEqualTo(0);
    }

    // ===== (e) Link content correctness (FR-011, critique S2) =====

    @Test
    void linksFromReturnsLinksThatAreFieldForFieldEqualToAddLinkInput() {
        Artifact a = MigrationFixtures.artifact("java.class:A");
        Artifact b = MigrationFixtures.artifact("java.class:B");
        Artifact c = MigrationFixtures.artifact("java.class:C");

        // Build two distinct links from A with different type/confidence/evidence/producer/reason/generationId
        Evidence ev1 = new Evidence("producer-link-1", "src/Alpha.java", 10, 20,
                "A uses B", "link-content-test", Confidence.EXACT);
        Link link1 = new Link("A|uses|B", "java.class:A", "java.class:B", "uses",
                Confidence.EXACT, "explicit reference", Map.of("refType", "import"),
                "producer-link-1", "gen-content-1", List.of(ev1));

        Evidence ev2 = new Evidence("producer-link-2", "src/Beta.java", 30, 40,
                "A extends C", "link-content-test", Confidence.INFERRED);
        Link link2 = new Link("A|extends|C", "java.class:A", "java.class:C", "extends",
                Confidence.INFERRED, "type inference", Map.of("via", "analysis"),
                "producer-link-2", "gen-content-2", List.of(ev2));

        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("content-test")
                .graphGenerationId("content-test")
                .addArtifact(a).addArtifact(b).addArtifact(c)
                .addLink(link1).addLink(link2)
                .build();

        // Collect links from A
        List<Link> returned = new ArrayList<>();
        snap.linksFrom("java.class:A").forEach(returned::add);

        assertThat(returned).hasSize(2);

        // Find the returned link for link1 (by id) and assert field-for-field equality
        Link returnedLink1 = returned.stream()
                .filter(l -> l.id().equals("A|uses|B"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected link with id 'A|uses|B' not found"));
        assertThat(returnedLink1)
                .as("linksFrom('A') must return a Link field-for-field equal to the addLink input (link1)")
                .usingRecursiveComparison()
                .isEqualTo(link1);

        // Find the returned link for link2 (by id) and assert field-for-field equality
        Link returnedLink2 = returned.stream()
                .filter(l -> l.id().equals("A|extends|C"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected link with id 'A|extends|C' not found"));
        assertThat(returnedLink2)
                .as("linksFrom('A') must return a Link field-for-field equal to the addLink input (link2)")
                .usingRecursiveComparison()
                .isEqualTo(link2);
    }

    // ===== (f) Artifact content correctness (FR-011, critique S2) =====

    @Test
    void artifactReturnsArtifactFieldForFieldEqualToAddArtifactInput() {
        // Build 2 artifacts with distinct kind/module/name/qualifiedName/fields/evidence
        Evidence ev1 = new Evidence("producer-art-1", "src/com/example/Alpha.java", 1, 50,
                "class Alpha", "artifact-content-test", Confidence.EXACT);
        Artifact art1 = new Artifact(
                "java.class:com.example.Alpha",
                "java.class",
                "module-alpha",
                "Alpha",
                "com.example.Alpha",
                "The Alpha class summary",
                "alpha searchable tokens",   // searchableText — will be dropped per 054 FR-004
                "src/com/example/Alpha.java",
                Map.of("visibility", "public", "abstract", Boolean.TRUE),
                "producer-art-1",
                "gen-art-1",
                List.of(ev1));

        Evidence ev2 = new Evidence("producer-art-2", "src/com/example/Beta.java", 100, 200,
                "interface Beta", "artifact-content-test", Confidence.INFERRED);
        Artifact art2 = new Artifact(
                "java.interface:com.example.Beta",
                "java.interface",
                "module-beta",
                "Beta",
                "com.example.Beta",
                "The Beta interface summary",
                "beta searchable tokens",   // will be dropped
                "src/com/example/Beta.java",
                Map.of("visibility", "public", "methods", 5L),
                "producer-art-2",
                "gen-art-2",
                List.of(ev2));

        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("art-content-test")
                .graphGenerationId("art-content-test")
                .addArtifact(art1)
                .addArtifact(art2)
                .build();

        // Retrieve and assert field-for-field equality, ignoring searchableText (054 FR-004 drop)
        Artifact returnedArt1 = snap.artifact("java.class:com.example.Alpha")
                .orElseThrow(() -> new AssertionError("Expected art1 to be present"));
        assertThat(returnedArt1)
                .as("artifact(id) must return Artifact field-for-field equal to addArtifact input (art1), ignoring searchableText")
                .usingRecursiveComparison()
                .ignoringFields("searchableText")
                .isEqualTo(art1);

        Artifact returnedArt2 = snap.artifact("java.interface:com.example.Beta")
                .orElseThrow(() -> new AssertionError("Expected art2 to be present"));
        assertThat(returnedArt2)
                .as("artifact(id) must return Artifact field-for-field equal to addArtifact input (art2), ignoring searchableText")
                .usingRecursiveComparison()
                .ignoringFields("searchableText")
                .isEqualTo(art2);

        // Also verify searchableText is always empty (054 FR-004 drop)
        assertThat(returnedArt1.searchableText())
                .as("searchableText must be empty string post-054 FR-004 drop").isEmpty();
        assertThat(returnedArt2.searchableText())
                .as("searchableText must be empty string post-054 FR-004 drop").isEmpty();
    }

    // ===== Additional: empty snapshot builds cleanly =====

    @Test
    void emptySnapshotBuildsCleanlyWithZeroArtifactsAndLinks() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("empty")
                .graphGenerationId("empty")
                .build();

        assertThat(snap.artifactCount()).as("empty snapshot has 0 artifacts").isEqualTo(0);
        assertThat(snap.linkCount()).as("empty snapshot has 0 links").isEqualTo(0);
        assertThat(StreamSupport.stream(snap.artifacts().spliterator(), false).count())
                .as("artifacts() on empty snapshot yields 0 elements").isEqualTo(0);
        assertThat(StreamSupport.stream(snap.linksUnboundedScan().spliterator(), false).count())
                .as("linksUnboundedScan() on empty snapshot yields 0 elements").isEqualTo(0);
    }
}
