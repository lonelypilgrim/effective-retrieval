package io.effective.retrieval.size;

/**
 * One validated row of the committed inventory: an exact size a tracked file must hold.
 *
 * <p>Exact, not a ceiling. {@code measured > pin} is growth and {@code measured < pin} is a stale
 * pin; only equality is green. Measured against 60 days of history, shrinks are 4 of 99 transitions
 * — so the stale-pin half costs about four one-line edits per two months, and buys the guarantee
 * that a decomposition cannot leave a slack pin behind.
 *
 * @param path reactor-root-relative path of the tracked file
 * @param metric which dimension this row pins
 * @param pin the exact expected value
 * @param note free text; the owning row or the reason. Never parsed.
 */
public record SizePin(String path, SizeMetric metric, int pin, String note) {

    /** Identity of a pin for duplicate detection: a file may carry each metric exactly once. */
    public String key() {
        return path + "\t" + metric;
    }
}
