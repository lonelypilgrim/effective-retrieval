package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 174 (T008): the {@link CompatibilityFingerprint#current()} factory derives the current-build
 * fingerprint generically from the running build/library, deterministically (idempotent), with a stable
 * producer-build fallback when {@code getImplementationVersion()} is null (the reactor/{@code mvn verify}
 * case).
 */
class CompatibilityFingerprintTest {

    @Test
    void currentYieldsEngineSchemaNineAndLuceneTenFourAndNonBlankProducer() {
        CompatibilityFingerprint fp = CompatibilityFingerprint.current();
        // Feature 272 bumped "1" -> "2" (attr.<key> fields); feature 338 bumped "2" -> "3"
        // (evidencePrecision); feature 343 bumped "3" -> "4"; feature 344 bumped "4" -> "5"
        // (spring.http.invokes); feature 351 bumped "5" -> "6" (the three weighted BM25F fields are
        // analyzed under a different chain, so the same stored strings yield a different term
        // vocabulary); feature 367 bumped "6" -> "7" (the spring.http.invokes rendezvous widened its
        // target population, and no artifact changed, so nothing else would ever revisit a client file);
        // feature 472 bumped "7" -> "8" (the stored-only literalText field, for the same reason);
        // feature 522 bumped "8" -> "9" (spring-beans newly mints feign.http.invokes; links, no artifact).
        // Each bump invalidates every index on disk by design.
        assertThat(fp.engineIndexSchemaVersion()).isEqualTo("9");
        assertThat(fp.luceneMajorMinor()).isEqualTo("10.4");
        assertThat(fp.producerBuild()).isNotBlank();
    }

    @Test
    void currentIsDeterministicAcrossRepeatedCalls() {
        assertThat(CompatibilityFingerprint.current()).isEqualTo(CompatibilityFingerprint.current());
    }

    @Test
    void producerBuildFallbackIsDeterministicWhenImplementationVersionIsNull() {
        // In the reactor / mvn verify the JAR Implementation-Version is null, so current() must use the
        // deterministic fallback id "effective-retrieval/" + engineIndexSchemaVersion. Assert that exact
        // value so a same-build writer + reader produce the identical producerBuild (round-trips COMPATIBLE).
        // Feature 472 bumped the engine schema "7" -> "8", and feature 522 "8" -> "9", so this fallback id moves with it. The literal
        // is deliberately NOT derived from LuceneArtifactSearch.INDEX_SCHEMA_VERSION here: deriving it
        // would make the assertion a tautology that passes whatever the constant says, and the point of
        // this cell is that a writer and a reader from the SAME build agree on an exact string.
        CompatibilityFingerprint fp = CompatibilityFingerprint.current();
        assertThat(fp.producerBuild()).isEqualTo("effective-retrieval/9");
    }

    @Test
    void fromManifestFieldsReturnsNullWhenAllFieldsAbsent() {
        assertThat(CompatibilityFingerprint.fromManifestFields(null, null, null)).isNull();
    }

    @Test
    void fromManifestFieldsReturnsNullWhenPartiallyPresent() {
        // A half-fingerprint must normalize to null → MISSING_METADATA (never half-compatible).
        assertThat(CompatibilityFingerprint.fromManifestFields("1", null, null)).isNull();
        assertThat(CompatibilityFingerprint.fromManifestFields("1", "10.4", null)).isNull();
        assertThat(CompatibilityFingerprint.fromManifestFields("1", "10.4", "  ")).isNull();
    }

    @Test
    void fromManifestFieldsAssemblesWhenAllPresent() {
        CompatibilityFingerprint fp = CompatibilityFingerprint.fromManifestFields("1", "10.4", "build-7");
        assertThat(fp).isEqualTo(new CompatibilityFingerprint("1", "10.4", "build-7"));
    }
}
