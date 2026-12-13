package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T015) — the bounded census summary's shape rules, which are contract rather than
 * housekeeping.
 *
 * <p>Two of them are distinctions the whole feature rests on and that a permissive record would let a
 * caller erase silently: an undeterminable type domain publishes NO matched count rather than
 * {@code 0}, and {@code honestZero} is only sayable against a zero denominator.
 */
class CensusSummaryTest {

    private static CensusSummary summary(int walked, int numerator, int denominator, boolean honestZero,
            List<CensusSummary.ExtensionCount> extensions, List<CensusSummary.ExtractorRow> rows,
            List<String> roster) {
        return new CensusSummary(walked, numerator, denominator, 0, walked - denominator, honestZero, false,
                extensions, null, rows, null, roster,
                IndexingValidationSummary.Truncation.none(CensusSummary.MAX_ITEMS),
                IndexingValidationSummary.Truncation.none(CensusSummary.MAX_ITEMS));
    }

    private static CensusSummary.ExtractorRow row(String pluginId, Integer matched, String domainState) {
        return new CensusSummary.ExtractorRow(pluginId, matched, 0, "COMPLETED", domainState);
    }

    @Test
    void theBoundIsTheOneTakenFromTheManifestSummaryMapper() {
        // R10: 100 is TAKEN from ManifestValidationSummaryMapper.MAX_ITEMS, not invented. Asserted so a
        // later "round number" tidy-up has to notice it is a duplicated constant with a named source.
        assertThat(CensusSummary.MAX_ITEMS).isEqualTo(100);
    }

    @Test
    void aFullyPopulatedSummaryRoundsTripItsFields() {
        CensusSummary summary = summary(276, 12, 262, false,
                List.of(new CensusSummary.ExtensionCount(".java", 262),
                        new CensusSummary.ExtensionCount(".txt", 14)),
                List.of(row("alpha", 262, CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO),
                        row("beta", 0, CensusSummary.ExtractorRow.DOMAIN_MATCHED_ZERO),
                        row("gamma", null, CensusSummary.ExtractorRow.DOMAIN_UNKNOWN)),
                List.of("gamma"));

        assertThat(summary.walkedFileCount()).isEqualTo(276);
        assertThat(summary.completenessNumerator()).isEqualTo(12);
        assertThat(summary.completenessDenominator()).isEqualTo(262);
        assertThat(summary.unclaimedByAnyExtractorCount()).isEqualTo(14);
        assertThat(summary.extensionCounts()).extracting(CensusSummary.ExtensionCount::extension)
                .containsExactly(".java", ".txt");
        assertThat(summary.extractorRows()).extracting(CensusSummary.ExtractorRow::pluginId)
                .containsExactly("alpha", "beta", "gamma");
        assertThat(summary.domainUnknownExtractors()).containsExactly("gamma");
        // An untruncated list carries NO remainder rather than a zero one, so a reader cannot mistake
        // "nothing was dropped" for "something was dropped and counted zero".
        assertThat(summary.extensionOther()).isNull();
        assertThat(summary.extractorOther()).isNull();
    }

