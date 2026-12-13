package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 383 (FR-006/FR-007, SC-009) — how many bound projects the server may retain.
 *
 * <p><b>Why the measured ladder is NOT the answer.</b> The two-arm experiment
 * ({@code reports/ER-DEFECT-bind-cache-oom.md}) found a 4 GB heap surviving 4 distinct
 * camel-scale binds, 8 GB surviving 8, and 16 GB surviving 15. That is the ladder of
 * <b>deaths</b> — the count at which the process was already exhausted; arm A sat at 4,339 MB RSS
 * on a 4 GB heap holding four services and died building the fifth. A capacity equal to those
 * counts would park the server permanently on that cliff. Retained entries therefore get at most
 * half the heap, leaving room for the incoming project: {@code clamp(2, maxMemory / 2 GiB, 8)}.
 * At 4 GB that is <b>2</b>, not 4.
 *
 * <p><b>Why this is a pure function.</b> Resolution reads no environment and writes no log, so
 * SC-009's five-heap table is a table here instead of five forked JVMs, and the rejection is
 * returned as a value rather than emitted as a side effect the caller must intercept.
 */
class BoundProjectCapacityTest {

    private static final long GIB = 1024L * 1024L * 1024L;

    @ParameterizedTest(name = "{0} GiB heap -> capacity {1}")
    @CsvSource({
            "1, 2",   // floor wins; below ~4 GiB no capacity saves a camel-scale workload
            "4, 2",   // measured death threshold was 5 — half the heap, not the whole cliff
            "8, 4",   // measured 9
            "16, 8",  // measured 16
            "64, 8",  // ceiling wins; unmeasured territory, so err low
    })
    void derived_default_scales_with_the_heap_and_is_clamped_at_both_ends(int heapGib, int expected) {
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(null, heapGib * GIB);

        assertThat(resolved.capacity()).isEqualTo(expected);
        assertThat(resolved.rejection())
                .as("no override was supplied, so there is nothing to reject")
                .isEmpty();
    }

    @Test
    void the_heap_signal_is_a_byte_count_not_an_Xmx_label() {
        // A real runtime reports slightly LESS than the -Xmx flag, so a rule keyed to flag names
        // would be asserting HotSpot's bookkeeping rather than this formula. Just under 8 GiB must
        // still land on the 4 GiB band's answer, not on 8 GiB's.
        BoundProjectCapacity.Resolved justUnder = BoundProjectCapacity.resolve(null, 8 * GIB - 1);
        BoundProjectCapacity.Resolved exactly = BoundProjectCapacity.resolve(null, 8 * GIB);

        assertThat(justUnder.capacity()).isEqualTo(3);
        assertThat(exactly.capacity()).isEqualTo(4);
    }

    @ParameterizedTest(name = "override \"{0}\" is rejected")
    @ValueSource(strings = {"abc", "0", "-1", "1", "2.5", "9999999999999999999"})
    void a_rejected_override_falls_back_to_the_derived_default_and_names_itself(String override) {
        // "1" is the interesting member: well-formed, parseable, and still refused, because FR-007's
        // floor of 2 binds a valid number as much as it binds nonsense. A capacity of 1 satisfies
        // the bound while destroying the alternation the cache exists to serve (US2).
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(override, 8 * GIB);

        assertThat(resolved.capacity())
                .as("FR-007: a rejected override falls back — it never disables the bound")
                .isEqualTo(4);
        assertThat(resolved.rejection())
                .as("FR-007: the operator who mistyped it must be told, not silently overridden")
                .isPresent();
        assertThat(resolved.rejection().orElseThrow())
                .as("the diagnostic names the offending value AND the capacity used instead")
                .contains(override.trim())
                .contains("4");
    }

    @ParameterizedTest(name = "override [{0}] is treated as absent")
    @ValueSource(strings = {"", "   "})
    void a_blank_override_is_absent_rather_than_a_mistake(String blank) {
        // A deliberate decision, not an accident of parsing. `VAR=` is how a shell CLEARS a
        // variable, and an operator who has cleared it has configured nothing wrong; warning on it
        // would put a spurious line in the log of every correctly-configured server. The cost of
        // the other reading — someone typed `VAR=` meaning to set a number and hears nothing — is
        // small and self-evident at the point of typing. An unset variable arrives as null and is
        // handled identically.
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(blank, 4 * GIB);

        assertThat(resolved.capacity()).isEqualTo(2);
        assertThat(resolved.rejection())
                .as("a cleared variable is a configuration, not a mistake")
                .isEmpty();
    }

    @Test
    void an_unset_override_is_absent() {
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(null, 4 * GIB);

        assertThat(resolved.capacity()).isEqualTo(2);
        assertThat(resolved.rejection()).isEmpty();
    }

    @ParameterizedTest(name = "override {0} is honoured")
    @CsvSource({"2, 2", "3, 3", "16, 16", "64, 64"})
    void an_override_at_or_above_the_floor_is_honoured_including_above_the_ceiling(
            String override, int expected) {
        // C12a. The ceiling of 8 constrains the DERIVED DEFAULT, which is a guess made without
        // knowing the workload. An operator passing 16 has measured something; refusing it would be
        // the tool overruling evidence with a judgement.
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(override, 4 * GIB);

        assertThat(resolved.capacity()).isEqualTo(expected);
        assertThat(resolved.rejection()).isEmpty();
    }

    @Test
    void resolution_is_pure_and_repeatable() {
        // C9. The whole reason the SC-009 table above can exist as a unit test.
        BoundProjectCapacity.Resolved first = BoundProjectCapacity.resolve("abc", 16 * GIB);
        BoundProjectCapacity.Resolved second = BoundProjectCapacity.resolve("abc", 16 * GIB);

        assertThat(second.capacity()).isEqualTo(first.capacity());
        assertThat(second.rejection()).isEqualTo(first.rejection());
    }

    @Test
    void a_nonsensical_heap_reading_still_yields_a_usable_capacity() {
        // Runtime.maxMemory() returns Long.MAX_VALUE when the heap is unbounded, and a hostile or
        // stubbed value must not produce a zero or negative capacity that would make every bind a
        // miss (or worse, throw during server construction).
        assertThat(BoundProjectCapacity.resolve(null, Long.MAX_VALUE).capacity()).isEqualTo(8);
        assertThat(BoundProjectCapacity.resolve(null, 0L).capacity()).isEqualTo(2);
        assertThat(BoundProjectCapacity.resolve(null, -1L).capacity()).isEqualTo(2);
    }
}
