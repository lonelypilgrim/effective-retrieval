package io.effective.retrieval.core.api.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-009, SC-006) — {@link EvidenceSummary} emits a stated precision and omits the key
 * entirely when the producer stated none.
 *
 * <p><strong>Why these assert the map and not the JSON.</strong> {@code ResponseJson.stripEmpties}
 * already drops {@code null} and empty values, and its own comment records that consumers treat
 * {@code absent ≡ null ≡ empty}. So on the wire, {@code "precision": null} and a missing key are
 * indistinguishable — a cell written against post-compaction JSON would pass whether this mapper
 * omits the key or writes a null into it, which is exactly the distinction being tested. The map is
 * the only place the difference is observable.
 */
class EvidencePrecisionSerializationTest {

    private static Evidence with(EvidencePrecision precision) {
        return new Evidence("prod-1", "src/main/Service.java", 10, 20,
                "snippet", "reason", Confidence.EXACT, precision);
    }

    private static Evidence unstated() {
        return new Evidence("prod-1", "src/main/Service.java", 10, 20,
                "snippet", "reason", Confidence.EXACT);
    }

    /** No path and no lines — the shape a producer emits when it located nothing at all. */
    private static Evidence pathless() {
        return new Evidence("prod-1", null, null, null, null, "reason", Confidence.HEURISTIC);
    }

    @Test
    @DisplayName("TQ-007(a): a pathless item omits the key and is never defaulted to FILE_LEVEL")
    void aPathlessItemStatesNothingRatherThanClaimingFileLevel() {
        // The tempting bug this forbids: "no path, no lines — that's obviously file-level". It is
        // not. FILE_LEVEL asserts the fact is located WITHIN A KNOWN FILE, and this item does not
        // even name one. Silence is the only honest output, and it must survive the serializer
        // rather than being helpfully filled in.
        Map<String, Object> row = EvidenceSummary.fullList(List.of(pathless())).getFirst();

        assertThat(row)
                .as("a producer that located nothing must state nothing; FILE_LEVEL here would be a "
                        + "locality claim about a file the item never identified")
                .doesNotContainKey("precision");
        assertThat(pathless().precision())
                .as("and the record itself must not default the member either — the omission is a "
                        + "property of the value, not a rendering choice")
                .isNull();
    }

    // ---- fullList ----

    @Test
    @DisplayName("fullList emits the exact member name when the producer stated one")
    void fullListEmitsTheStatedMember() {
        for (EvidencePrecision member : EvidencePrecision.values()) {
            Map<String, Object> row = EvidenceSummary.fullList(List.of(with(member))).getFirst();

            assertThat(row).containsEntry("precision", member.name());
        }
    }

    @Test
    @DisplayName("fullList omits the key entirely when nothing was stated")
    void fullListOmitsTheKeyWhenUnstated() {
        Map<String, Object> row = EvidenceSummary.fullList(List.of(unstated())).getFirst();

        assertThat(row)
                .as("an absent key says 'this producer made no locality claim'; a null-valued key "
                        + "would say the same thing less clearly, and a default member would be a "
                        + "claim nobody made")
                .doesNotContainKey("precision");
    }

    @Test
    @DisplayName("fullList leaves every other key untouched")
    void fullListChangesNothingElse() {
        Map<String, Object> stated = EvidenceSummary.fullList(
                List.of(with(EvidencePrecision.FILE_LEVEL))).getFirst();
        Map<String, Object> unstated = EvidenceSummary.fullList(List.of(unstated())).getFirst();

        assertThat(stated)
                .containsEntry("producer", "prod-1")
                .containsEntry("sourcePath", "src/main/Service.java")
                .containsEntry("lineStart", 10)
                .containsEntry("lineEnd", 20)
                .containsEntry("snippet", "snippet")
                .containsEntry("reason", "reason")
                .containsEntry("confidence", "EXACT");
        assertThat(stated.keySet())
                .as("the two shapes must differ by exactly one key")
                .containsAll(unstated.keySet())
                .hasSize(unstated.keySet().size() + 1);
    }

    // ---- primary (of) ----

    @Test
    @DisplayName("the primary summary emits the exact member name when stated")
    void primaryEmitsTheStatedMember() {
        Map<String, Object> summary = EvidenceSummary.of(List.of(with(EvidencePrecision.PARTIAL_LINE)));

        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) summary.get("primary");
        assertThat(primary).containsEntry("precision", "PARTIAL_LINE");
    }

    @Test
    @DisplayName("the primary summary omits the key when nothing was stated")
    void primaryOmitsTheKeyWhenUnstated() {
        Map<String, Object> summary = EvidenceSummary.of(List.of(unstated()));

        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) summary.get("primary");
        assertThat(primary).doesNotContainKey("precision");
    }

    @Test
    @DisplayName("a fabricated placeholder and a genuine one-line span are distinguishable (SC-001)")
    void aFabricatedPlaceholderIsDistinguishableFromAGenuineOneLineSpan() {
        // Every component but precision is identical. This is the pair the feature exists for: today
        // an agent sees the same object twice and must trust both equally.
        Evidence fabricated = new Evidence("prod-1", "src/main/Struts.java", 1, 1,
                null, "reason", Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        Evidence genuine = new Evidence("prod-1", "src/main/Struts.java", 1, 1,
                null, "reason", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);

        Map<String, Object> fabricatedRow = EvidenceSummary.fullList(List.of(fabricated)).getFirst();
        Map<String, Object> genuineRow = EvidenceSummary.fullList(List.of(genuine)).getFirst();

        assertThat(fabricatedRow).containsEntry("precision", "FILE_LEVEL");
        assertThat(genuineRow).containsEntry("precision", "EXACT_RANGE");
        assertThat(fabricatedRow.get("lineStart")).isEqualTo(genuineRow.get("lineStart"));
        assertThat(fabricatedRow.get("lineEnd")).isEqualTo(genuineRow.get("lineEnd"));
        assertThat(fabricatedRow.get("confidence")).isEqualTo(genuineRow.get("confidence"));
    }
}
