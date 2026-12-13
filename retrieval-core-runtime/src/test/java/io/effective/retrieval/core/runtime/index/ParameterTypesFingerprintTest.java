package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T010) — adding/altering the new {@code parameterTypes} fields key flips
 * {@link ArtifactContentFingerprint#of(Artifact)} (proving an incremental re-index rewrites the doc),
 * with NO fingerprint code change. {@code of()} already hashes the whole {@code fields} map (FR-002),
 * so the new key is covered automatically.
 */
class ParameterTypesFingerprintTest {

    private static Artifact method(Map<String, Object> fields) {
        Evidence evidence = new Evidence("java-source", "Service.java", 10, 12, "m", "method", Confidence.EXACT);
        return new Artifact("java.method:Svc#m()", "java.method", "root", "m", "Svc#m()",
                "summary", "text", "Service.java:L10", fields, "java-source", "gen-1", List.of(evidence));
    }

    @Test
    void addingParameterTypesFlipsTheFingerprint() {
        String without = ArtifactContentFingerprint.of(method(Map.of("containingType", "Svc")));

        Map<String, Object> withParams = new LinkedHashMap<>();
        withParams.put("containingType", "Svc");
        withParams.put("parameterTypes", List.of("org.openmrs.Patient"));
        String with = ArtifactContentFingerprint.of(method(withParams));

        assertThat(with).isNotEqualTo(without);
    }

    @Test
    void alteringParameterTypesFlipsTheFingerprint() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("parameterTypes", List.of("org.openmrs.Patient"));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("parameterTypes", List.of("org.openmrs.Concept"));

        assertThat(ArtifactContentFingerprint.of(method(a)))
                .isNotEqualTo(ArtifactContentFingerprint.of(method(b)));
    }

    @Test
    void identicalParameterTypesYieldTheSameFingerprint() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("parameterTypes", List.of("org.openmrs.Patient", "java.lang.String"));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("parameterTypes", List.of("org.openmrs.Patient", "java.lang.String"));

        assertThat(ArtifactContentFingerprint.of(method(a)))
                .isEqualTo(ArtifactContentFingerprint.of(method(b)));
    }
}
