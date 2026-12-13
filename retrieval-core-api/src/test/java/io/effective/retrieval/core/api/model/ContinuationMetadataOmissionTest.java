package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 386 (T006, FR-005, data-model 1): the invariants of the new
 * {@code omittedQueryCharacters} component.
 */
class ContinuationMetadataOmissionTest {

    private static ContinuationMetadata with(Integer omitted, String followupQuery) {
        return new ContinuationMetadata("cursor-1", 100, followupQuery,
                List.of("lower max_results"), true, List.of(), omitted);
    }

    @Test
    void thePriorArityConstructorYieldsNullAndNotZero() {
        // This is the whole reason the component is an Integer rather than an int, and it is not a
        // style preference. ResponseJson.compact() strips null but PRESERVES 0 as a number, so a
        // zero default would add `"omittedQueryCharacters":0` to every unclipped response and break
        // the byte identity FR-006 requires -- on exactly the responses this feature must not touch.
        ContinuationMetadata prior = new ContinuationMetadata("cursor-1", 100,
                "search 'x' --cursor <pageInfo.cursor>", List.of("lower max_results"), true, List.of());
        assertThat(prior.omittedQueryCharacters()).isNull();
    }

    @Test
    void aClipThatOmittedNothingIsRefused() {
        // A record that says it omitted nothing did not fire. Allowing 0 would create a second way to
        // say "unclipped" -- one that serializes and one that does not -- and the two would disagree.
        assertThatThrownBy(() -> with(0, "search 'x' --cursor <pageInfo.cursor>"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omittedQueryCharacters");
        assertThatThrownBy(() -> with(-1, "search 'x' --cursor <pageInfo.cursor>"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aClipCannotBeRecordedAgainstAFollowupQueryThatIsNotThere() {
        // Reporting characters withheld from a field that was never emitted describes an event that
        // did not happen, and an agent reconciling retained + omitted would get an answer for a
        // string it cannot see.
        assertThatThrownBy(() -> with(12, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("followupQuery");
    }

    @Test
    void aValidClipIsCarriedThrough() {
        assertThat(with(3160, "search 'orders' --cursor <pageInfo.cursor>").omittedQueryCharacters())
                .isEqualTo(3160);
    }

    @Test
    void theExistingInvariantsAreUntouched() {
        // The appended component must not weaken what the record already guaranteed.
        assertThatThrownBy(() -> new ContinuationMetadata(null, 0, null, List.of(), true, List.of(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hasMore requires cursor or followupQuery");
        assertThat(new ContinuationMetadata("cursor-1", 100, "   ",
                List.of(), true, List.of(), null).followupQuery())
                .as("a blank followupQuery is still normalised to null")
                .isNull();
        // And the two rules compose: a blank followupQuery becomes null, so a clip recorded against
        // it must be refused by the SAME check that refuses one against an absent field. Asserting
        // this explicitly is what stops the normalisation and the new invariant being validated
        // independently while their interaction goes untested.
        assertThatThrownBy(() -> with(12, "   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("followupQuery");
    }
}
