package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 311 — oracle **O10** / contract **C1**: {@code tieBreak} in the cursor fingerprint.
 *
 * <p><b>Why this test exists in this exact shape.</b> Feature 310 shipped the equivalent guard as
 * DEAD CODE. Its codec never read the new field, so every placement minted the same fingerprint, and
 * the service's whole no-effect predicate was unreachable — while the contract document, a task
 * marked non-deferrable, and the code's own comments all said the guard was in place. It survived
 * two tests, because <b>both asserted cursor EQUALITY in cases where the two orderings agreed</b> and
 * so passed vacuously. It was caught only by the mandatory final review.
 *
 * <p>The lesson is encoded here: the divergence assertions come first and are the point, and the
 * suite is verified by DELETION — remove the codec line and these must go red. An equality assertion
 * alone does not discharge FR-020.
 */
class SearchCursorCodecTieBreakTest {

    private static RetrievalControls base() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    private static String fingerprint(RetrievalControls controls) {
        return SearchCursorCodec.fingerprint("OpenmrsUtil callers", null, null, controls);
    }

    // ------------------------------------------------------ divergence — the load-bearing half

    @Test
    @DisplayName("O10: two rules over one candidate set must NOT share a fingerprint")
    void distinctRulesProduceDistinctFingerprints() {
        // The failure this prevents: two rules produce two different ordered lists, so replaying a
        // page offset minted under one against a page computed under the other duplicates some rows
        // and silently SKIPS others — with no diagnostic, because the offset stays arithmetically
        // valid. That is strictly worse than a CURSOR_PARAMETER_MISMATCH, which is the whole reason
        // this discriminator exists.
        String unset = fingerprint(base());
        String alphabetical = fingerprint(base().withTieBreak("alphabetical"));
        String coupling = fingerprint(base().withTieBreak("subject-coupling"));

        assertThat(alphabetical).isNotEqualTo(unset);
        assertThat(coupling).isNotEqualTo(unset);
        assertThat(coupling)
                .as("the two shipped rules order the same candidates differently")
                .isNotEqualTo(alphabetical);
    }

    @Test
    @DisplayName("the tie-break discriminator is independent of the placement discriminator")
    void tieBreakAndPlacementAreIndependentComponents() {
        // Both feed the same payload; a naive implementation that appended one string for "the graph
        // controls" would collapse these four into fewer than four distinct fingerprints.
        String a = fingerprint(base().withAppendixPlacement("trailing").withTieBreak("alphabetical"));
        String b = fingerprint(base().withAppendixPlacement("trailing").withTieBreak("subject-coupling"));
        String c = fingerprint(base().withAppendixPlacement("reserved-budget:budget=10:offset=10")
                .withTieBreak("alphabetical"));
        String d = fingerprint(base().withAppendixPlacement("reserved-budget:budget=10:offset=10")
                .withTieBreak("subject-coupling"));

        assertThat(java.util.Set.of(a, b, c, d)).hasSize(4);
    }

    // -------------------------------------------------------------- no-effect — byte-identity

    @Test
    @DisplayName("unset folds to exactly the pre-311 payload, so default-path cursors are unchanged")
    void unsetProducesThePreFeaturePayload() {
        assertThat(fingerprint(base().withTieBreak(null))).isEqualTo(fingerprint(base()));
    }

    @Test
    @DisplayName("blank is treated as unset")
    void blankIsTreatedAsUnset() {
        assertThat(fingerprint(base().withTieBreak(""))).isEqualTo(fingerprint(base()));
        assertThat(fingerprint(base().withTieBreak("   "))).isEqualTo(fingerprint(base()));
    }

    @Test
    @DisplayName("the effective name is what is fingerprinted — not the requested string")
    void theResolvedNameIsWhatCounts() {
        // FR-011: an unrecognised rule RUNS as the default. The service therefore hands the codec the
        // RESOLVED name, so a request for "no-such-rule" and a request for "subject-coupling" — which
        // produced identical orderings — mint identical cursors.
        //
        // This is asserted at the codec's own contract level: the codec fingerprints exactly the
        // string it is given, so passing the resolved name is the service's obligation (covered
        // end-to-end in TieBreakServiceTest#unrecognisedRuleFallsBackAndReportsTheRuleThatRan). What
        // this pins is the property the service relies on — that the SAME name gives the SAME
        // fingerprint and a DIFFERENT name does not.
        assertThat(fingerprint(base().withTieBreak("subject-coupling")))
                .isEqualTo(fingerprint(base().withTieBreak("subject-coupling")));
        assertThat(fingerprint(base().withTieBreak("no-such-rule")))
                .as("an unresolved string reaching the codec would be a service defect, and would "
                        + "mint a cursor no page can be replayed against")
                .isNotEqualTo(fingerprint(base().withTieBreak("subject-coupling")));
    }

    @Test
    @DisplayName("expansion off: the rule is inert, so the fingerprint is the control-off one")
    void expansionOffIsUnaffected() {
        // The service passes null on this path (the rule cannot have influenced an appendix that was
        // never produced), so the fingerprint must equal the pre-311 unset encoding exactly.
        RetrievalControls off = RetrievalControls.defaults();
        assertThat(SearchCursorCodec.fingerprint("OpenmrsUtil callers", null, null,
                off.withTieBreak(null)))
                .isEqualTo(SearchCursorCodec.fingerprint("OpenmrsUtil callers", null, null, off));
    }

    // ------------------------------------------------------------------------ non-interference

    @Test
    @DisplayName("the discriminator does not disturb the other fingerprint components")
    void otherComponentsStillDiscriminate() {
        RetrievalControls withRule = base().withTieBreak("subject-coupling");

        assertThat(SearchCursorCodec.fingerprint("other query", null, null, withRule))
                .isNotEqualTo(fingerprint(withRule));
        assertThat(SearchCursorCodec.fingerprint("OpenmrsUtil callers", "java.class", null, withRule))
                .isNotEqualTo(fingerprint(withRule));
        assertThat(fingerprint(withRule.withGraphExpand(false))).isNotEqualTo(fingerprint(withRule));
    }
}
