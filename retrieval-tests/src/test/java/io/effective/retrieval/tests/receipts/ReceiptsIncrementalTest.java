package io.effective.retrieval.tests.receipts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.ALPHA;
import static io.effective.retrieval.tests.fixtures.ReceiptFixtures.BETA;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 533 (T020, T021, research D10): an incremental run's receipts equal a full rebuild's over the same tree,
 * for the per-file-safe plugin (fresh for changed files, carried for unchanged ones) and for an unsafe plugin whose
 * whole prior extraction feature 164 reused. The one documented difference, pathless skips of a per-file-safe
 * plugin on unchanged files, is asserted rather than hidden. HEAD runs an index incrementally only for a single-file
 * modify of a file a per-file-safe plugin produced from (feature 157/162); every other edit is a full rebuild, so
 * each case here makes exactly that edit and asserts the run was incremental.
 */
class ReceiptsIncrementalTest {

    @TempDir
    Path dir;

    /** The full run's receipts plus alpha's fresh parse failure on ok1. */
    private static List<List<String>> expectedAfterBreakingOk1() {
        List<List<String>> expected = new ArrayList<>(ReceiptsFullRunTest.EXPECTED);
        expected.add(7, List.of(ALPHA, "src/ok1.alpha", "alpha.parse_failure", "parse_failed"));
        return expected;
    }

    private static void assertIncremental(RetrievalStatus status) {
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .as("a single-file modify of a file a per-file-safe plugin produced from runs incrementally")
                .contains(IndexDiagnosticCodes.INCREMENTAL_REINDEX);
    }

    private static List<String> codesOf(Path root, String pluginId) {
        return ReceiptFixtures.manifest(root).pluginStatuses().stream()
                .filter(status -> status.pluginId().equals(pluginId))
                .map(PluginStatus::diagnostics).findFirst().orElseThrow()
                .stream().map(Diagnostic::code).toList();
    }

    @Test
    void anIncrementalRunWithASkippedUnsafePluginEqualsAFullRebuild() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        ReceiptFixtures.write(root, "src/ok1.alpha", "BAD");

        assertIncremental(ReceiptFixtures.index(root, false));
        assertThat(codesOf(root, BETA)).as("T020: beta's domain did not change, so feature 164 reused it")
                .contains(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED);
        ReceiptSet incremental = ReceiptFixtures.receipts(root).orElseThrow();
        assertThat(ReceiptsFullRunTest.rows(incremental)).containsExactlyElementsOf(expectedAfterBreakingOk1());

        ReceiptFixtures.index(root, true);
        ReceiptSet full = ReceiptFixtures.receipts(root).orElseThrow();
        assertThat(ReceiptsFullRunTest.rows(full)).containsExactlyElementsOf(expectedAfterBreakingOk1());
        assertThat(incremental.inventory()).as("produced and matched, path by path")
                .isEqualTo(full.inventory());
        assertThat(incremental.inventory().get("src/ok1.alpha").producedBy()).isEmpty();
        assertThat(incremental.inventory().get("src/shared.alpha").producedBy())
                .as("the per-file-safe plugin's production on an unchanged file carries").containsExactly(ALPHA);
        assertThat(incremental.inventory().get("src/thing.beta").producedBy())
                .as("the reused plugin's production carries").containsExactly(BETA);

