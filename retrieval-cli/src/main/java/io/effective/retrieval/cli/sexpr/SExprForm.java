package io.effective.retrieval.cli.sexpr;

import java.util.List;

/**
 * Feature 184: the parsed AST for the FLAT frozen grammar {@code (op target :key value …)}.
 *
 * <p>The grammar permits at most TWO leading bare-atom/string positionals after the op: the
 * {@code target}, and an optional {@code secondTarget} (the {@code to} endpoint used by
 * {@code trace}/{@code explain} as the 2nd CLI positional). The {@code trace} worked example expresses
 * {@code to} via the {@code :to} key; {@code explain} (whose frozen keys carry no {@code to}) expresses
 * it as the 2nd positional.
 *
 * @param op           the raw op token text (validated later against the frozen 8)
 * @param opCol        the 1-based column of the op token
 * @param target       the first non-key atom/string after the op, or {@code null} if absent
 * @param targetCol    the 1-based column of the target, or {@code null} if absent
 * @param secondTarget the optional second bare positional (the {@code to} endpoint), or {@code null}
 * @param secondTargetCol the 1-based column of the second positional, or {@code null}
 * @param keyValues    the {@code :key value} pairs in SOURCE ORDER (no last-wins reorder), so duplicate
 *                     detection is deterministic and compilation is stable (FR-012)
 */
public record SExprForm(String op, int opCol, String target, Integer targetCol,
                        String secondTarget, Integer secondTargetCol, List<KeyValue> keyValues) {

    public SExprForm {
        keyValues = List.copyOf(keyValues);
    }

    /**
     * One {@code :key value} pair with the source positions of both tokens.
     *
     * @param key      the key name with the leading {@code :} stripped
     * @param keyCol   the 1-based column of the {@code :}
     * @param value    the value (atom text or backtick-string content)
     * @param valueCol the 1-based column of the value token
     */
    public record KeyValue(String key, int keyCol, String value, int valueCol) {
    }
}
