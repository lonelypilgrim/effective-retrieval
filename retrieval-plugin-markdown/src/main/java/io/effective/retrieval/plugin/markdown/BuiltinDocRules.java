package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 161 (FR-018) — the narrow built-in path auto-detection rule set (the last classification
 * layer) and the ADR {@code ## Status} scan. Evaluated with the shared {@link AntPathMatcher}; first
 * match wins; an unmatched path → {@link DocKind#UNKNOWN}.
 */
final class BuiltinDocRules {

    /** One (pattern → kind) auto-detect rule. */
    record PathRule(AntPathMatcher matcher, DocKind kind) {
    }

    static final List<PathRule> RULES = List.of(
            rule("docs/adr/**", DocKind.ADR),
            rule("docs/decisions/**", DocKind.ADR),
            rule("docs/proposals/**", DocKind.PROPOSAL),
            rule("rfcs/**", DocKind.PROPOSAL),
            rule("docs/research/**", DocKind.RESEARCH),
            rule("docs/guides/**", DocKind.GUIDE),
            rule("docs/user-guide/**", DocKind.GUIDE),
            rule("docs/specs/**", DocKind.SPEC),
            rule("docs/wiki/**", DocKind.WIKI),
            // The AntPathMatcher's bare leading "**/" requires at least one path segment, so match BOTH
            // the top-level file and any nested module file explicitly.
            rule("CHANGELOG.md", DocKind.CHANGELOG),
            rule("**/CHANGELOG.md", DocKind.CHANGELOG),
            rule("README.md", DocKind.README),
            rule("**/README.md", DocKind.README),
            rule("docs/**/*.md", DocKind.GUIDE)); // catch-all (evaluated last).

    // A "## Status" / "# Status" heading followed (on a later line) by one of the recognized status
    // words. Case-insensitive; DOTALL so the status word can be on the following line.
    private static final Pattern STATUS_HEADING = Pattern.compile(
            "(?im)^#{1,3}\\s*status\\s*$");

    private BuiltinDocRules() {
    }

    private static PathRule rule(String pattern, DocKind kind) {
        return new PathRule(new AntPathMatcher(pattern), kind);
    }

    /** The first auto-detect rule whose pattern matches the relative path; {@link DocKind#UNKNOWN} otherwise. */
    static DocKind detectKind(String relativePath) {
        if (relativePath == null) {
            return DocKind.UNKNOWN;
        }
        for (PathRule rule : RULES) {
            if (rule.matcher().matches(relativePath)) {
                return rule.kind();
            }
        }
        return DocKind.UNKNOWN;
    }

    /**
     * Scan a Markdown body for a {@code ## Status} / {@code # Status} heading whose following text
     * contains a recognized status word (Accepted/Rejected/Superseded/Draft/Proposed, case-insensitive).
     * Returns the matching {@link DocStatus} or null. Covers MADR/Nygard ADR templates.
     */
    static DocStatus scanAdrStatus(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        Matcher heading = STATUS_HEADING.matcher(body);
        if (!heading.find()) {
            return null;
        }
        // Examine the text after the Status heading (up to the next blank-line boundary / next heading).
        String after = body.substring(heading.end());
        String window = after;
        int nextHeading = indexOfNextHeading(after);
        if (nextHeading >= 0) {
            window = after.substring(0, nextHeading);
        }
        String lower = window.toLowerCase(Locale.ROOT);
        // Order matters: check the more-specific words first (e.g. "superseded" before "...").
        if (lower.contains("superseded")) {
            return DocStatus.SUPERSEDED;
        }
        if (lower.contains("accepted")) {
            return DocStatus.ACCEPTED;
        }
        if (lower.contains("rejected")) {
            return DocStatus.REJECTED;
        }
        if (lower.contains("proposed")) {
            return DocStatus.PROPOSED;
        }
        if (lower.contains("draft")) {
            return DocStatus.DRAFT;
        }
        return null;
    }

    private static int indexOfNextHeading(String text) {
        Matcher m = Pattern.compile("(?m)^#{1,6}\\s").matcher(text);
        return m.find() ? m.start() : -1;
    }
}
