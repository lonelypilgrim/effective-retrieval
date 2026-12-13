package io.effective.retrieval.index.lucene;

import java.util.List;

/**
 * Feature 515 (FR-005) — the token near-miss rows plus whether a declared bound cut the read (then the
 * rows are the best among those read).
 *
 * @since 515
 */
public record TokenNearMissHits(List<TokenNearMissCandidate> rows, boolean truncated) {
    public TokenNearMissHits {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    static final TokenNearMissHits EMPTY = new TokenNearMissHits(List.of(), false);
}