    @Test
    void anUndeterminableDomainMayNotPublishAMatchedCountAtAll() {
        // FR-013 vs FR-012. A 0 here would read as "matched nothing", which is a DIFFERENT fact with a
        // different remediation, and the two would then be indistinguishable on the wire.
        assertThatThrownBy(() -> row("gamma", 0, CensusSummary.ExtractorRow.DOMAIN_UNKNOWN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> row("gamma", null, CensusSummary.ExtractorRow.DOMAIN_UNKNOWN))
                .doesNotThrowAnyException();
    }

    @Test
    void aResolvedDomainMustPublishItsMatchCount() {
        // The mirror: "matched-zero with no count" would be an unaskable question dressed as an answer.
        assertThatThrownBy(() -> row("alpha", null, CensusSummary.ExtractorRow.DOMAIN_MATCHED_ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> row("alpha", null, CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDomainStateVocabularyIsClosed() {
        assertThatThrownBy(() -> row("alpha", 1, "matched"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> row("alpha", 1, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(List.of(CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO,
                        CensusSummary.ExtractorRow.DOMAIN_MATCHED_ZERO,
                        CensusSummary.ExtractorRow.DOMAIN_UNKNOWN))
                .containsExactly("matched-nonzero", "matched-zero", "domain-unknown");
    }

    @Test
    void honestZeroIsUnsayableAgainstANonZeroDenominator() {
        // FR-016's conjunct, enforced rather than documented: a tree where an active type domain DID
        // claim files is FR-015's territory, and letting a summary call that an honest zero would let
        // the demotion be talked out of existence one field at a time.
        assertThatThrownBy(() -> summary(10, 0, 4, true, List.of(), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> summary(10, 0, 0, true, List.of(), List.of(), List.of()))
                .doesNotThrowAnyException();
    }

    @Test
    void anImpossibleRatioIsRefused() {
        assertThatThrownBy(() -> summary(10, 5, 4, false, List.of(), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> summary(10, -1, 4, false, List.of(), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theListsAreBoundedAtTheCap() {
        List<CensusSummary.ExtensionCount> tooMany = new ArrayList<>();
        for (int i = 0; i <= CensusSummary.MAX_ITEMS; i++) {
            tooMany.add(new CensusSummary.ExtensionCount(".e" + i, 1));
        }
        assertThatThrownBy(() -> summary(200, 0, 0, false, List.copyOf(tooMany), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTruncatedListCarriesARemainderThatRestoresTheTotal() {
        // FR-004 / SC-018: the bounded list plus the remainder still sums to the untruncated total, and
        // truncation never touches the two scalars.
        CensusSummary summary = new CensusSummary(500, 40, 400, 0, 100, false, false,
                List.of(new CensusSummary.ExtensionCount(".java", 300)),
                new CensusSummary.Remainder(7, 200),
                List.of(row("alpha", 300, CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO)),
                new CensusSummary.Remainder(3, 0), List.of(),
                IndexingValidationSummary.Truncation.bounded(CensusSummary.MAX_ITEMS, 108, 101, "capped"),
                IndexingValidationSummary.Truncation.bounded(CensusSummary.MAX_ITEMS, 104, 101, "capped"));

        assertThat(summary.extensionOther().entriesOmitted()).isEqualTo(7);
        assertThat(summary.extensionOther().walkedFileCountOmitted()).isEqualTo(200);
        assertThat(summary.extensionCounts().get(0).walkedFileCount()
                + summary.extensionOther().walkedFileCountOmitted()).isEqualTo(500);
        assertThat(summary.completenessNumerator()).isEqualTo(40);
        assertThat(summary.completenessDenominator()).isEqualTo(400);
    }

    @Test
    void nullListsNormalizeToEmptyRatherThanNpeingAtReadTime() {
        CensusSummary summary = new CensusSummary(0, 0, 0, 0, 0, true, false, null, null, null, null, null,
                null, null);

        assertThat(summary.extensionCounts()).isEmpty();
        assertThat(summary.extractorRows()).isEmpty();
        assertThat(summary.domainUnknownExtractors()).isEmpty();
    }

    @Test
    void negativeCountsAreRefused() {
        assertThatThrownBy(() -> new CensusSummary(-1, 0, 0, 0, 0, false, false, List.of(), null, List.of(),
                null, List.of(), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CensusSummary(0, 0, 0, -1, 0, false, false, List.of(), null, List.of(),
                null, List.of(), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CensusSummary.ExtensionCount(".java", -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CensusSummary.ExtensionCount(" ", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CensusSummary.Remainder(-1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> row(" ", 1, CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CensusSummary.ExtractorRow("alpha", 1, -1, "COMPLETED",
                CensusSummary.ExtractorRow.DOMAIN_MATCHED_NONZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
