package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import io.effective.retrieval.core.runtime.service.RetrievalService.GroupBy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 329 — the committed PRE-CHANGE {@code queryGraph} envelope goldens under
 * {@code src/test/resources/golden329/}, captured ONCE from the UNCHANGED pre-extraction
 * implementation via {@code -Der329.regenGoldens=<dir>} and rendered through {@link Canonical329}.
 *
 * <h2>Why this corpus had to be built</h2>
 *
 * No committed corpus covers this surface: {@code golden196/} is search, {@code golden197/} is
 * flow + impact + trace, {@code golden326/} is traverse, {@code golden328/} is stored-index load.
 * Only two module-local test files name {@code queryGraph}, and both test the lexical-exclusion lens
 * rather than the arms.
 *
 * <p><b>Golden regeneration is FORBIDDEN for the life of feature 329.</b> A mismatch means the
 * extraction changed behaviour — never that the golden is stale.
 *
 * <h2>Nine cells; arm 1 is deliberately not one of them</h2>
 *
 * The body has ten arms, but arm 1 (null-request defaults) is input normalization that then falls
 * through into a later arm — it produces no terminal envelope of its own, so a cell for it would
 * duplicate whichever arm it lands in.
 *
 * <p>Unlike feature 328's {@code RetrievalStatus} corpus, no two cells here collide:
 * {@code GraphQueryResult} carries node lists and buckets, so the aggregation and node-set successes
 * differ structurally, and arms 2 and 7 differ by message even though both report
 * {@code NOT_INDEXED}.
 */
class QueryGraphEnvelopeByteIdentityTest {

    private static final String GOLDEN_DIR = "/golden329/";

    private static final String[] CELL_IDS = {
        "qg-not-indexed",
        "qg-invalid-from",
        "qg-undeclared-edge",
        "qg-unknown-kind",
        "qg-snapshot-missing",
        "qg-artifact-not-found",
        "qg-aggregation",
        "qg-nodeset",
        "qg-clamped",
    };

    @TempDir
    Path parent;

    private static GraphQueryRequest request(String from, Set<String> edgeTypes, Map<String, String> where,
            GroupBy groupBy, int maxDepth, int limit, int budget) {
        return new GraphQueryRequest(from, edgeTypes, Direction.OUTGOING, maxDepth, where, groupBy,
                limit, budget);
    }

    private Map<String, String> renderAll() throws IOException {
        Map<String, String> rendered = new LinkedHashMap<>();

        // --- arm 2: unwired (bare facade default) -----------------------------------------------
        rendered.put("qg-not-indexed", Canonical329.result(new RetrievalService().queryGraph(
                request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null, 3, 50, 10_000))));

