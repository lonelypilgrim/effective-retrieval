package io.effective.retrieval.mcp.trace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-002b): the digest supports EQUALITY without writing any value.
 *
 * <p>Key-order stability is the load-bearing property. The repeat-call count groups by digest, so a
 * digest that varied with client JSON key order would report duplicates as distinct and hand
 * Empryo rank 7 a number that measures serialization order rather than agent behaviour.
 */
class ArgumentDigestTest {

    @Test
    void identicalArgumentsInDifferentKeyOrderProduceTheSameDigest() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("query", "savePatient");
        first.put("maxResults", 25);
        first.put("include", List.of("a", "b"));

        Map<String, Object> second = new LinkedHashMap<>();
        second.put("include", List.of("a", "b"));
        second.put("maxResults", 25);
        second.put("query", "savePatient");

        assertThat(ArgumentDigest.of(first)).isEqualTo(ArgumentDigest.of(second));
    }

    @Test
    void nestedKeyOrderAlsoCollides() {
        Map<String, Object> nestedA = new LinkedHashMap<>();
        nestedA.put("x", 1);
        nestedA.put("y", 2);
        Map<String, Object> nestedB = new LinkedHashMap<>();
        nestedB.put("y", 2);
        nestedB.put("x", 1);

        assertThat(ArgumentDigest.of(Map.of("include", nestedA)))
                .isEqualTo(ArgumentDigest.of(Map.of("include", nestedB)));
    }

    @Test
    void aChangedValueFlipsTheDigest() {
        String before = ArgumentDigest.of(Map.of("query", "savePatient"));
        String after = ArgumentDigest.of(Map.of("query", "savePatients"));

        assertThat(after).isNotEqualTo(before);
    }

    @Test
    void aChangedKeyFlipsTheDigest() {
        assertThat(ArgumentDigest.of(Map.of("query", "x")))
                .isNotEqualTo(ArgumentDigest.of(Map.of("pathGlob", "x")));
    }

    @Test
    void typesAreDistinguishedSoStringOneAndNumberOneDiffer() {
        assertThat(ArgumentDigest.of(Map.of("maxResults", "1")))
                .isNotEqualTo(ArgumentDigest.of(Map.of("maxResults", 1)));
    }

    @Test
    void listOrderIsSignificant() {
        assertThat(ArgumentDigest.of(Map.of("include", List.of("a", "b"))))
                .isNotEqualTo(ArgumentDigest.of(Map.of("include", List.of("b", "a"))));
    }

    @Test
    void theDigestIsExactlyThirtyTwoLowercaseHexCharacters() {
        String digest = ArgumentDigest.of(Map.of("query", "savePatient"));

        assertThat(digest).hasSize(ArgumentDigest.HEX_LENGTH);
        assertThat(digest).matches("[0-9a-f]{32}");
    }

    @Test
    void emptyAndNullArgumentsAgreeAndStillProduceAWellFormedDigest() {
        String empty = ArgumentDigest.of(Map.of());

        assertThat(empty).matches("[0-9a-f]{32}");
        assertThat(ArgumentDigest.of(null)).isEqualTo(empty);
    }

    @Test
    void anEnormousValueIsBoundedAndStillYieldsAWellFormedDigest() {
        // FR-002d: depth and breadth caps do not bound TOTAL work -- one huge string slips through
        // every structural cap. The diff gate caught this; the walk now stops at a size ceiling.
        String huge = "a".repeat(ArgumentDigest.MAX_CANONICAL_CHARS * 4);

        String digest = ArgumentDigest.of(Map.of("query", huge));

        assertThat(digest).matches("[0-9a-f]{32}");
    }

    @Test
    void twoOversizeValuesOfEQUALLengthDifferingOnlyPastTheCapStillDiffer() {
        // The case that actually matters, and the one the first version of this test missed: it
        // compared `base` with `base + "b"` -- DIFFERENT lengths, which the length prefix alone
        // already separated, so it passed with or without the whole-value hash. Equal-length values
        // sharing the bounded prefix are the real collision: two stack traces with the same
        // framework preamble would be counted as a repeat call, inflating the number Empryo rank 7
        // will size single-flight from. Deleting the hash from ArgumentDigest breaks THIS test.
        String prefix = "a".repeat(ArgumentShaper.MAX_VALUE_CHARS);
        String first = prefix + "0123456789";
        String second = prefix + "9876543210";
        assertThat(first).hasSameSizeAs(second);

        assertThat(ArgumentDigest.of(Map.of("query", first)))
                .isNotEqualTo(ArgumentDigest.of(Map.of("query", second)));
    }

    @Test
    void twoOversizeValuesOfDifferentLengthAlsoDiffer() {
        String base = "a".repeat(ArgumentShaper.MAX_VALUE_CHARS + 10);

        assertThat(ArgumentDigest.of(Map.of("query", base)))
                .isNotEqualTo(ArgumentDigest.of(Map.of("query", base + "b")));
    }

    @Test
    void aDeeplyNestedGraphTerminatesWithinTheBound() {
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("leaf", "v");
        for (int i = 0; i < 200; i++) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("k" + i, current);
            current = wrapper;
        }

        assertThat(ArgumentDigest.of(current)).matches("[0-9a-f]{32}");
    }

    @Test
    void aSpreadOfMidSizeValuesReportsTheCanonicalBound() {
        Map<String, Object> arguments = new LinkedHashMap<>();
        java.util.List<String> values = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            values.add("v".repeat(1000) + i);
        }
        arguments.put("include", values);

        ArgumentDigest.Result result = ArgumentDigest.boundedOf(arguments);

        assertThat(result.bounded())
                .as("no per-value cap fires here; only the total canonical ceiling does")
                .isTrue();
        assertThat(result.digest()).matches("[0-9a-f]{32}");
    }

    @Test
    void anOrdinaryArgumentSetReportsNoBound() {
        assertThat(ArgumentDigest.boundedOf(Map.of("query", "savePatient")).bounded()).isFalse();
    }

    @Test
    void theDigestDoesNotContainTheValueItCovers() {
        // Not a privacy proof -- the spec says plainly that the digest is not anonymization. It is
        // the narrower guarantee this feature does make: the value is not WRITTEN.
        String digest = ArgumentDigest.of(Map.of("query", "com.acme.PatientService"));

        assertThat(digest).doesNotContain("acme").doesNotContain("Patient");
    }
}
