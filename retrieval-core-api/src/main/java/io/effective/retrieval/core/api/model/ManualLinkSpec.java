package io.effective.retrieval.core.api.model;

/**
 * Feature 101: a raw, pre-resolution operator-declared manual-link entry parsed from a
 * {@code manualLinks} YAML mapping in {@code retrieval-profile.yml}. It is NOT a {@link Link}:
 * a {@code Link} cannot be built before both endpoints resolve against the post-dedup artifact
 * set and the run {@code generationId} is in scope (see {@code Link.java}).
 *
 * <p>The record is deliberately PERMISSIVE: it stores the four strings (null → {@code ""}, all
 * TRIMMED) and performs NO semantic validation. Every semantic check (blank/self/rationale/type/
 * membership) is the indexing emitter's job so each problem becomes a named {@code manual_link.*}
 * diagnostic, never a thrown exception that would abort a recoverable profile parse.
 */
public record ManualLinkSpec(String from, String to, String type, String rationale) {
    public ManualLinkSpec {
        from = trim(from);
        to = trim(to);
        type = trim(type);
        rationale = trim(rationale);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
