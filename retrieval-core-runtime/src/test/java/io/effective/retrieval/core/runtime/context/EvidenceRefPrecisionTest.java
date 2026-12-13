package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-011, SC-009) — precision participates in the interned-evidence dedup key.
 *
 * <p>The argument for including it does not depend on how often the case arises. Adding a component
 * to a dedup key can only ever <em>split</em> groups, never merge them, and a split happens exactly
 * where two items agree on everything else while declaring different locality — which is precisely
 * the case where collapsing them would make one item's precision a false claim about the other. So
 * including it can only remove a false claim, never introduce one. The only cost is packet growth,
 * and that is a size question rather than a correctness one.
 */
class EvidenceRefPrecisionTest {

    private static Evidence at(EvidencePrecision precision) {
        return new Evidence("prod-1", "src/main/Service.java", 1, 1,
                "snippet", "reason", Confidence.EXACT, precision);
    }

    @Test
    @DisplayName("items differing only in precision intern as two refs, not one")
    void itemsDifferingOnlyInPrecisionDoNotCollapse() {
        EvidenceRefTable table = new EvidenceRefTable(false);

        String fabricated = table.intern("artifact-1", at(EvidencePrecision.FILE_LEVEL));
        String genuine = table.intern("artifact-1", at(EvidencePrecision.EXACT_RANGE));

        assertThat(fabricated)
                .as("collapsing these would make one ref assert a locality the other item never had "
                        + "— and they are shape-identical on every other component, which is exactly "
                        + "the confusion this feature exists to remove")
                .isNotEqualTo(genuine);
        assertThat(table.records()).hasSize(2);
    }

    @Test
    @DisplayName("no interned ref asserts a member some contributing item did not carry (SC-009)")
    void noRefAssertsAMemberItsContributorDidNotHave() {
        EvidenceRefTable table = new EvidenceRefTable(false);

        table.intern("artifact-1", at(EvidencePrecision.FILE_LEVEL));
        table.intern("artifact-1", at(EvidencePrecision.EXACT_RANGE));
        table.intern("artifact-1", at(EvidencePrecision.FILE_LEVEL));

        assertThat(table.records())
                .extracting(EvidenceRecord::precision)
                .containsExactlyInAnyOrder("FILE_LEVEL", "EXACT_RANGE");
    }

    @Test
    @DisplayName("identical items still dedup, including when both state the same member")
    void identicalItemsStillDedup() {
        EvidenceRefTable table = new EvidenceRefTable(false);

        String first = table.intern("artifact-1", at(EvidencePrecision.EXACT_LINE));
        String second = table.intern("artifact-1", at(EvidencePrecision.EXACT_LINE));

        assertThat(first)
                .as("adding a key component must not defeat dedup for genuinely identical items")
                .isEqualTo(second);
        assertThat(table.records()).hasSize(1);
    }

    @Test
    @DisplayName("two unstated items still dedup with each other")
    void unstatedItemsDedupWithEachOther() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        Evidence unstated = new Evidence("prod-1", "src/main/Service.java", 1, 1,
                "snippet", "reason", Confidence.EXACT);

        String first = table.intern("artifact-1", unstated);
        String second = table.intern("artifact-1", unstated);

        assertThat(first).isEqualTo(second);
        assertThat(table.records()).hasSize(1);
        assertThat(table.records().getFirst().precision())
                .as("an unstated item carries no member into the wire record either")
                .isNull();
    }

    @Test
    @DisplayName("a stated and an unstated item are different refs")
    void statedAndUnstatedDoNotCollapse() {
        EvidenceRefTable table = new EvidenceRefTable(false);
        Evidence unstated = new Evidence("prod-1", "src/main/Service.java", 1, 1,
                "snippet", "reason", Confidence.EXACT);

        String stated = table.intern("artifact-1", at(EvidencePrecision.FILE_LEVEL));
        String silent = table.intern("artifact-1", unstated);

        assertThat(stated)
                .as("'this is file-level' and 'I have not said' are different statements")
                .isNotEqualTo(silent);
    }
}
