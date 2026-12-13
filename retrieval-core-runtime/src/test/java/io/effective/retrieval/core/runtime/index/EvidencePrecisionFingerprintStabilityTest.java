package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Feature 405 adds primary precision to the incremental write-set discriminator. Each explicit
 * precision is distinct and the encoding for absent precision stays compatible with old caches.
 */
class EvidencePrecisionFingerprintStabilityTest {

    private static Artifact artifactWith(Evidence evidence) {
        return new Artifact("java.method:com.example.Service#save()", "java.method", "api",
                "save", "com.example.Service#save()", "summary", "searchable text",
                "src/main/Service.java", Map.of("k", "v"), "producer-1", "gen-1", List.of(evidence));
    }

    private static Evidence evidence(EvidencePrecision precision) {
        return new Evidence("producer-1", "src/main/Service.java", 128, 157,
                "snippet", "reason", Confidence.EXACT, precision);
    }

    private static final Evidence UNSTATED = new Evidence("producer-1", "src/main/Service.java",
            128, 157, "snippet", "reason", Confidence.EXACT);

    @ParameterizedTest
    @EnumSource(EvidencePrecision.class)
    @DisplayName("every declared precision affects the stored document fingerprint")
    void declaredPrecisionChangesFingerprint(EvidencePrecision member) {
        String unstated = ArtifactContentFingerprint.of(artifactWith(UNSTATED));
        String stated = ArtifactContentFingerprint.of(artifactWith(evidence(member)));

        assertThat(stated).isNotEqualTo(unstated);
    }

    @Test
    @DisplayName("different declarations produce distinct fingerprints")
    void precisionValuesAreDistinct() {
        assertThat(java.util.Arrays.stream(EvidencePrecision.values())
                .map(member -> ArtifactContentFingerprint.of(artifactWith(evidence(member)))))
                .doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("the fingerprint is still sensitive to the evidence components it does hash")
    void theFingerprintIsNotSimplyInsensitiveToEvidence() {
        String base = ArtifactContentFingerprint.of(artifactWith(UNSTATED));

        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-2",
                "src/main/Service.java", 128, 157, "snippet", "reason", Confidence.EXACT))))
                .as("producer is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Other.java", 128, 157, "snippet", "reason", Confidence.EXACT))))
                .as("sourcePath is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Service.java", 129, 157, "snippet", "reason", Confidence.EXACT))))
                .as("lineStart is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Service.java", 128, 158, "snippet", "reason", Confidence.EXACT))))
                .as("lineEnd is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Service.java", 128, 157, "other", "reason", Confidence.EXACT))))
                .as("snippet is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Service.java", 128, 157, "snippet", "other", Confidence.EXACT))))
                .as("reason is hashed").isNotEqualTo(base);
        assertThat(ArtifactContentFingerprint.of(artifactWith(new Evidence("producer-1",
                "src/main/Service.java", 128, 157, "snippet", "reason", Confidence.HEURISTIC))))
                .as("confidence is hashed").isNotEqualTo(base);
    }
}
