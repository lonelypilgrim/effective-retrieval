package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CompatibilityFingerprint;
import io.effective.retrieval.core.runtime.index.CompatibilityVerdict;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Feature 328 (ROADMAP #144, stage (b) fourth slice) — the stored-index load path, moved off
 * {@code RetrievalService} where it was 110 physical lines of the file's 2900.
 *
 * <h2>This is a MUTATOR, and the seam says so</h2>
 *
 * The three prior slices — {@code AgentSearchReadModel} (325), {@link TraverseReadModel} (326),
 * {@link ImpactReadModel} (327) — all extracted <b>pure read</b> paths behind getters-only
 * {@code ServiceCallbacks} seams. This one does not read: it opens the Lucene index and it writes two
 * facade fields that three other surfaces go on to read — {@code status()}, {@code tracePath()}, and
 * {@code TraverseReadModel} through its {@code driftDetectedOnLoad()} callback.
 *
 * <p>Two consequences are deliberate rather than incidental:
 *
 * <ul>
 *   <li>The type is <b>not</b> named {@code …ReadModel}. That name would assert something false
 *       about it.</li>
 *   <li>The seam is named {@link ServiceHooks}, <b>not</b> {@code ServiceCallbacks}. Reusing the
 *       prior name would invite the next reader to copy a getters-only seam onto a surface that must
 *       carry writes.</li>
 * </ul>
 *
 * <h2>Why the collaborators are not injected</h2>
 *
 * This class holds no {@code LuceneArtifactSearch}, {@code GraphSnapshotStore} or
 * {@code IndexingManifestStore}. Handing it the search object would let the Lucene open happen
 * without passing through {@link ServiceHooks#openLuceneIndex(Path)} — and that operation being
 * visible <i>at the seam</i> is what makes it observable at all. The three fields are
 * {@code private final} on the facade with no setter, so the construction-capture hazard feature 327
 * guarded twice does not arise here; the hazard on this surface is the <b>write-back</b>.
 *
 * <h2>Eleven arms, nine distinguishable envelopes</h2>
 *
 * {@code golden328/} pins the returned {@link RetrievalStatus} for every arm whose bytes differ.
 * Two pairs do not differ: an absent manifest and an empty one both return the same
 * {@code NOT_INDEXED}, and the already-loaded short-circuit and the success arm both
 * {@code return hooks.status()}. The write-backs are therefore proven by
 * {@code LoadStoredIndexDriftSetObserverTest}, {@code LoadStoredIndexDriftClearObserverTest} and
 * {@code LoadStoredIndexAlreadyLoadedNoClearTest}, never by the corpus alone.
 */
final class StoredIndexLoader {

    /**
     * The narrow seam back to the state that stayed on {@code RetrievalService}.
     *
     * <p>Unlike its 326/327 counterparts this interface is <b>not</b> getters-only: the last three
     * operations are write-backs, and each has its own named observer because a write nobody can see
     * fail is a write nobody is maintaining. That was measured, not assumed — with the set
     * write-back deleted, all 3,842 {@code retrieval-core-runtime} tests passed.
     */
    interface ServiceHooks {

        /**
         * The three stores are present. Distinct from the {@code projectRoot} null check, which is on
         * the <em>parameter</em> and stays in the loader — they share an arm but not a cause, and the
         * corpus cell for that arm deliberately exercises this one.
         */
        boolean collaboratorsPresent();

        /** The manifest read. May throw: an unparseable manifest is an arm, not an escape. */
        Optional<IndexingManifest> loadManifest(Path manifestPath);

        /** Lucene's own committed generation. Empty before any open, and after a metadata-less one. */
        Optional<String> currentLuceneGenerationId();

        /** Direct store load — never a swallowing wrapper, which would hide the arm-11 fallback. */
        GraphSnapshot loadGraphSnapshot(Path snapshotPath);

        /** The shared diagnostic factory; it stays on the facade, which has 16 other callers. */
        Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId);

        /** The shared status projection; note it resolves the manifest from the facade FIELD. */
        RetrievalStatus status();

        /** WRITE-BACK: opens the persisted Lucene index. */
        void openLuceneIndex(Path workspace);

        /**
         * WRITE-BACK: records load-time generation drift — the flag plus the loaded snapshot's
         * generation id, which {@code status()} reports in place of the manifest's.
         */
        void recordGenerationDrift(String snapshotGenerationId);

        /** WRITE-BACK: clears both drift fields after a load whose generations agree. */
        void clearGenerationDrift();
    }

    private final ServiceHooks hooks;

    StoredIndexLoader(ServiceHooks hooks) {
        this.hooks = hooks;
    }

    RetrievalStatus loadStoredIndex(Path projectRoot) {
        if (!hooks.collaboratorsPresent() || projectRoot == null) {
            return new RetrievalStatus(null, null, "NOT_INDEXED",
                    List.of(hooks.diagnostic("index.not_indexed", DiagnosticSeverity.WARN,
                            "Stored index loading requires a wired retrieval service.", null)));
        }
        // Feature 174 (FR-014): the manifest read is best-effort. An ABSENT manifest → NOT_INDEXED
        // (unchanged); a PRESENT-but-unparseable manifest → structured INCOMPATIBLE/corrupt-metadata,
        // never an escaped IndexingException. (Previously the load was OUTSIDE the try block, so a parse
        // failure escaped unmapped, RetrievalService.java:418.)
        Path manifestPath = IndexingCoordinator.manifestPath(projectRoot);
        Optional<IndexingManifest> manifest;
        try {
            manifest = hooks.loadManifest(manifestPath);
        } catch (RuntimeException ex) {
            if (!Files.exists(manifestPath)) {
                // Absent ≠ corrupt: a missing manifest is NOT_INDEXED.
                return new RetrievalStatus(null, null, "NOT_INDEXED",
                        List.of(hooks.diagnostic("index.not_indexed", DiagnosticSeverity.WARN,
                                "No stored index manifest exists for this project.", null)));
            }
            return incompatibleStatus(IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT,
                    IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_MANIFEST,
                    IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT,
                    "", "", "", "", "",
                    "Stored index manifest is corrupt or unparseable.");
        }
        if (GenerationPublication.writeUncertain(projectRoot)) {
            return GenerationPublication.unavailable(projectRoot,
                    GenerationPublication.inspect(projectRoot, manifest.orElse(null)));
        }
        if (manifest.isEmpty()) {
            var publication = GenerationPublication.inspect(projectRoot, null);
            if (publication.incomplete()) {
                return GenerationPublication.unavailable(projectRoot, publication);
            }
            return new RetrievalStatus(null, null, "NOT_INDEXED",
                    List.of(hooks.diagnostic("index.not_indexed", DiagnosticSeverity.WARN,
                            "No stored index manifest exists for this project.", null)));
        }
        Path workspace = IndexingCoordinator.workspacePath(projectRoot);
        if (!Files.exists(workspace.resolve("lucene").resolve("artifacts"))
                || !Files.exists(IndexingCoordinator.graphSnapshotPath(projectRoot))) {
            return new RetrievalStatus(null, null, "PARTIAL",
                    List.of(hooks.diagnostic("index.partial_index", DiagnosticSeverity.WARN,
                            "Stored index is incomplete: manifest, Lucene, and graph artifacts must all exist.",
                            manifest.get().generationId())));
        }
        // Feature 174 (FR-002/FR-003/FR-005): the PRE-OPEN compatibility gate — runs AFTER the
        // NOT_INDEXED/PARTIAL branches above (O2 branch-ordering) and BEFORE any heavy Lucene open below.
        // On a non-COMPATIBLE verdict, short-circuit to a structured INCOMPATIBLE status; the Lucene index
        // is never opened (SC-001 detect-before-open).
        CompatibilityFingerprint current = CompatibilityFingerprint.current();
        CompatibilityFingerprint stored = manifest.get().fingerprint();
        CompatibilityVerdict.Category verdict = CompatibilityVerdict.evaluate(current, stored);
        if (verdict != CompatibilityVerdict.Category.COMPATIBLE) {
            return preOpenIncompatibleStatus(verdict, current, stored);
        }
        if (GenerationPublication.hasReceipt(projectRoot)) {
            var publication = GenerationPublication.inspect(projectRoot, manifest.get());
            if (publication.incomplete()) {
                if (io.effective.retrieval.graph.snapshot.GraphSnapshotStore.peekGenerations(
                        IndexingCoordinator.graphSnapshotPath(projectRoot)).isEmpty()
                        || io.effective.retrieval.index.lucene.LuceneArtifactSearch.liveCommitGeneration(workspace)
                                .isEmpty()) {
                    return incompatibleStatus(IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT,
                            IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_LUCENE,
                            IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK,
                            current.engineIndexSchemaVersion(), "", current.luceneMajorMinor(), "", "",
                            "Stored index cannot be loaded: incomplete publication.");
                }
                return GenerationPublication.unavailable(projectRoot, publication);
            }
        }
        try {
            // Idempotency guard: if the Lucene index is already loaded at this generation, skip reload.
            Optional<String> currentGeneration = hooks.currentLuceneGenerationId();
            String manifestGeneration = manifest.get().generationId();
            boolean alreadyLoaded = currentGeneration
                    .map(gen -> gen.equals(manifestGeneration))
                    .orElse(false);
            if (alreadyLoaded) {
                // Deliberately does NOT clear drift: a second load at the same generation must report
                // the drift the first one found (the idempotency note on the facade's field).
                // LoadStoredIndexAlreadyLoadedNoClearTest is the guard; a "tidying" uniform clear here
                // would satisfy every clear-path assertion while losing the finding.
                return hooks.status();
            }
            // Lightweight graph snapshot verification (reads first byte only) before the heavier loads.
            verifyGraphSnapshotReadable(IndexingCoordinator.graphSnapshotPath(projectRoot),
                    manifest.get().generationId());
            hooks.openLuceneIndex(workspace);
            if (hooks.currentLuceneGenerationId().isEmpty()) {
                return new RetrievalStatus(null, null, "PARTIAL",
                        List.of(hooks.diagnostic("index.partial_index", DiagnosticSeverity.WARN,
                                "Stored Lucene index has no readable generation metadata.",
                                manifest.get().generationId())));
            }
            // Full graph snapshot load: validates the file is parseable and wires graph traversal.
            // Feature 060 C1: capture the snapshot's generation id and detect drift against
            // the Lucene generation. graphSnapshotStore.load is a pure function
            // (GraphSnapshotStore.java:176-183) so capturing the return value has no
            // wiring side-effect on other call paths (they re-load on demand).
            GraphSnapshot loadedSnapshot = hooks.loadGraphSnapshot(
                    IndexingCoordinator.graphSnapshotPath(projectRoot));
            String snapshotGeneration = loadedSnapshot.graphGenerationId();
            String luceneGeneration = hooks.currentLuceneGenerationId().orElse(null);
            if (snapshotGeneration != null && luceneGeneration != null
                    && !snapshotGeneration.equals(luceneGeneration)) {
                hooks.recordGenerationDrift(snapshotGeneration);
                Diagnostic drift = new Diagnostic(ChainDiagnosticCodes.GENERATION_DRIFT,
                        DiagnosticSeverity.WARN,
                        "Loaded graph snapshot generation " + snapshotGeneration
                                + " differs from Lucene generation " + luceneGeneration + ".",
                        List.of(), null, List.of(),
                        "On-disk graph snapshot generation differs from the Lucene index generation; "
                                + "re-index the project to recover.",
                        snapshotGeneration, "core-runtime");
                return new RetrievalStatus(luceneGeneration, snapshotGeneration, "PARTIAL", List.of(drift));
            }
            hooks.clearGenerationDrift();
            return hooks.status();
        } catch (RuntimeException ex) {
            // Feature 174 (FR-004): the defense-in-depth post-open fallback. The manifest fingerprint was
            // COMPATIBLE but the actual Lucene open OR the graph-snapshot load threw (a real Lucene codec/IO
            // failure re-wrapped as LuceneArtifactSearchException, or a snapshot-schema rejection — the v1
            // graph-snapshot-rejection path, C2). Map to a structured INCOMPATIBLE with a DISTINCT
            // source=lucene-open-fallback + category=corrupt so an agent/test can tell which path fired.
            // Reuses the lifted INCOMPATIBLE_INDEX code (I3) so the pre-open and fallback emit sites agree.
            CompatibilityFingerprint expected = CompatibilityFingerprint.current();
            return incompatibleStatus(IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT,
                    IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_LUCENE,
                    IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_LUCENE_OPEN_FALLBACK,
                    expected.engineIndexSchemaVersion(), "",
                    expected.luceneMajorMinor(), "", "",
                    "Stored index cannot be loaded: " + ex.getClass().getSimpleName() + ".");
        }
    }

    /**
     * Feature 174 (FR-002/FR-005): builds the pre-open INCOMPATIBLE status from the verdict + the
     * expected/found fingerprint fields (source=manifest-fingerprint). A null stored fingerprint
     * (MISSING_METADATA) reports empty found-* values.
     */
    private RetrievalStatus preOpenIncompatibleStatus(CompatibilityVerdict.Category verdict,
            CompatibilityFingerprint current, CompatibilityFingerprint stored) {
        String category = CompatibilityVerdict.categoryDetail(verdict);
        String foundEngine = stored == null ? "" : nullToEmpty(stored.engineIndexSchemaVersion());
        String foundLucene = stored == null ? "" : nullToEmpty(stored.luceneMajorMinor());
        String foundProducer = stored == null ? "" : nullToEmpty(stored.producerBuild());
        String message = "Stored index is incompatible (" + category + "): expected Lucene "
                + current.luceneMajorMinor() + " / engine-schema " + current.engineIndexSchemaVersion()
                + ", found Lucene " + (foundLucene.isEmpty() ? "<none>" : foundLucene)
                + " / engine-schema " + (foundEngine.isEmpty() ? "<none>" : foundEngine) + ".";
        return incompatibleStatus(category, IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_LUCENE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT,
                current.engineIndexSchemaVersion(), foundEngine,
                current.luceneMajorMinor(), foundLucene, foundProducer, message);
    }

    /**
     * Feature 174 (FR-005/RC-006): builds a structured INCOMPATIBLE {@link RetrievalStatus} carrying the
     * lifted {@code index.incompatible_index} code + the machine-readable category/component/source +
     * expected-vs-found fingerprint detail + a remediation naming the exact one-call recovery.
     */
    private RetrievalStatus incompatibleStatus(String category, String component, String source,
            String expectedEngine, String foundEngine, String expectedLucene, String foundLucene,
            String foundProducer, String message) {
        // Feature 174 (SC-004): the inner Diagnostic/details are built by the ONE shared canonical builder
        // (CompatibilityVerdict.incompatibleDiagnostic) so this pre-open path stays field-for-field
        // identical to the ManifestStatusReader fast path. Only the outer RetrievalStatus wrapper and the
        // producer attribution ("core-runtime") are local.
        Diagnostic diagnostic = CompatibilityVerdict.incompatibleDiagnostic(category, component, source,
                expectedEngine, foundEngine, expectedLucene, foundLucene, foundProducer, message,
                "core-runtime");
        return new RetrievalStatus(null, null, "INCOMPATIBLE", List.of(diagnostic));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * Verifies that the graph snapshot file is readable by checking that the first byte is '{'.
     * This avoids fully deserializing the (potentially large) snapshot during {@code loadStoredIndex}.
     *
     * @throws RuntimeException if the file cannot be read or does not start with '{'
     */
    private void verifyGraphSnapshotReadable(Path snapshotPath, String generationId) {
        try (java.io.InputStream in = Files.newInputStream(snapshotPath)) {
            int firstByte = in.read();
            // Feature 138: a snapshot is either plain JSON (starts with '{') or gzip-framed (starts with the
            // gzip magic byte 0x1f). Accept both; the heavier graphSnapshotStore.load below catches a truly
            // corrupt body of either format.
            if (firstByte != '{' && firstByte != 0x1f) {
                throw new IllegalStateException(
                        "Graph snapshot does not start with '{' or the gzip magic; file may be corrupt.");
            }
        } catch (java.io.IOException ex) {
            throw new RuntimeException("Cannot read graph snapshot: " + ex.getMessage(), ex);
        }
    }
}
