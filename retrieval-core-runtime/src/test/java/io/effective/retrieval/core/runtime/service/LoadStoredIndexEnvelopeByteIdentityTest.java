package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 328 (ROADMAP #144, stage (b) fourth slice) — the committed PRE-CHANGE
 * {@code loadStoredIndex} envelope goldens under {@code src/test/resources/golden328/}, captured
 * ONCE from the UNCHANGED pre-extraction implementation via {@code -Der328.regenGoldens=<dir>} (the
 * 196/197/326 mechanism) and rendered through {@link Canonical328}.
 *
 * <h2>Why this corpus had to be built rather than inherited</h2>
 *
 * {@code golden196/} is the search envelope, {@code golden197/} is eight {@code flow-*}, four
 * {@code impact-*} and one {@code trace-rider-fixture}, and {@code golden326/} is eleven
 * {@code traverse-*}. <b>None contains a stored-index-load case.</b>
 *
 * <p>Unlike traverse in feature 326, this surface is <b>not</b> unobserved: twenty-five module-local
 * test files name {@code loadStoredIndex}. It is <b>un-pinned</b>, not untested — those tests assert
 * selected fields, and nothing pins the whole envelope. That is the honest reason this corpus
 * exists, and it is a weaker reason than 326's.
 *
 * <p><b>Golden regeneration is FORBIDDEN for the life of feature 328.</b> A mismatch means the
 * extraction changed behaviour — never that the golden is stale.
 *
 * <h2>Eleven cells, NINE distinguishable shapes — read the collisions before counting</h2>
 *
 * The body has eleven branch arms, but two pairs emit byte-identical envelopes by construction, so
 * a cell count is not an arm count:
 *
 * <ul>
 *   <li><b>Arms 2 ↔ 4</b> — a manifest that is absent and a manifest that parses empty both return
 *       {@code NOT_INDEXED} with the same message ({@code RetrievalService.java:549-551} vs
 *       {@code :560-562}). ONE cell, {@code load-not-indexed}, covers both; claiming two would be
 *       claiming a discrimination the bytes cannot make.</li>
 *   <li><b>Arms 7 ↔ 10</b> — already-loaded and success-after-clear both {@code return status()}
 *       ({@code :590} and {@code :625}). When the drift flag was already {@code false}, arm 10's
 *       clear is a no-op and the two returns are indistinguishable. {@code load-success-fresh}
 *       therefore pins the success SHAPE and proves nothing about the clear write-back or about the
 *       already-loaded short-circuit — those are
 *       {@link LoadStoredIndexDriftClearObserverTest} and
 *       {@link LoadStoredIndexAlreadyLoadedNoClearTest}.</li>
 * </ul>
 *
 * <p>Arm 6 is closed at exactly three cells because {@code CompatibilityVerdict.evaluate} can return
 * only {@code MISSING_METADATA}, {@code VERSION_MISMATCH} or {@code NEWER_BUILD} on that arm
 * ({@code CompatibilityVerdict.java:29-40}); {@code CORRUPT_METADATA} is set only by callers, and
 * those callers are arms 3 and 11, which own their own cells.
 *
 * <h2>Literal generation ids are NOT pinned</h2>
 *
 * See {@link Canonical328} — ids are minted per run, so the corpus pins their <i>relationships</i>.
 */
class LoadStoredIndexEnvelopeByteIdentityTest {

    private static final String GOLDEN_DIR = "/golden328/";

    /** The documented cell order. A dropped cell is a silent loss of coverage, hence the key pin. */
    private static final String[] CELL_IDS = {
        "load-unwired",
        "load-not-indexed",
        "load-corrupt-manifest",
        "load-partial-missing",
        "load-preopen-missing-metadata",
        "load-preopen-version-mismatch",
        "load-preopen-newer-build",
        "load-success-fresh",
        "load-partial-empty-generation",
        "load-generation-drift",
        "load-lucene-open-fallback",
    };

    @TempDir
    Path unwiredRoot;

    @TempDir
    Path notIndexedRoot;

    @TempDir
    Path corruptManifestRoot;

    @TempDir
    Path partialMissingRoot;

    @TempDir
    Path missingMetadataRoot;

    @TempDir
    Path versionMismatchRoot;

    @TempDir
    Path newerBuildRoot;

    @TempDir
    Path successRoot;

    @TempDir
    Path emptyGenerationRoot;

    @TempDir
    Path driftRoot;

    @TempDir
    Path openFallbackRoot;

    private Map<String, String> renderAll() throws Exception {
        Map<String, String> rendered = new LinkedHashMap<>();

        // --- arm 1: collaborators absent -------------------------------------------------------
        // The fixture is an UNWIRED service with a NON-NULL root, deliberately. The guard at
        // RetrievalService.java:533 is a disjunction whose last term is the *parameter*, so a
        // loadStoredIndex(null) fixture would take this arm without ever consulting the wiring —
        // and the FR-014 sabotage of the collaborators check would stay green against it. Both
        // fixtures render these exact bytes; only this one makes the sabotage bite.
        rendered.put("load-unwired",
                Canonical328.status(new RetrievalService().loadStoredIndex(unwiredRoot), unwiredRoot));

        // --- arms 2 and 4 (collision): no manifest ---------------------------------------------
        rendered.put("load-not-indexed",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(notIndexedRoot)
                                .loadStoredIndex(notIndexedRoot),
                        notIndexedRoot));

        // --- arm 3: manifest present but unparseable -------------------------------------------
        IncompatibleIndexTestSupport.stageFreshIndex(corruptManifestRoot);
        IncompatibleIndexTestSupport.corruptManifest(corruptManifestRoot);
        rendered.put("load-corrupt-manifest",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(corruptManifestRoot)
                                .loadStoredIndex(corruptManifestRoot),
                        corruptManifestRoot));

        // --- arm 5: incomplete store (graph snapshot gone) --------------------------------------
        IncompatibleIndexTestSupport.stageFreshIndex(partialMissingRoot);
        Files.delete(IndexingCoordinator.graphSnapshotPath(partialMissingRoot));
        rendered.put("load-partial-missing",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(partialMissingRoot)
                                .loadStoredIndex(partialMissingRoot),
                        partialMissingRoot));

        // --- arm 6, all three reachable categories ----------------------------------------------
        IncompatibleIndexTestSupport.stageFreshIndex(missingMetadataRoot);
        IncompatibleIndexTestSupport.removeManifestFingerprint(missingMetadataRoot);
        rendered.put("load-preopen-missing-metadata",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(missingMetadataRoot)
                                .loadStoredIndex(missingMetadataRoot),
                        missingMetadataRoot));

        IncompatibleIndexTestSupport.stageFreshIndex(versionMismatchRoot);
        IncompatibleIndexTestSupport.setManifestFingerprint(versionMismatchRoot, "2", "10.1", "test");
        rendered.put("load-preopen-version-mismatch",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(versionMismatchRoot)
                                .loadStoredIndex(versionMismatchRoot),
                        versionMismatchRoot));

        IncompatibleIndexTestSupport.stageFreshIndex(newerBuildRoot);
        IncompatibleIndexTestSupport.setManifestFingerprint(newerBuildRoot, "99", "10.4", "test");
        rendered.put("load-preopen-newer-build",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(newerBuildRoot)
                                .loadStoredIndex(newerBuildRoot),
                        newerBuildRoot));

        // --- arm 10: success (SHAPE only — see the class javadoc on the 7↔10 collision) ---------
        IncompatibleIndexTestSupport.stageFreshIndex(successRoot);
        rendered.put("load-success-fresh",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(successRoot).loadStoredIndex(successRoot),
                        successRoot));

        // --- arm 8: Lucene opens but carries no readable generation -----------------------------
        // Emptying the directory while KEEPING it is what separates this arm from its neighbours:
        // arm 5 tests only Files.exists on the directory (:565-566) so it stays satisfied, load()
        // does not throw on an empty directory so arm 11 is not taken, and hasIndex() is false so
        // currentGenerationId() is empty (LuceneArtifactSearch.java:511-514).
        IncompatibleIndexTestSupport.stageFreshIndex(emptyGenerationRoot);
        Files.delete(IndexingCoordinator.workspacePath(emptyGenerationRoot).resolve("index-publication.json"));
        emptyDirectoryContents(IncompatibleIndexTestSupport.luceneArtifactsDir(emptyGenerationRoot));
        rendered.put("load-partial-empty-generation",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(emptyGenerationRoot)
                                .loadStoredIndex(emptyGenerationRoot),
                        emptyGenerationRoot));

        // --- arm 9: snapshot and Lucene generations disagree ------------------------------------
        IncompatibleIndexTestSupport.stageFreshIndex(driftRoot);
        DriftFixture.forceGraphGenerationDrift(driftRoot);
        rendered.put("load-generation-drift",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(driftRoot).loadStoredIndex(driftRoot),
                        driftRoot));

        // --- arm 11: post-open failure falls back to a structured INCOMPATIBLE -------------------
        IncompatibleIndexTestSupport.stageFreshIndex(openFallbackRoot);
        Files.delete(IndexingCoordinator.workspacePath(openFallbackRoot).resolve("index-publication.json"));
        corruptLuceneSegments(IncompatibleIndexTestSupport.luceneArtifactsDir(openFallbackRoot));
        rendered.put("load-lucene-open-fallback",
                Canonical328.status(
                        IncompatibleIndexTestSupport.freshService(openFallbackRoot)
                                .loadStoredIndex(openFallbackRoot),
                        openFallbackRoot));

        return rendered;
    }

    @Test
    void everyLoadStoredIndexEnvelopeMatchesTheCommittedPreChangeGolden() throws Exception {
        Map<String, String> rendered = renderAll();

        assertThat(rendered)
                .as("the eleven documented cell ids — a dropped cell is a silent loss of coverage")
                .containsOnlyKeys(CELL_IDS);

        String regenDir = System.getProperty("er328.regenGoldens");
        for (Map.Entry<String, String> entry : rendered.entrySet()) {
            byte[] actual = entry.getValue().getBytes(StandardCharsets.UTF_8);
            if (regenDir != null && !regenDir.isBlank()) {
                Path target = Path.of(regenDir).resolve(entry.getKey() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, actual);
                continue;
            }
            assertThat(actual)
                    .as("loadStoredIndex envelope bytes for cell %s vs the committed pre-change golden",
                            entry.getKey())
                    .isEqualTo(golden(entry.getKey()));
        }
        assertThat(regenDir)
                .as("golden regeneration mode must never run in the suite")
                .isNull();
    }

    /**
     * SC-010 — the check that proves {@link Canonical328} is relationship-preserving rather than
     * literal.
     *
     * <p>Two renders of the same arm on two independently indexed roots carry <b>different</b>
     * UUID-minted generation ids ({@code IndexingCoordinator.java:1468-1470}), and those ids reach
     * the envelope through the two id fields AND through diagnostic message text. If the serializer
     * rendered them literally, these two byte arrays could not match — and neither could a capture
     * taken today against a golden captured yesterday. A literal serializer would produce a corpus
     * that flakes on its very first re-run, which is the failure this test exists to make loud.
     */
    @Test
    void twoIndependentCapturesOfTheSameArmRenderIdenticalBytes(@TempDir Path first,
            @TempDir Path second) throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(first);
        IncompatibleIndexTestSupport.stageFreshIndex(second);
        DriftFixture.forceGraphGenerationDrift(first);
        DriftFixture.forceGraphGenerationDrift(second);

        RetrievalStatus firstStatus =
                IncompatibleIndexTestSupport.freshService(first).loadStoredIndex(first);
        RetrievalStatus secondStatus =
                IncompatibleIndexTestSupport.freshService(second).loadStoredIndex(second);

        assertThat(firstStatus.artifactGenerationId())
                .as("precondition: the two roots must carry DIFFERENT minted ids, or this test is "
                        + "vacuous and would pass against a literal serializer too")
                .isNotEqualTo(secondStatus.artifactGenerationId());

        assertThat(Canonical328.status(firstStatus, first))
                .as("the drift arm renders identically across independent captures — ids are "
                        + "symbolized, and the same symbol is substituted inside the message text")
                .isEqualTo(Canonical328.status(secondStatus, second));
    }

    /**
     * The precondition that keeps the {@code load-generation-drift} cell honest. If the forced
     * snapshot generation happened to equal the Lucene generation, the drift arm would never run and
     * the cell would silently record a success envelope under a drift name — the shared-fixture
     * failure feature 326 hit, where a successful walk froze under the NOT_INDEXED case name.
     */
    @Test
    void theDriftFixtureActuallyDiverges() throws Exception {
        IncompatibleIndexTestSupport.stageFreshIndex(driftRoot);
        DriftFixture.forceGraphGenerationDrift(driftRoot);

        RetrievalStatus drifted =
                IncompatibleIndexTestSupport.freshService(driftRoot).loadStoredIndex(driftRoot);

        assertThat(drifted.graphGenerationId())
                .as("the snapshot's generation must be the forced sentinel")
                .isEqualTo(DriftFixture.FORCED_GENERATION);
        assertThat(drifted.artifactGenerationId())
                .as("and it must actually DIFFER from Lucene's, or arm 9 never ran")
                .isNotBlank()
                .isNotEqualTo(DriftFixture.FORCED_GENERATION);
    }

    private static void emptyDirectoryContents(Path directory) throws IOException {
        try (var walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder())
                    .filter(path -> !path.equals(directory))
                    .forEach(path -> {
                        try {
                            Files.delete(path);
                        } catch (IOException ex) {
                            throw new IllegalStateException("cannot empty " + directory, ex);
                        }
                    });
        }
    }

    /** Truncates the segments file so the Lucene open throws AFTER the pre-open gate passes. */
    private static void corruptLuceneSegments(Path artifactsDir) throws IOException {
        try (var list = Files.list(artifactsDir)) {
            for (Path file : list.toList()) {
                if (file.getFileName().toString().startsWith("segments")) {
                    Files.write(file, "not-a-lucene-segments-file".getBytes(StandardCharsets.UTF_8));
                }
            }
        }
    }

    private static byte[] golden(String caseId) throws IOException {
        String resource = GOLDEN_DIR + caseId + ".golden";
        try (InputStream in = LoadStoredIndexEnvelopeByteIdentityTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing committed golden: " + resource);
            }
            return in.readAllBytes();
        }
    }
}
