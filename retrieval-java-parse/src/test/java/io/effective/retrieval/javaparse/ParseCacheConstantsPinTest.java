package io.effective.retrieval.javaparse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Feature 484 (research R4): the constants guard. {@link ParseService#RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED}
 * and {@link JavaParseSettings#DEFAULT_PARSE_CACHE_HEAP_SHARE} set how much heap the parse cache may
 * hold. Their values must come from the host measurements (research R6 and R7), never from a guess.
 *
 * <p>Until those runs landed, each method failed on purpose, so an unmeasured constant could not ship
 * on a green build. Tasks T030 and T032 replaced each {@code fail} with a literal pin of the measured
 * value.
 */
class ParseCacheConstantsPinTest {

    /**
     * T030: {@code ceil(max over 3 corpora × 2 arms × 2 readings)} = ceil(23.95) = 24, from
     * {@code specs/484-scan-resistant-parse-cache/measurements/retained-ratio.json}.
     */
    @Test
    void retainedRatioIsTheMeasuredValue() {
        assertEquals(24, ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED);
    }

    /**
     * Feature 486 (FR-008, TQ-012): the ratio for compacted trees must come from research R6's host
     * measurement, never from the ≈ 19 projection. T020 measured a largest reading of 17.767
     * (CAMEL 3.15.0, arm B), so the pin is 18; a change here needs a new measurement.
     */
    @Test
    void compactedRatioIsTheMeasuredValue() {
        assertEquals(18, ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED,
                "FR-008: the compacted ratio is research R6's measured ceiling (retained-ratio.json)");
    }

    /**
     * T032: the largest candidate passing every SC-003 and SC-004 bound, 0.4, from
     * {@code specs/484-scan-resistant-parse-cache/measurements/heap-share.json} ({@code selected}).
     */
    @Test
    void defaultShareIsTheMeasuredSelection() {
        assertEquals(0.4, JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
    }
}
