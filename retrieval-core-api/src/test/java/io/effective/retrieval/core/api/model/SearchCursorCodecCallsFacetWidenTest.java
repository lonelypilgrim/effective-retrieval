package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343, PG-2 — the cursor round-trip falsifier.
 *
 * <h2>The hole this closes</h2>
 *
 * <p>{@code includeMentions} / {@code includeMay} decide which reverse {@code calls} hops enter the GRAPH
 * appendix — and the appendix is part of the ordered list a {@code search_artifacts} cursor offset indexes
 * into. If the codec did not fold them, page 1 could be served under the default filters and page 2 under a
 * widened posture (or the reverse) with the offset staying ARITHMETICALLY VALID: the client silently
 * receives a page composed from a different ordered list, some rows duplicated, some skipped, and
 * <b>nothing fails</b>.
 *
 * <p>That is strictly worse than a {@code CURSOR_PARAMETER_MISMATCH}, which is what these discriminators
 * produce instead. Without this test the page-1 goldens in {@code CallsFacetExpansionGoldenTest} prove
 * nothing about pagination at all — which is exactly why PG-2 blocks calling the expansion wiring done
 * until it is green.
 *
 * <h2>The backward-compat rule</h2>
 *
 * <p>Same rule {@code graphExpand}, {@code implExpand}, {@code subjectSeed} and {@code memberSeed} follow: a
 * discriminator is appended ONLY when the widen is true, so the default-OFF payload is byte-identical to
 * today's and no legacy cursor changes.
 */
class SearchCursorCodecCallsFacetWidenTest {

    private static RetrievalControls base() {
        return new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    @Test
    @DisplayName("default-OFF is byte-identical to an omitting request (no legacy cursor churn)")
    void defaultOffIsByteIdenticalToTheOmittingRequest() {
        RetrievalControls omitting = base();
        RetrievalControls explicitFalse = base().withIncludeMentions(false).withIncludeMay(false);

        assertThat(SearchCursorCodec.fingerprint("q", "java.class", "m", explicitFalse))
                .isEqualTo(SearchCursorCodec.fingerprint("q", "java.class", "m", omitting));
    }

    @Test
    @DisplayName("a cursor minted under includeMentions must NOT replay as the default posture")
    void includeMentionsChangesTheFingerprint() {
        String defaultPosture = SearchCursorCodec.fingerprint("q", null, null, base());
        String widened = SearchCursorCodec.fingerprint("q", null, null,
                base().withIncludeMentions(true));

        assertThat(widened)
                .as("page 2 replayed under a different form posture must trip CURSOR_PARAMETER_MISMATCH, "
                        + "not silently index into a differently-composed appendix")
                .isNotEqualTo(defaultPosture);
        // ...and the reverse direction, which is the one an operator actually hits: a cursor minted with
        // the widen ON replayed after dropping the flag.
        assertThat(defaultPosture).isNotEqualTo(widened);
    }

    @Test
    @DisplayName("a cursor minted under includeMay must NOT replay as the default posture")
    void includeMayChangesTheFingerprint() {
        String defaultPosture = SearchCursorCodec.fingerprint("q", null, null, base());
        String widened = SearchCursorCodec.fingerprint("q", null, null, base().withIncludeMay(true));

        assertThat(widened).isNotEqualTo(defaultPosture);
    }

    @Test
    @DisplayName("the two widens are ORTHOGONAL in the fingerprint — four postures, four fingerprints")
    void thefourPosturesAreFourDistinctFingerprints() {
        // A codec that folded the two into one bit (e.g. `anyWiden`) would produce three fingerprints and
        // let a mentions-only cursor replay against a may-only page.
        Set<String> fingerprints = Set.of(
                SearchCursorCodec.fingerprint("q", null, null, base()),
                SearchCursorCodec.fingerprint("q", null, null, base().withIncludeMentions(true)),
                SearchCursorCodec.fingerprint("q", null, null, base().withIncludeMay(true)),
                SearchCursorCodec.fingerprint("q", null, null,
                        base().withIncludeMentions(true).withIncludeMay(true)));

        assertThat(fingerprints).hasSize(4);
    }

    @Test
    @DisplayName("page 2 of a paged expansion keeps the widen posture of page 1")
    void pageTwoKeepsThePageOnePosture() {
        // The round trip as an operator experiences it: mint at offset 0, advance, and confirm the
        // fingerprint the codec would check on the next call still matches the SAME posture and only that
        // posture. maxResults is deliberately different between the two calls — it is excluded from the
        // fingerprint on purpose, so a client may legitimately change page size mid-pagination, and this
        // pins that the widen posture is NOT similarly excluded.
        RetrievalControls page1 = base().withIncludeMentions(true).withIncludeMay(true);
        RetrievalControls page2SamePosture = page1.withMaxResults(5);
        RetrievalControls page2DroppedPosture = base().withMaxResults(5);

        String minted = SearchCursorCodec.fingerprint("orders", null, null, page1);

        assertThat(SearchCursorCodec.fingerprint("orders", null, null, page2SamePosture))
                .as("same posture, different page size ⇒ the cursor still replays")
                .isEqualTo(minted);
        assertThat(SearchCursorCodec.fingerprint("orders", null, null, page2DroppedPosture))
                .as("posture silently dropped on page 2 ⇒ the cursor must NOT replay")
                .isNotEqualTo(minted);
    }

    @Test
    @DisplayName("the widens are orthogonal to graphExpand and to includeFuzzyMatches")
    void orthogonalToTheOtherFoldedControls() {
        RetrievalControls b = base();
        Set<String> fingerprints = Set.of(
                SearchCursorCodec.fingerprint("q", null, null, b),
                SearchCursorCodec.fingerprint("q", null, null, b.withGraphExpand(true)),
                SearchCursorCodec.fingerprint("q", null, null, b.withIncludeMay(true)),
                SearchCursorCodec.fingerprint("q", null, null,
                        b.withGraphExpand(true).withIncludeMay(true)),
                SearchCursorCodec.fingerprint("q", null, null,
                        b.withIncludeFuzzyMatches(true).withIncludeMentions(true)));

        assertThat(fingerprints).hasSize(5);
    }
}