        // --- arm 3: blank from, no groupBy ------------------------------------------------------
        rendered.put("qg-invalid-from", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "invalid-from")
                        .queryGraph(request("   ", Set.of(), Map.of(), null, 3, 50, 10_000))));

        // --- arm 4: edge type not declared by the registry --------------------------------------
        rendered.put("qg-undeclared-edge", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "undeclared-edge")
                        .withEdgeTypeRegistry(QueryGraphGolden329Fixture.registryDeclaring("declares"))
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of("calls"), Map.of(),
                                null, 3, 50, 10_000))));

        // --- arm 5: where.kind outside the declared vocabulary ----------------------------------
        rendered.put("qg-unknown-kind", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "unknown-kind")
                        .withDeclaredArtifactKinds(Set.of("config.property"))
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(),
                                Map.of("kind", "java.class"), null, 3, 50, 10_000))));

        // --- arm 7: snapshot gone AFTER the manifest/lucene exist -------------------------------
        rendered.put("qg-snapshot-missing", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraphWithoutSnapshot(parent, "snapshot-missing")
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null,
                                3, 50, 10_000))));

        // --- arm 8: selector absent from the snapshot -------------------------------------------
        rendered.put("qg-artifact-not-found", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "artifact-not-found")
                        .queryGraph(request(QueryGraphGolden329Fixture.ABSENT, Set.of(), Map.of(), null,
                                3, 50, 10_000))));

        // --- arm 9: aggregation (buckets populated, nodes empty) --------------------------------
        rendered.put("qg-aggregation", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "aggregation")
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(),
                                GroupBy.KIND, 3, 50, 10_000))));

        // --- arm 10: node set (nodes populated, buckets empty) ----------------------------------
        rendered.put("qg-nodeset", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "nodeset")
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null,
                                3, 50, 10_000))));

        // --- arm 6 as a modifier on arm 10: over-ceiling depth, clamped -------------------------
        // This is also the ONLY cell that carries a generation id, because it is the only success
        // cell that emits a diagnostic (see Canonical329's javadoc).
        rendered.put("qg-clamped", Canonical329.result(
                QueryGraphGolden329Fixture.smallGraph(parent, "clamped")
                        .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null,
                                99, 50, 10_000))));

        return rendered;
    }

    @Test
    void everyQueryGraphEnvelopeMatchesTheCommittedPreChangeGolden() throws IOException {
        Map<String, String> rendered = renderAll();

        assertThat(rendered)
                .as("the nine documented cell ids — a dropped cell is a silent loss of coverage")
                .containsOnlyKeys(CELL_IDS);

        String regenDir = System.getProperty("er329.regenGoldens");
        for (Map.Entry<String, String> entry : rendered.entrySet()) {
            byte[] actual = entry.getValue().getBytes(StandardCharsets.UTF_8);
            if (regenDir != null && !regenDir.isBlank()) {
                Path target = Path.of(regenDir).resolve(entry.getKey() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, actual);
                continue;
            }
            assertThat(actual)
                    .as("queryGraph envelope bytes for cell %s vs the committed pre-change golden",
                            entry.getKey())
                    .isEqualTo(golden(entry.getKey()));
        }
        assertThat(regenDir)
                .as("golden regeneration mode must never run in the suite")
                .isNull();
    }

    /**
     * The check that proves {@link Canonical329} is relationship-preserving rather than literal, and
     * that the corpus actually exercises the rule.
     *
     * <p>Two independently indexed roots carry different minted generation ids. If the serializer
     * rendered them literally, these two byte arrays could not match — and neither could a capture
     * taken today against a golden captured yesterday.
     *
     * <p>The precondition matters as much as the assertion: built on the literal
     * {@code "generation-1"} the neighbouring tests use, nothing would match the minted pattern, both
     * renders would be trivially equal, and this test would pass against a purely literal serializer.
     */
    @Test
    void twoIndependentCapturesOfTheClampedArmRenderIdenticalBytes() throws IOException {
        RetrievalService first = QueryGraphGolden329Fixture.smallGraph(parent, "dual-a");
        RetrievalService second = QueryGraphGolden329Fixture.smallGraph(parent, "dual-b");
        GraphQueryRequest over = request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null,
                99, 50, 10_000);

        GraphQueryResult a = first.queryGraph(over);
        GraphQueryResult b = second.queryGraph(over);

        String idA = a.diagnostics().get(0).generationId();
        String idB = b.diagnostics().get(0).generationId();
        assertThat(idA)
                .as("precondition: the fixture must mint a UUID-SHAPED generation, or the minted-id "
                        + "rule is never exercised and this test passes against a literal serializer")
                .matches("generation-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                .as("precondition: the two roots must carry DIFFERENT ids, or the comparison is vacuous")
                .isNotEqualTo(idB);

        assertThat(Canonical329.result(a))
                .as("the clamped arm renders identically across independent captures — the id is "
                        + "symbolized wherever it appears")
                .isEqualTo(Canonical329.result(b));
    }

    /**
     * Pins the fact {@link Canonical329}'s design turns on: a clean success carries no generation id
     * at all, because {@code GraphQueryResult} has no generation field and an in-ceiling, non-empty,
     * untruncated query emits zero diagnostics.
     *
     * <p>This is why the seam's {@code status()} operation is discharged against {@code qg-clamped}
     * and not {@code qg-nodeset}. If a future change starts emitting a diagnostic on the clean path,
     * this test fails and that discharge should be revisited.
     */
    @Test
    void aCleanSuccessCarriesNoDiagnosticAndThereforeNoGenerationId() throws IOException {
        GraphQueryResult clean = QueryGraphGolden329Fixture.smallGraph(parent, "clean")
                .queryGraph(request(QueryGraphGolden329Fixture.START, Set.of(), Map.of(), null,
                        3, 50, 10_000));

        assertThat(clean.nodes()).as("the fixture must actually return nodes").isNotEmpty();
        assertThat(clean.truncated()).isFalse();
        assertThat(clean.diagnostics())
                .as("a clean success emits no diagnostics, so no generation id reaches the envelope")
                .isEmpty();
    }

    private static byte[] golden(String caseId) throws IOException {
        String resource = GOLDEN_DIR + caseId + ".golden";
        try (InputStream in = QueryGraphEnvelopeByteIdentityTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing committed golden: " + resource);
            }
            return in.readAllBytes();
        }
    }
}
