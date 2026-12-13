package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (lever a, Tests 2/3, FR-A2): the snapshot signature is hashed over the EXACT canonical
 * serialized-Artifact / serialized-Link bytes, so it flips on any served-field change (including a
 * {@code fields}-map value-fidelity case AND a field OUTSIDE the 165 Lucene-doc fingerprint subset),
 * never on a pure generationId change, and the ordered snapshot-level digest flips on an ordering change.
 */
class SnapshotSignatureTest {

    private Evidence ev() {
        return new Evidence("producer-1", "src/X.java", 1, 2, "snip", "reason", Confidence.EXACT);
    }

    private Artifact artifact(String gen, Map<String, Object> fields, String module) {
        return new Artifact("java.class:X", "java.class", module, "Xname", "Xqn", "summary",
                "searchable text", "src/X.java", fields, "producer-1", gen, List.of(ev()));
    }

    private Link link(String gen, String target, String type, Confidence c, String reason,
            Map<String, Object> fields) {
        return new Link("java.class:X|" + type + "|" + target, "java.class:X", target, type, c, reason,
                fields, "producer-1", gen, List.of(ev()));
    }

    // ===== T008: per-artifact signature completeness =====

    @Test
    void artifactGenerationIdIsExcluded() {
        String a = SnapshotSignature.ofArtifact(artifact("gen-1", Map.of(), "root"));
        String b = SnapshotSignature.ofArtifact(artifact("gen-2", Map.of(), "root"));
        assertThat(a).isEqualTo(b).startsWith("sha256:");
    }

    @Test
    void artifactFieldOutsideLuceneFingerprintStillFlipsSignature() {
        // `module` is a serialized Artifact field; mutate it and assert the signature flips.
        String a = SnapshotSignature.ofArtifact(artifact("gen-1", Map.of(), "root"));
        String b = SnapshotSignature.ofArtifact(artifact("gen-1", Map.of(), "other-module"));
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void artifactFieldsMapValueFidelityFlipsSignature() {
        // Same keys, different value content (list element vs scalar split) → must flip.
        String a = SnapshotSignature.ofArtifact(artifact("gen-1", Map.of("k", List.of("ab", "c")), "root"));
        String b = SnapshotSignature.ofArtifact(artifact("gen-1", Map.of("k", List.of("a", "bc")), "root"));
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void artifactFieldsMapKeyOrderDoesNotFlipSignature() {
        Map<String, Object> orderA = new LinkedHashMap<>();
        orderA.put("a", "1");
        orderA.put("b", "2");
        Map<String, Object> orderB = new LinkedHashMap<>();
        orderB.put("b", "2");
        orderB.put("a", "1");
        assertThat(SnapshotSignature.ofArtifact(artifact("gen-1", orderA, "root")))
                .as("canonical sorted-key serialization → key order is not part of the signature")
                .isEqualTo(SnapshotSignature.ofArtifact(artifact("gen-1", orderB, "root")));
    }

    // ===== T009: per-link signature completeness =====

    @Test
    void linkGenerationIdIsExcluded() {
        String a = SnapshotSignature.ofLink(link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of()));
        String b = SnapshotSignature.ofLink(link("gen-2", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of()));
        assertThat(a).isEqualTo(b);
    }

    @Test
    void linkConfidenceTargetTypeReasonAndFieldsEachFlipSignature() {
        String base = SnapshotSignature.ofLink(
                link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of()));
        assertThat(SnapshotSignature.ofLink(
                link("gen-1", "java.class:Z", "calls", Confidence.EXACT, "r", Map.of())))
                .as("target flips").isNotEqualTo(base);
        assertThat(SnapshotSignature.ofLink(
                link("gen-1", "java.class:Y", "references", Confidence.EXACT, "r", Map.of())))
                .as("type flips").isNotEqualTo(base);
        assertThat(SnapshotSignature.ofLink(
                link("gen-1", "java.class:Y", "calls", Confidence.HEURISTIC, "r", Map.of())))
                .as("confidence flips").isNotEqualTo(base);
        assertThat(SnapshotSignature.ofLink(
                link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "other", Map.of())))
                .as("reason flips").isNotEqualTo(base);
        assertThat(SnapshotSignature.ofLink(
                link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of("k", "v"))))
                .as("fields flips").isNotEqualTo(base);
    }

    // ===== snapshot-level ordered-fold digest =====

    @Test
    void digestFlipsOnArtifactOrderChange() {
        Artifact x = artifact("gen-1", Map.of(), "root");
        Artifact y = new Artifact("java.class:Y", "java.class", "root", "Y", "Y", "s", "", "src/Y.java",
                Map.of(), "producer-1", "gen-1", List.of(ev()));
        Link l = link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of());
        String ab = SnapshotSignature.digest(List.of(x, y), List.of(l));
        String ba = SnapshotSignature.digest(List.of(y, x), List.of(l));
        assertThat(ab).as("ordering change flips the digest (on-disk adjacency iterates artifacts() order)")
                .isNotEqualTo(ba);
    }

    @Test
    void digestIsDeterministicAndExcludesGenerationId() {
        Artifact x1 = artifact("gen-1", Map.of("k", "v"), "root");
        Artifact x2 = artifact("gen-9", Map.of("k", "v"), "root");
        Link l1 = link("gen-1", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of());
        Link l2 = link("gen-9", "java.class:Y", "calls", Confidence.EXACT, "r", Map.of());
        assertThat(SnapshotSignature.digest(List.of(x1), List.of(l1)))
                .isEqualTo(SnapshotSignature.digest(List.of(x2), List.of(l2)))
                .startsWith("sha256:");
    }
}
