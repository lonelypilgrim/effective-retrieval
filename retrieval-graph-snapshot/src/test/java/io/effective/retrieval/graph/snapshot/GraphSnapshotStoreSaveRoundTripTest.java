package io.effective.retrieval.graph.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T029 (FR-013 / SC-004) — Save round-trip and wire-format
 * correctness.
 *
 * <p>Three sub-assertions:
 * <ol>
 *   <li><strong>Idempotent wire format (SC-004)</strong>: save a snapshot, load
 *       it, save it again — the two saved files are byte-identical. Pins the
 *       FR-013 idempotency claim (save→load→save → byte-identical to first save).
 *       Cross-format byte-identical verification (054→055) is pinned by T031
 *       (rolling-upgrade test).</li>
 *   <li><strong>Value-equivalence round-trip</strong>: build a 7-node/12-edge
 *       snapshot via Builder; save; load; assert value-equivalent to original
 *       via {@code usingRecursiveComparison().ignoringFields("searchableText")}
 *       (054 FR-004 drops searchableText from in-memory state).</li>
 *   <li><strong>Adjacency emission rules</strong>: verify the saved JSON has
 *       artifact iteration order = Builder insertion order; isolated artifacts
 *       omitted from adjacency maps; per-source neighbor lists in CSR insertion
 *       order.</li>
 * </ol>
 */
class GraphSnapshotStoreSaveRoundTripTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    // ===== (a) Byte-identical idempotency: save → load → save =====

    /**
     * Saves a 3-node/2-edge snapshot, loads it, saves again, and asserts the
     * two output files are byte-identical. This pins SC-004: if the adjacency
     * emission order or JSON field ordering ever drift between save passes, this
     * assertion will catch it.
     */
    @Test
    void saveLoadSaveIsByteIdentical() throws Exception {
        GraphSnapshot original = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(MigrationFixtures.artifact("java.class:A"),
                        MigrationFixtures.artifact("java.class:B"),
                        MigrationFixtures.artifact("java.class:C")),
                List.of(MigrationFixtures.link("java.class:A", "java.class:B", "calls"),
                        MigrationFixtures.link("java.class:B", "java.class:C", "calls")));

        Path firstSave = tempDir.resolve("first.json");
        new GraphSnapshotStore().save(firstSave, original);
        byte[] firstBytes = Files.readAllBytes(firstSave);

        // Load via 055 path, then save again.
        GraphSnapshot loaded = new GraphSnapshotStore().load(firstSave);
        Path secondSave = tempDir.resolve("second.json");
        new GraphSnapshotStore().save(secondSave, loaded);
        byte[] secondBytes = Files.readAllBytes(secondSave);

        assertThat(secondBytes)
                .as("save→load→save must produce byte-identical output (FR-013 / SC-004)")
                .isEqualTo(firstBytes);
    }

    // ===== (b) Value-equivalence round-trip with 7 nodes / 12 edges =====

    /**
     * Builds a 7-node/12-edge snapshot, saves it, loads it, and asserts full
     * value-equivalence (ignoring searchableText which is dropped per 054 FR-004).
     *
     * <p>Node IDs: Alpha, Beta, Gamma, Delta, Epsilon, Zeta, Eta.
     * Artifact fields (kind, module, name, qualifiedName, summary, sourceLocation,
     * fields, producer, generationId, evidence) are preserved verbatim.
     * Link fields (id, sourceId, targetId, type, confidence, reason, fields,
     * producer, generationId, evidence) are preserved verbatim.
     */
    @Test
    void saveLoadYieldsValueEquivalentSnapshot() throws Exception {
        // Build artifacts with distinct, assertable fields.
        List<Artifact> inputArtifacts = buildSevenNodeArtifacts();
        List<Link> inputLinks = buildTwelveEdgeLinks();

        GraphSnapshot built = new GraphSnapshotStore().build("gen-rt", "gen-rt", inputArtifacts, inputLinks);

        Path file = tempDir.resolve("roundtrip.json");
        new GraphSnapshotStore().save(file, built);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        // (i) Counts must match.
        assertThat(loaded.artifactCount())
                .as("artifact count must survive round-trip")
                .isEqualTo(built.artifactCount());
        assertThat(loaded.linkCount())
                .as("link count must survive round-trip (dedup applied consistently)")
                .isEqualTo(built.linkCount());

        // (ii) Artifact value-equivalence: iterate both and compare field-by-field.
        List<Artifact> builtArtifacts = iterToList(built.artifacts());
        List<Artifact> loadedArtifacts = iterToList(loaded.artifacts());
        assertThat(loadedArtifacts)
                .as("artifacts must be value-equivalent after round-trip (ignoring searchableText per 054 FR-004)")
                .usingRecursiveComparison()
                .ignoringFields("searchableText")
                .isEqualTo(builtArtifacts);

        // (iii) Link value-equivalence.
        List<Link> builtLinks = iterToList(built.linksUnboundedScan());
        List<Link> loadedLinks = iterToList(loaded.linksUnboundedScan());
        assertThat(loadedLinks)
                .as("links must be value-equivalent after round-trip")
                .usingRecursiveComparison()
                .isEqualTo(builtLinks);

        // (iv) Schema-version and generation IDs preserved.
        assertThat(loaded.schemaVersion()).isEqualTo(built.schemaVersion());
        assertThat(loaded.artifactGenerationId()).isEqualTo("gen-rt");
        assertThat(loaded.graphGenerationId()).isEqualTo("gen-rt");
    }

    // ===== (c) Adjacency emission rules =====

    /**
     * Verifies the saved JSON obeys FR-013 adjacency emission rules:
     * <ul>
     *   <li>Artifact iteration order = Builder insertion order</li>
     *   <li>Isolated artifacts (no incident edges in a direction) are OMITTED
     *       from the forwardAdjacency / reverseAdjacency JSON maps</li>
     *   <li>Per-source neighbor lists are in CSR insertion order (addLink order)</li>
     * </ul>
     *
     * <p>Fixture: 4 nodes (P, Q, R, S); P→Q, P→R (in addLink order); S is isolated.
     */
    @Test
    void adjacencyEmissionRules() throws Exception {
        // Insertion order: P, Q, R, S (S is isolated — no incident edges).
        Artifact p = artifact("node:P");
        Artifact q = artifact("node:Q");
        Artifact r = artifact("node:R");
        Artifact s = artifact("node:S"); // isolated

        // addLink order: P→Q first, P→R second → neighbor list for P must be [Q, R].
        Link pq = link("node:P", "node:Q", "calls");
        Link pr = link("node:P", "node:R", "calls");

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-adj", "gen-adj",
                List.of(p, q, r, s), List.of(pq, pr));

        Path file = tempDir.resolve("adjacency.json");
        new GraphSnapshotStore().save(file, snapshot);

        // Feature 138: the saved snapshot is gzip-framed — decompress to read its JSON structure.
        JsonNode root = readJson(file);

        // (i) Artifact iteration order = insertion order.
        JsonNode artifactsNode = root.get("artifacts");
        assertThat(artifactsNode.isArray()).isTrue();
        assertThat(artifactsNode.get(0).get("id").asText()).isEqualTo("node:P");
        assertThat(artifactsNode.get(1).get("id").asText()).isEqualTo("node:Q");
        assertThat(artifactsNode.get(2).get("id").asText()).isEqualTo("node:R");
        assertThat(artifactsNode.get(3).get("id").asText()).isEqualTo("node:S");

        // (ii) Isolated artifact S must NOT appear as a key in forwardAdjacency or reverseAdjacency.
        JsonNode fwd = root.get("forwardAdjacency");
        assertThat(fwd.has("node:S"))
                .as("forwardAdjacency must omit isolated artifact S")
                .isFalse();
        JsonNode rev = root.get("reverseAdjacency");
        assertThat(rev.has("node:S"))
                .as("reverseAdjacency must omit isolated artifact S")
                .isFalse();

        // Q and R also have no outgoing edges — must be absent from forwardAdjacency.
        assertThat(fwd.has("node:Q"))
                .as("forwardAdjacency must omit node Q (no outgoing edges)")
                .isFalse();
        assertThat(fwd.has("node:R"))
                .as("forwardAdjacency must omit node R (no outgoing edges)")
                .isFalse();

        // P appears in forwardAdjacency because it has outgoing edges.
        assertThat(fwd.has("node:P"))
                .as("forwardAdjacency must include node P (has 2 outgoing edges)")
                .isTrue();

        // (iii) Per-source neighbor list for P in insertion order: [Q, R].
        JsonNode pNeighbors = fwd.get("node:P");
        assertThat(pNeighbors.isArray()).isTrue();
        assertThat(pNeighbors).hasSize(2);
        assertThat(pNeighbors.get(0).asText()).isEqualTo("node:Q");
        assertThat(pNeighbors.get(1).asText()).isEqualTo("node:R");

        // (iv) reverseAdjacency: Q and R have P as incoming neighbor; P is absent.
        assertThat(rev.has("node:P"))
                .as("reverseAdjacency must omit P (no incoming edges)")
                .isFalse();
        assertThat(rev.has("node:Q"))
                .as("reverseAdjacency must include Q (has incoming edge from P)")
                .isTrue();
        assertThat(rev.has("node:R"))
                .as("reverseAdjacency must include R (has incoming edge from P)")
                .isTrue();
        assertThat(rev.get("node:Q").get(0).asText()).isEqualTo("node:P");
        assertThat(rev.get("node:R").get(0).asText()).isEqualTo("node:P");
    }

    /**
     * Additional: a self-loop node must appear in BOTH forward and reverse
     * adjacency with itself as the neighbor.
     */
    @Test
    void selfLoopAppearsInBothAdjacencyMaps() throws Exception {
        Artifact x = artifact("node:X");
        Link selfLoop = link("node:X", "node:X", "self.ref");

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-self", "gen-self",
                List.of(x), List.of(selfLoop));

        Path file = tempDir.resolve("self-loop.json");
        new GraphSnapshotStore().save(file, snapshot);
        // Feature 138: the saved snapshot is gzip-framed — decompress to read its JSON structure.
        JsonNode root = readJson(file);

        // X must appear in both forward and reverse adjacency pointing to itself.
        JsonNode fwd = root.get("forwardAdjacency");
        assertThat(fwd.has("node:X")).as("self-loop must appear in forwardAdjacency").isTrue();
        assertThat(fwd.get("node:X").get(0).asText()).isEqualTo("node:X");

        JsonNode rev = root.get("reverseAdjacency");
        assertThat(rev.has("node:X")).as("self-loop must appear in reverseAdjacency").isTrue();
        assertThat(rev.get("node:X").get(0).asText()).isEqualTo("node:X");
    }

    // ===== Helpers =====

    private List<Artifact> buildSevenNodeArtifacts() {
        // IDs must be "kind:name"; use kind "java.class" so id = "java.class:Name".
        String[] names = {"Alpha", "Beta", "Gamma", "Delta", "Epsilon", "Zeta", "Eta"};
        List<Artifact> result = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            result.add(new Artifact(
                    "java.class:" + names[i],
                    "java.class",
                    "module-rt",
                    names[i],
                    "io.test." + names[i],
                    "Round-trip test artifact " + names[i],
                    "searchable text for " + names[i], // present in the JSON, dropped after load
                    "src/main/java/io/test/" + names[i] + ".java",
                    Map.of("index", i),
                    "rt-producer",
                    "gen-rt",
                    List.of(new Evidence("rt-producer",
                            "src/main/java/io/test/" + names[i] + ".java",
                            i + 1, i + 10, "class " + names[i], "synthetic", Confidence.EXACT))));
        }
        return result;
    }

    private List<Link> buildTwelveEdgeLinks() {
        // 7 nodes → 12 edges forming a connected structure with some back-edges.
        // IDs match "java.class:Name" pattern used in buildSevenNodeArtifacts().
        String[][] edges = {
            {"Alpha","Beta","calls"}, {"Alpha","Gamma","calls"},
            {"Beta","Delta","calls"}, {"Beta","Epsilon","calls"},
            {"Gamma","Delta","calls"}, {"Gamma","Zeta","calls"},
            {"Delta","Eta","calls"},  {"Epsilon","Eta","calls"},
            {"Zeta","Eta","calls"},   {"Eta","Alpha","calls"}, // back-edge
            {"Alpha","Delta","calls"}, {"Beta","Zeta","calls"}
        };
        List<Link> result = new ArrayList<>();
        for (String[] e : edges) {
            result.add(link("java.class:" + e[0], "java.class:" + e[1], e[2]));
        }
        return result;
    }

    private static Artifact artifact(String id) {
        return MigrationFixtures.artifact(id);
    }

    private static Link link(String src, String tgt, String type) {
        return MigrationFixtures.link(src, tgt, type);
    }

    private static <T> List<T> iterToList(Iterable<T> iterable) {
        List<T> result = new ArrayList<>();
        Iterator<T> it = iterable.iterator();
        while (it.hasNext()) {
            result.add(it.next());
        }
        return result;
    }

    /** Feature 138: the saved snapshot is gzip-framed; decompress to read its JSON structure. */
    private static JsonNode readJson(Path file) throws Exception {
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(Files.newInputStream(file))) {
            return MAPPER.readTree(gz);
        }
    }
}
