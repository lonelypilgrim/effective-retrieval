package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.index.lucene.LuceneArtifactSearch;

/**
 * Feature 174 (FR-001/R1, data-model): the version provenance stamped as additive flat fields in the
 * {@link IndexingManifest} JSON sidecar and read PRE-OPEN at load time to decide compatibility before any
 * heavy Lucene open.
 *
 * <p>Three dimensions:
 * <ul>
 *   <li>{@code engineIndexSchemaVersion} — {@link LuceneArtifactSearch#INDEX_SCHEMA_VERSION} (the engine's
 *       own index-schema/codec-shape version, {@code "1"} today).</li>
 *   <li>{@code luceneMajorMinor} — {@link LuceneArtifactSearch#LUCENE_LIBRARY_VERSION} (the linked Lucene
 *       library major.minor, {@code "10.4"}), runtime-derived so a future bump auto-updates it.</li>
 *   <li>{@code producerBuild} — a provenance-only id: the JAR {@code Implementation-Version} when packaged,
 *       else a deterministic fallback {@code "effective-retrieval/" + engineIndexSchemaVersion} (so a
 *       same-build write→read round-trips identically even from a non-packaged reactor / {@code mvn verify}
 *       where {@code getImplementationVersion()} is null). {@code producerBuild} is NEVER a verdict input
 *       — it is carried only for provenance (see {@link CompatibilityVerdict}).</li>
 * </ul>
 *
 * <p>All three derive from the running build/library — generic, project-independent, auto-detected. No
 * corpus-specific path.
 */
public record CompatibilityFingerprint(
        String engineIndexSchemaVersion,
        String luceneMajorMinor,
        String producerBuild
) {

    /**
     * The current-build expected fingerprint (R1). {@code producerBuild} prefers the packaged JAR
     * {@code Implementation-Version}; when running from a non-packaged reactor (tests / {@code mvn verify})
     * it is null, so a DETERMINISTIC fallback id is used that is identical across writer + reader in the same
     * build — guaranteeing a same-build write→read round-trips COMPATIBLE (I2 / SC-005).
     */
    public static CompatibilityFingerprint current() {
        String engine = LuceneArtifactSearch.INDEX_SCHEMA_VERSION;
        String lucene = LuceneArtifactSearch.LUCENE_LIBRARY_VERSION;
        String jarVersion = LuceneArtifactSearch.class.getPackage() == null
                ? null
                : LuceneArtifactSearch.class.getPackage().getImplementationVersion();
        String producer = (jarVersion == null || jarVersion.isBlank())
                ? "effective-retrieval/" + engine
                : jarVersion;
        return new CompatibilityFingerprint(engine, lucene, producer);
    }

    /**
     * Assembles a fingerprint from three persisted manifest fields, or {@code null} when the fingerprint is
     * ABSENT or PARTIAL. A fingerprint is "present" only when ALL THREE fields are non-null/non-blank; a
     * partially-populated fingerprint is normalized to {@code null} so the verdict cleanly reads
     * MISSING_METADATA (no half-fingerprint is ever treated COMPATIBLE).
     */
    public static CompatibilityFingerprint fromManifestFields(
            String engineIndexSchemaVersion, String luceneMajorMinor, String producerBuild) {
        if (isBlank(engineIndexSchemaVersion) || isBlank(luceneMajorMinor) || isBlank(producerBuild)) {
            return null;
        }
        return new CompatibilityFingerprint(engineIndexSchemaVersion, luceneMajorMinor, producerBuild);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
