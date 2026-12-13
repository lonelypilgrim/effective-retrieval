package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (T027, FR-017) — link-type validation after the format pattern was precompiled.
 *
 * <p>{@code Pattern.matches(regex, input)} compiles the regex on every call, and {@code Link} is
 * constructed once per edge: the 2026-08-16 investigation's 8 GiB heap dump was dominated by
 * {@code Pattern.matches} inside {@code Link.<init>} during role assignment, at 800k links on camel.
 * Precompiling is a pure allocation change, so the value of this test is that the ACCEPT and REJECT
 * sets are unchanged — a precompiled pattern that quietly differs (a missing anchor, say) would
 * accept malformed link types forever.
 */
class LinkTypeValidationTest {

    @Test
    void acceptsTheNamespacedLowerCaseForms() {
        for (String type : List.of("calls", "declares", "web.routes_to", "lexical.binds_class",
                "doc.contains", "a", "a.b.c.d", "x1.y2_z3")) {
            assertThat(link(type).type()).isEqualTo(type);
        }
    }

    @Test
    void rejectsTheFormsTheFormatHasAlwaysRejected() {
        for (String type : List.of("Calls", "web-routes", "web..routes", ".calls", "calls.",
                "1calls", "web.Routes", "web routes", "")) {
            assertThatThrownBy(() -> link(type))
                    .as("link type %s", type)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void surroundingWhitespaceIsTrimmedBeforeValidationRatherThanRejected() {
        // Pinned because it surprised this test's first draft: requireLinkType runs the shared
        // required() helper, which TRIMS, so " calls " is a valid link type that normalises to
        // "calls". That is the pre-347 contract and the precompiled pattern must not change it.
        assertThat(link(" calls ").type()).isEqualTo("calls");
    }

    @Test
    void theMatchIsWholeStringNotASubstring() {
        // The precompiled path uses matcher().matches(), which anchors. If it had been written with
        // find(), every one of these would be accepted and the format would be decorative.
        for (String type : List.of("calls\nEXTRA", "EXTRA\ncalls", "web.routes_to!")) {
            assertThatThrownBy(() -> link(type))
                    .as("link type %s must not match as a substring", type)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ===== Feature 455 (FR-004): the allocation-free scan accepts exactly the language of the old pattern =====

    /** The pre-455 implementation, kept here as the oracle: trim, then the whole-string pattern. */
    private static final java.util.regex.Pattern ORACLE =
            java.util.regex.Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
    private static final String REJECTED = "link type must be a namespaced lower-case value without hyphens: ";
    private static final char[] ALPHABET = {'a', 'z', '0', '9', '_', '.', 'A', '-', ' ', 'é'};

    @Test
    void theScanAcceptsExactlyTheOraclesLanguageUpToLengthFive() {
        List<String> inputs = new java.util.ArrayList<>();
        inputs.add("");
        for (int length = 1; length <= 5; length++) {
            enumerate(new char[length], 0, inputs);
        }
        assertThat(inputs).hasSize(111_111);
        int accepted = 0;
        for (String input : inputs) {
            String trimmed = input.trim();
            if (!trimmed.isEmpty() && ORACLE.matcher(trimmed).matches()) {
                assertThat(link(input).type()).as("accepted %s", input).isEqualTo(trimmed);
                accepted++;
            } else if (trimmed.isEmpty()) {
                assertThatThrownBy(() -> link(input)).as("blank %s", input)
                        .isInstanceOf(IllegalArgumentException.class).hasMessage("link type is required");
            } else {
                assertThatThrownBy(() -> link(input)).as("rejected %s", input)
                        .isInstanceOf(IllegalArgumentException.class).hasMessage(REJECTED + input);
            }
        }
        assertThat(accepted).as("the enumeration exercises the accept side").isGreaterThan(1_000);
    }

    @Test
    void everyCharAgreesWithTheOracleAtASegmentStartAndInsideASegment() {
        // The enumeration's alphabet has no character just outside a range boundary ('`', '{', '/', ':'), so an
        // off-by-one widening of a range would survive it. This sweeps every char in the three automaton states.
        int checked = 0;
        for (int code = 0; code <= Character.MAX_VALUE; code++) {
            char c = (char) code;
            for (String prefix : List.of("", "a", "a.")) {
                String input = prefix + c;
                String trimmed = input.trim();
                boolean expected = !trimmed.isEmpty() && ORACLE.matcher(trimmed).matches();
                boolean actual;
                try {
                    actual = link(input).type().equals(trimmed);
                } catch (IllegalArgumentException rejected) {
                    actual = false;
                }
                assertThat(actual).as("char U+%04X after \"%s\"", code, prefix).isEqualTo(expected);
                checked++;
            }
        }
        assertThat(checked).isEqualTo(3 * 65_536);
    }

    @Test
    void aNullTypeIsStillRequired() {
        assertThatThrownBy(() -> link(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("link type is required");
    }

    @Test
    void rejectionMessagesCarryTheUntrimmedValue() {
        for (String type : List.of("web-routes", "calls\nEXTRA", "Calls", " a..b ", "a.", ".a", "é")) {
            assertThatThrownBy(() -> link(type)).as("link type %s", type)
                    .isInstanceOf(IllegalArgumentException.class).hasMessage(REJECTED + type);
        }
    }

    private static void enumerate(char[] buffer, int position, List<String> out) {
        if (position == buffer.length) {
            out.add(new String(buffer));
            return;
        }
        for (char c : ALPHABET) {
            buffer[position] = c;
            enumerate(buffer, position + 1, out);
        }
    }

    private static Link link(String type) {
        return new Link("id:" + type, "java.class:A", "java.class:B", type, Confidence.EXACT,
                "reason", java.util.Map.of(), "producer", "gen",
                List.of(new Evidence("producer", "A.java", 1, 1, "s", "r", Confidence.EXACT,
                        EvidencePrecision.EXACT_RANGE)));
    }
}
