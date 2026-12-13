package io.effective.retrieval.core.api.model;

import java.util.Objects;

public record Evidence(
        String producer,
        String sourcePath,
        Integer lineStart,
        Integer lineEnd,
        String snippet,
        String reason,
        Confidence confidence,
        EvidencePrecision precision
) {
    public Evidence {
        producer = required(producer, "producer");
        reason = required(reason, "reason");
        confidence = Objects.requireNonNull(confidence, "confidence");
        if (lineStart != null && lineEnd != null && lineEnd < lineStart) {
            throw new IllegalArgumentException("lineEnd must be >= lineStart");
        }
        // Feature 338 (FR-003): precision is DELIBERATELY not cross-checked against the line fields.
        // A fabricated whole-file placeholder and a genuine one-line span are both (1, 1); a
        // constructor that "validated" one against the other would be exactly the derivation this
        // feature exists to remove, and it would reject the honest FILE_LEVEL declarations of the
        // seven producers that hardcode a line they never located.
    }

    /**
     * Feature 338 (FR-002): the pre-338 seven-component shape, leaving {@code precision} unstated.
     *
     * <p>{@code null} precision means <em>this construction site did not state a locality
     * precision</em> — it does <strong>not</strong> mean "the location is unknown", and it is not a
     * default member. Renderers omit the key entirely rather than emitting a token, because omission
     * is not a claim and a token is.
     *
     * <p>This overload exists as a scope control, not as a compatibility obligation: the Principle II
     * pre-public rider owes no back-compat. It is measured: {@code EvidencePrecisionRosterTest} pins
     * the production total ({@code EXPECTED_TOTAL_SITES}), and the test side is several times that
     * again — a required eighth component would be roughly a thousand edits and would make this
     * feature's cost mechanical churn rather than honesty. The exact figures live in
     * {@code specs/338-evidence-precision-unserved/evidence.md} with the shas they were taken at;
     * they are deliberately NOT restated here, because a number copied into javadoc goes stale the
     * next time a site splits and this one already did, twice. The unwired remainder is held visible by the
     * exact-equality roster in {@code retrieval-size-guard} instead, which is what stops "unstated"
     * from quietly becoming permanent.
     */
    public Evidence(
            String producer,
            String sourcePath,
            Integer lineStart,
            Integer lineEnd,
            String snippet,
            String reason,
            Confidence confidence
    ) {
        this(producer, sourcePath, lineStart, lineEnd, snippet, reason, confidence, null);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