        // The documented difference (D10): a per-file-safe plugin's pathless skip on an UNCHANGED file is not
        // re-emitted by the incremental run and cannot be tied to a file to carry, so it is absent until a full
        // rebuild; never double counted.
        assertThat(incremental.unattributedByPlugin()).isEmpty();
        assertThat(full.unattributedByPlugin()).isEqualTo(Map.of(ALPHA, Map.of(SkipCategory.PARSE_FAILED, 1L)));
    }

    /**
     * The final review's Important finding: a reused plugin's link extractors still run, so the prior link-phase
     * pathless count must be replaced, never added to. Before the fix the count read 1, 2, 3 over a full run and two
     * incremental runs.
     */
    @Test
    void aReusedPluginsLinkPhasePathlessSkipIsCountedOnceOnEveryIncrementalRun() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        var factory = ReceiptFixtures.factoryWithLinkSkip();
        ReceiptFixtures.index(root, true, factory);
        Map<SkipCategory, Long> once = Map.of(SkipCategory.PARSE_FAILED, 1L);
        assertThat(ReceiptFixtures.receipts(root).orElseThrow().unattributedByPlugin()).containsEntry(BETA, once);

        for (String body : List.of("OK again", "OK once more")) {
            ReceiptFixtures.write(root, "src/ok1.alpha", body);
            assertIncremental(ReceiptFixtures.index(root, false, factory));
            assertThat(codesOf(root, BETA)).as("the premise: feature 164 reused beta's extraction")
                    .contains(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED);
            ReceiptSet incremental = ReceiptFixtures.receipts(root).orElseThrow();
            assertThat(incremental.unattributedByPlugin()).as(body).containsEntry(BETA, once);
            assertThat(incremental.linkUnattributedByPlugin()).as(body).isEqualTo(Map.of(BETA, once));
        }

        ReceiptFixtures.index(root, true, factory);
        assertThat(ReceiptFixtures.receipts(root).orElseThrow().unattributedByPlugin())
                .as("a full rebuild agrees").containsEntry(BETA, once);
    }

    @Test
    void anUnsafePluginThatReExtractsIsEntirelyFresh() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        ReceiptFixtures.write(root, "src/shared.alpha", "SHARED again"); // in beta's domain: beta re-extracts

        assertIncremental(ReceiptFixtures.index(root, false));
        assertThat(codesOf(root, BETA)).contains(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTED);
        List<List<String>> incremental = ReceiptsFullRunTest.rows(ReceiptFixtures.receipts(root).orElseThrow());

        ReceiptFixtures.index(root, true);
        List<List<String>> full = ReceiptsFullRunTest.rows(ReceiptFixtures.receipts(root).orElseThrow());
        assertThat(incremental).isEqualTo(full).isEqualTo(ReceiptsFullRunTest.EXPECTED);
    }

    @Test
    void aMissingPriorSetPublishesNoReceiptsAndSaysWhy() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        Path sidecar = SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root));
        Files.delete(sidecar);
        ReceiptFixtures.write(root, "src/ok1.alpha", "OK edited");

        RetrievalStatus status = ReceiptFixtures.index(root, false);
        assertIncremental(status);
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.RECEIPTS_PRIOR_UNAVAILABLE);
        ReceiptSummary summary = ReceiptFixtures.summary(root);
        assertThat(summary.available()).isFalse();
        assertThat(summary.unavailableReason()).isEqualTo(ReceiptSummary.CARRY_FORWARD_UNAVAILABLE);
        assertThat(Files.exists(sidecar)).as("never a fresh subset that looks complete").isFalse();
        assertThat(ReceiptFixtures.receipts(root)).isEmpty();
        assertThat(status.freshness()).as("receipts are evidence about the run, never a degraded cause")
                .isEqualTo("FRESH");

        // An incremental run over an unavailable prior stays unavailable; a full rebuild restores the set.
        ReceiptFixtures.write(root, "src/ok1.alpha", "OK edited twice");
        assertIncremental(ReceiptFixtures.index(root, false));
        assertThat(ReceiptFixtures.summary(root).available()).isFalse();
        ReceiptFixtures.index(root, true);
        assertThat(ReceiptFixtures.summary(root).available()).isTrue();
        assertThat(ReceiptFixtures.receipts(root)).isPresent();
    }

    @Test
    void anAlteredSidecarIsUnavailableNotTrusted() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        Path sidecar = SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root));
        byte[] bytes = Files.readAllBytes(sidecar);
        bytes[bytes.length / 2] ^= 0x01;
        Files.write(sidecar, bytes);

        assertThat(ReceiptFixtures.receipts(root)).isEmpty();
        ReceiptFixtures.write(root, "src/ok1.alpha", "OK edited");
        assertIncremental(ReceiptFixtures.index(root, false));
        assertThat(ReceiptFixtures.summary(root).unavailableReason())
                .isEqualTo(ReceiptSummary.CARRY_FORWARD_UNAVAILABLE);
    }

    /**
     * T021 / premise (a): a changed plugin setting (the parse cap is one) changes the profile hash, so the next run is
     * a full rebuild and its receipts are fresh, never a mix made under two settings.
     */
    @Test
    void aChangedPluginSettingForcesAFullRebuildWithFreshReceipts() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        ReceiptFixtures.write(root, "retrieval-profile.yml",
                "exclude:\n  - \"skipme/**\"\npluginSettings:\n  " + ALPHA + ":\n    cap: 2\n");
        ReceiptFixtures.write(root, "src/ok1.alpha", "BAD");

        RetrievalStatus status = ReceiptFixtures.index(root, false);

        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .as("a changed profile hash is a full rebuild").doesNotContain(IndexDiagnosticCodes.INCREMENTAL_REINDEX);
        assertThat(ReceiptFixtures.summary(root).unavailableReason()).isNull();
        assertThat(ReceiptsFullRunTest.rows(ReceiptFixtures.receipts(root).orElseThrow()))
                .containsExactlyElementsOf(expectedAfterBreakingOk1());
    }
}
