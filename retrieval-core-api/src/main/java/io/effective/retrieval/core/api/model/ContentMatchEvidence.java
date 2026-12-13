package io.effective.retrieval.core.api.model;

import java.util.Objects;

/**
 * Feature 146/148: per-result evidence for a {@link MatchPhase#CONTENT} match on a structured content
 * entity — the {@link ContentMatchRole role} the matched artifact has to the entity, the
 * {@code matchedTable} value the role is relative to, and optional plugin-published source status.
 *
 * <p>On a multi-token hit the role is <b>defines-dominant</b> (FR-003a): if any matched token is
 * defined by the artifact the role is {@link ContentMatchRole#DEFINES} and {@code matchedTable} is the
 * deciding (defining) token; otherwise {@link ContentMatchRole#REFERENCES} and {@code matchedTable} is
 * the first matched token. {@code matchedTable} is surfaced so the label is interpretable on a page
 * where different results matched on different tokens.
 */
public record ContentMatchEvidence(ContentMatchRole role, String matchedTable, ContentSourceStatus sourceStatus) {
    public ContentMatchEvidence(ContentMatchRole role, String matchedTable) {
        this(role, matchedTable, ContentSourceStatus.UNSPECIFIED);
    }

    public ContentMatchEvidence {
        role = Objects.requireNonNull(role, "role");
        sourceStatus = Objects.requireNonNullElse(sourceStatus, ContentSourceStatus.UNSPECIFIED);
        if (matchedTable == null || matchedTable.isBlank()) {
            throw new IllegalArgumentException("matchedTable is required");
        }
        matchedTable = matchedTable.trim();
    }
}
