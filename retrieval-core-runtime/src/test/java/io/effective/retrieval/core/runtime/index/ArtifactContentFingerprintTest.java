package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Path;
import java.nio.file.Files;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 165 (T002): the content-fingerprint unit contract — deterministic, content-sensitive on every
 * served field, and EXCLUDING the per-document generationId. These are the invariants the incremental
 * changed-write-set diff relies on: a fingerprint flips iff served content changes, and never because
 * only the generationId differs.
 */
class ArtifactContentFingerprintTest {

    private Artifact artifact(String generationId, Map<String, Object> fields, List<Evidence> evidence) {
        return new Artifact("test.node:X", "test.node", "root", "Xname", "Xqn", "summary",
                "searchable text", "src/X.node", fields, "producer-1", generationId, evidence);
    }

    private Evidence evidence(String path, String snippet, Confidence c) {
        return new Evidence("producer-1", path, 1, 2, snippet, "reason", c);
    }

    private List<Evidence> baseEvidence() {
        return List.of(evidence("src/X.node", "snip", Confidence.EXACT));
    }

    @Test
    void identicalContentDifferentGenerationIdHasSameFingerprint() {
        String a = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(), baseEvidence()));
        String b = ArtifactContentFingerprint.of(artifact("gen-2", Map.of(), baseEvidence()));
        assertThat(a).as("generationId is EXCLUDED from the fingerprint").isEqualTo(b);
        assertThat(a).startsWith("sha256:");
    }

    @Test
    void fingerprintIsDeterministicAcrossInvocations() {
        Artifact one = artifact("gen-1", Map.of("k", "v"), baseEvidence());
        assertThat(ArtifactContentFingerprint.of(one)).isEqualTo(ArtifactContentFingerprint.of(one));
    }

    @Test
    void fieldMapOrderDoesNotChangeTheFingerprint() {
        Artifact a = artifact("gen-1", new java.util.LinkedHashMap<>(Map.of("a", "1", "b", "2")), baseEvidence());
        java.util.LinkedHashMap<String, Object> reordered = new java.util.LinkedHashMap<>();
        reordered.put("b", "2");
        reordered.put("a", "1");
        Artifact b = artifact("gen-1", reordered, baseEvidence());
        assertThat(ArtifactContentFingerprint.of(a))
                .as("fields are key-sorted so map order cannot perturb the hash")
                .isEqualTo(ArtifactContentFingerprint.of(b));
    }

    @Test
    void duplicateOccurrenceCountChangeFlipsTheFingerprint() {
        // The dedup-survivor signal lives in fields(duplicateOccurrenceCount) — the fingerprint MUST flip
        // (FR-003): this is what re-writes a survivor an unchanged file owns.
        String c10 = ArtifactContentFingerprint.of(
                artifact("gen-1", Map.of("duplicateOccurrenceCount", 10), baseEvidence()));
        String c11 = ArtifactContentFingerprint.of(
                artifact("gen-1", Map.of("duplicateOccurrenceCount", 11), baseEvidence()));
        assertThat(c10).isNotEqualTo(c11);
    }

    @Test
    void searchableTextChangeFlipsTheFingerprint() {
        Artifact base = artifact("gen-1", Map.of(), baseEvidence());
        Artifact changed = new Artifact("test.node:X", "test.node", "root", "Xname", "Xqn", "summary",
                "DIFFERENT searchable text", "src/X.node", Map.of(), "producer-1", "gen-1", baseEvidence());
        assertThat(ArtifactContentFingerprint.of(base)).isNotEqualTo(ArtifactContentFingerprint.of(changed));
    }

    @Test
    void evidenceChangeFlipsTheFingerprint() {
        String a = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(),
                List.of(evidence("src/X.node", "snipA", Confidence.EXACT))));
        String b = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(),
                List.of(evidence("src/X.node", "snipB", Confidence.EXACT))));
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void evidenceConfidenceChangeFlipsTheDerivedConfidenceAndFingerprint() {
        // The document CONFIDENCE keyword is derived from evidence — a confidence change MUST flip the hash.
        String exact = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(),
                List.of(evidence("src/X.node", "snip", Confidence.EXACT))));
        String heuristic = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(),
                List.of(evidence("src/X.node", "snip", Confidence.HEURISTIC))));
        assertThat(exact).isNotEqualTo(heuristic);
    }

    @Test
    void listFieldValuesAreCanonicalizedWithoutCollision() {
        // ["a","bc"] must not hash-collide with ["ab","c"] (length-prefixed list encoding).
        String ab = ArtifactContentFingerprint.of(
                artifact("gen-1", Map.of("refs", List.of("a", "bc")), baseEvidence()));
        String abc = ArtifactContentFingerprint.of(
                artifact("gen-1", Map.of("refs", List.of("ab", "c")), baseEvidence()));
        assertThat(ab).isNotEqualTo(abc);
    }

    @Test
    void nestedAnalysisMapOrderIsStableAndAChangedDirectionFlipsTheHash() {
        Map<String, Object> a = new java.util.LinkedHashMap<>();
        a.put("targetId", "db.table:T");
        a.put("direction", "reads");
        Map<String, Object> b = new java.util.LinkedHashMap<>();
        b.put("direction", "reads");
        b.put("targetId", "db.table:T");

        assertThat(analysisHash(a)).isEqualTo(analysisHash(b));
        b.put("direction", "writes");
        assertThat(analysisHash(a)).isNotEqualTo(analysisHash(b));
    }

    private String analysisHash(Map<String, Object> dependency) {
        return ArtifactContentFingerprint.of(artifact("gen-1",
                Map.of("analysis", Map.of("dependencies", List.of(dependency))), baseEvidence()));
    }

    @Test
    void onlyStoredPrimaryPrecisionParticipates() {
        Evidence base = evidence("src/X.node", "snip", Confidence.EXACT);
        Evidence precise = new Evidence(base.producer(), base.sourcePath(), base.lineStart(),
                base.lineEnd(), base.snippet(), base.reason(), base.confidence(), EvidencePrecision.EXACT_RANGE);
        Evidence secondary = evidence("src/Y.node", "related", Confidence.INFERRED);
        Evidence secondaryWithPrecision = new Evidence(secondary.producer(), secondary.sourcePath(),
                secondary.lineStart(), secondary.lineEnd(), secondary.snippet(), secondary.reason(),
                secondary.confidence(), EvidencePrecision.PARTIAL_LINE);

        String legacy = ArtifactContentFingerprint.of(artifact("gen-1", Map.of(), List.of(base, secondary)));

        assertThat(legacy).isEqualTo("sha256:2050dd510c89547a8a760b1604cb306930a13a1d00a0d0f4e971ec2ef43ab05e");
        assertThat(ArtifactContentFingerprint.of(artifact("gen-1", Map.of(), List.of(precise, secondary))))
                .isNotEqualTo(legacy);
        assertThat(ArtifactContentFingerprint.of(artifact("gen-1", Map.of(), List.of(base, secondaryWithPrecision))))
                .isEqualTo(legacy);
    }

    @Test
    void precisionOnlyChangeRewritesSameIdOnIncrementalRoute(@TempDir Path root) throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.normalizeSource = true;
            fixture.precision = EvidencePrecision.EXACT_LINE;
            var before = fixture.coordinator.index(root);
            var previous = fixture.search.getById(GenerationFixture.A).orElseThrow();
            Files.writeString(root.resolve(GenerationFixture.ALPHA),
                    Files.readString(root.resolve(GenerationFixture.ALPHA)) + "\n");
            fixture.precision = EvidencePrecision.PARTIAL_LINE;

            var after = fixture.coordinator.index(root);

            assertThat(after.generationId()).isNotEqualTo(before.generationId());
            assertThat(after.diagnostics()).extracting(Diagnostic::code).contains("index.incremental_reindex");
            var current = fixture.search.getById(GenerationFixture.A).orElseThrow();
            assertThat(current.id()).isEqualTo(previous.id());
            assertThat(current.summary()).isEqualTo(previous.summary());
            assertThat(current.evidence().getFirst().precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        }
    }

    @Test
    void distinctScalarFieldBoundariesDoNotCollide() {
        // name boundary: a length-prefixed scalar encoding means shifting a char across the name/qn
        // boundary changes the hash (no concatenation collision).
        Artifact a = new Artifact("test.node:X", "test.node", "root", "AB", "C", "s", "t", "src/X.node",
                Map.of(), "producer-1", "gen-1", baseEvidence());
        Artifact b = new Artifact("test.node:X", "test.node", "root", "A", "BC", "s", "t", "src/X.node",
                Map.of(), "producer-1", "gen-1", baseEvidence());
        assertThat(ArtifactContentFingerprint.of(a)).isNotEqualTo(ArtifactContentFingerprint.of(b));
    }
}
