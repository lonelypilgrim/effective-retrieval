package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.Map;
import java.util.Set;

/**
 * Feature 130 (US3 / T031): the reusable, centralized contract assertions that every plugin's emitted
 * output must satisfy, so the compact unified shape cannot drift as extractors evolve (FR-013).
 *
 * <p>Given an {@link Artifact} (or a compact ArtifactRef Map built by {@link ArtifactRefFactory}), it
 * asserts:
 * <ul>
 *   <li>the {@code id} parses to {@code kind:…} and the {@code kind:} prefix is a kind registered in
 *       the {@link SchemaRegistry} (FR-013) — core checks only the prefix, NOT a per-kind id grammar
 *       (FR-014);</li>
 *   <li>{@code name} is present (derivable);</li>
 *   <li>a {@code location} object is present (or honestly reports precision FILE_ONLY/UNKNOWN);</li>
 *   <li>NO serializer-droppable field survives: no null/empty value, no {@code artifactId} (== id),
 *       no {@code sourceLocation} STRING (== location.path). <b>Scope (T017 gate I4):</b> these
 *       absent-field assertions apply to ArtifactRef RECORDS ONLY — a {@code Diagnostic.sourceLocation}
 *       is a distinct, allowed field on a different shape and must not false-positive here.</li>
 * </ul>
 *
 * <p>Per FR-014 this intentionally does NOT assert that {@code qualifiedName} is derivable from
 * {@code id} (it diverges for spring.bean / db.table / liquibase.changeset).
 */
public final class OutputContractAssertions {

    private OutputContractAssertions() {
    }

    /**
     * Assert that {@code artifact}, projected through the single {@link ArtifactRefFactory} producer,
     * yields a contract-valid compact ArtifactRef against the registered kinds in {@code registry}.
     */
    public static void assertValidArtifactRef(Artifact artifact, SchemaRegistry registry) {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                artifact.id(), artifact.name(), artifact.qualifiedName(), artifact.kind(),
                artifact.module(), null,
                io.effective.retrieval.core.api.model.SourceLocationDeriver.derive(artifact), null);
        assertRefMapContract(ref, Set.copyOf(registry.artifactKinds()), artifact.id());
    }

    /**
     * Assert the contract directly on a compact ArtifactRef {@link Map} (the wire currency produced by
     * the tools). Used by the cross-plugin golden test and any tool-payload audit.
     */
    public static void assertRefMapContract(Map<String, Object> ref, Set<String> registeredKinds, String context) {
        // (1) id parses to kind:… and the prefix is a registered kind.
        Object id = ref.get("id");
        assertThat(id).as("ref %s must carry an id", context).isInstanceOf(String.class);
        String idStr = (String) id;
        int colon = idStr.indexOf(':');
        assertThat(colon).as("id %s must be of the form kind:… (a registered kind prefix)", idStr)
                .isGreaterThan(0);
        String kindPrefix = idStr.substring(0, colon);
        assertThat(registeredKinds)
                .as("the id kind-prefix %s of %s must be a SchemaRegistry-registered kind", kindPrefix, idStr)
                .contains(kindPrefix);

        // (2) name derivable (present, non-blank).
        assertThat(ref.get("name")).as("ref %s must carry a derivable name", idStr).isNotNull();
        assertThat((String) ref.get("name")).as("ref %s name must be non-blank", idStr).isNotBlank();

        // (3) location present (the factory always emits one, with honest precision when coordinates
        //     are missing — FILE_ONLY / UNKNOWN).
        Object location = ref.get("location");
        assertThat(location).as("ref %s must carry a structured location", idStr).isInstanceOf(Map.class);

        // (4) NO serializer-droppable field survives (ArtifactRef records only — see class doc / I4).
        assertThat(ref).as("ref %s must NOT carry the redundant artifactId (== id)", idStr)
                .doesNotContainKey("artifactId");
        assertThat(ref).as("ref %s must NOT carry the redundant sourceLocation string (== location.path)", idStr)
                .doesNotContainKey("sourceLocation");
        ref.forEach((key, value) -> {
            assertThat(value).as("ref %s field %s must not be null (absent ≡ null)", idStr, key).isNotNull();
            if (value instanceof String s) {
                assertThat(s).as("ref %s string field %s must not be empty (absent ≡ empty)", idStr, key)
                        .isNotEmpty();
            }
            if (value instanceof java.util.Collection<?> c) {
                assertThat(c).as("ref %s collection field %s must not be empty (absent ≡ empty)", idStr, key)
                        .isNotEmpty();
            }
            if (value instanceof Map<?, ?> m) {
                assertThat(m).as("ref %s map field %s must not be empty (absent ≡ empty)", idStr, key)
                        .isNotEmpty();
            }
        });
    }
}
