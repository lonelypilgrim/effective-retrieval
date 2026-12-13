package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (final review fold): the tap routes a link context's emissions into its own pass, through the real
 * {@code emit} path, and the coordinator's discard of an abandoned context drops that pass's pathless counts only.
 */
class ReceiptTapTest {

    @TempDir
    Path root;

    private static Diagnostic pathless(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "m", List.of(), null, List.of(), "a", "g", "p", Map.of());
    }

    private static LinkContext linkContext() {
        return new LinkContext(null, query -> null, List.of(), null);
    }

    @Test
    void eachLinkContextCountsApartFromTheArtifactPhaseAndADiscardDropsOnlyItsOwnPass() {
        ReceiptTap tap = new ReceiptTap(root);
        ExtractionContext artifacts = new ExtractionContext(null, query -> null);
        tap.install(artifacts, "a");
        LinkContext abandoned = linkContext();
        LinkContext rerun = linkContext();
        tap.installLink(abandoned, "a");
        tap.installLink(rerun, "a");

        artifacts.emit(pathless("a.parse_failure"));
        abandoned.emit(pathless("a.parse_failure"));
        rerun.emit(pathless("a.parse_failure"));
        tap.discard(abandoned);

        assertThat(tap.collector().unattributedByPlugin())
                .as("the artifact phase's 1 and the re-run's 1; the abandoned pass's 1 is gone")
                .isEqualTo(Map.of("a", Map.of(SkipCategory.PARSE_FAILED, 2L)));
        assertThat(tap.collector().linkUnattributedByPlugin())
                .isEqualTo(Map.of("a", Map.of(SkipCategory.PARSE_FAILED, 1L)));
    }

    @Test
    void discardingAContextThatWasNeverInstalledOrIsAlreadyDiscardedChangesNothing() {
        ReceiptTap tap = new ReceiptTap(root);
        LinkContext installed = linkContext();
        tap.installLink(installed, "a");
        installed.emit(pathless("a.parse_failure"));

        tap.discard(linkContext());
        assertThat(tap.collector().linkUnattributedByPlugin())
                .isEqualTo(Map.of("a", Map.of(SkipCategory.PARSE_FAILED, 1L)));

        tap.discard(installed);
        tap.discard(installed);
        assertThat(tap.collector().unattributedByPlugin()).isEmpty();
        assertThat(tap.collector().unattributed()).containsEntry(SkipCategory.PARSE_FAILED, 0L);
    }

    /**
     * Final review r2: the tap must not keep a finished link context alive until publish (each holds a copy of the
     * artifact list). Its pass, and so its counts, outlive it. Fails with a strong map: the reference never clears.
     */
    @Test
    void aFinishedLinkContextIsNotKeptAliveByTheTapButItsCountsAre() throws InterruptedException {
        ReceiptTap tap = new ReceiptTap(root);
        WeakReference<LinkContext> finished = installAndEmit(tap);

        for (int attempt = 0; attempt < 20 && finished.get() != null; attempt++) {
            System.gc();
            Thread.sleep(10);
        }

        assertThat(finished.get()).as("the tap holds no strong reference to the context").isNull();
        assertThat(tap.collector().linkUnattributedByPlugin())
                .isEqualTo(Map.of("a", Map.of(SkipCategory.PARSE_FAILED, 1L)));
    }

    private static WeakReference<LinkContext> installAndEmit(ReceiptTap tap) {
        LinkContext context = linkContext();
        tap.installLink(context, "a");
        context.emit(pathless("a.parse_failure"));
        return new WeakReference<>(context);
    }

    @Test
    void aNonSkipFromALinkContextIsNeitherCountedNorAReceipt() {
        ReceiptTap tap = new ReceiptTap(root);
        LinkContext context = linkContext();
        tap.installLink(context, "a");
        context.emit(pathless("a.link_resolved"));

        assertThat(tap.collector().unattributedByPlugin()).isEmpty();
        assertThat(tap.collector().receipts()).isEmpty();
    }
}
