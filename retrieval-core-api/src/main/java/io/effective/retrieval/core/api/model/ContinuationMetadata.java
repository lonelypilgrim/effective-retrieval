package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Cursor and follow-up guidance for a paged agent response.
 *
 * @param omittedQueryCharacters feature 386 (FR-005): CODE POINTS of query text withheld from the
 *        {@code followupQuery} echo, or {@code null} when nothing was withheld. Code points rather
 *        than UTF-16 units, so a supplementary-plane query reports half its Java string length. The
 *        echo is all-or-nothing — a truncated query inside a field formatted as a command would be a
 *        WRONG command, since the query is folded into the cursor fingerprint — so when this is
 *        present it equals the whole query length and {@code followupQuery} names the query
 *        symbolically instead. Deliberately a nullable {@code Integer} and never {@code 0}: the response
 *        serializer strips {@code null} but preserves {@code 0} as a number, so a zero default would
 *        append a key to every unclipped response and change bytes this feature must leave alone.
 */
public record ContinuationMetadata(
        String cursor,
        int offset,
        String followupQuery,
        List<String> narrowingHints,
        boolean hasMore,
        List<String> diagnostics,
        Integer omittedQueryCharacters
) {
    public ContinuationMetadata {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be non-negative");
        }
        cursor = blankToNull(cursor);
        followupQuery = blankToNull(followupQuery);
        narrowingHints = List.copyOf(narrowingHints == null ? List.of() : narrowingHints);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if (hasMore && cursor == null && followupQuery == null) {
            throw new IllegalArgumentException("hasMore requires cursor or followupQuery");
        }
        if (omittedQueryCharacters != null) {
            if (omittedQueryCharacters < 1) {
                throw new IllegalArgumentException(
                        "a clip that omitted nothing did not fire; omittedQueryCharacters must be >= 1 but was "
                                + omittedQueryCharacters);
            }
            if (followupQuery == null) {
                throw new IllegalArgumentException(
                        "omittedQueryCharacters describes text removed from followupQuery, which is absent");
            }
        }
    }

    /**
     * The pre-386 arity, delegating with no clip recorded.
     *
     * <p>Kept so the four production construction sites that cannot clip -- impact, trace, flow
     * explanation and structural search -- are untouched by this feature. Only the agent search read
     * model passes the seventh argument.
     */
    public ContinuationMetadata(String cursor, int offset, String followupQuery,
            List<String> narrowingHints, boolean hasMore, List<String> diagnostics) {
        this(cursor, offset, followupQuery, narrowingHints, hasMore, diagnostics, null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
