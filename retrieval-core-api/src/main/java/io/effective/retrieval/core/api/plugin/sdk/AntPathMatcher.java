package io.effective.retrieval.core.api.plugin.sdk;

import java.util.regex.Pattern;

/**
 * Ant-style path/glob matcher (subset of Spring's {@code AntPathMatcher} /
 * Spring Security's {@code AntPathRequestMatcher}) for matching slash-delimited
 * paths such as {@code security.rule.pattern} or {@code struts.action.path}
 * against configured glob patterns.
 *
 * <p>Promoted verbatim to the 041 plugin SDK from spring-security's
 * package-private {@code AntUrlPatternMatcher} (Phase C D3: "single consumer
 * today; promote to the 041 SDK if a second plugin needs it"). Feature 070
 * (struts action-path resolution) is the second consumer. Glob and empty-string
 * semantics are unchanged from the spring-security original so existing consumers
 * keep identical behavior.
 *
 * <p><strong>Note on empty-string matching:</strong> this matcher accepts the
 * empty string against {@code /**} (matching anything including empty), whereas
 * Spring Security's {@code AntPathRequestMatcher} returns {@code false} for empty
 * input. The deviation is intentional and preserved for back-compat with the
 * spring-security consumer; new consumers that must reject empty input should
 * guard it before calling (e.g. struts path resolution skips blank action paths).
 *
 * <p>Glob semantics:
 * <ul>
 *   <li>{@code ?} matches any single character except {@code /}
 *   <li>{@code *} matches zero or more characters except {@code /}
 *   <li>{@code **} matches zero or more path segments (including {@code /})
 *   <li>Everything else matches literally (regex-escaped).
 * </ul>
 *
 * <p>Patterns are compiled once and reused. Match is anchored (full path).
 *
 * @since 070 (promoted from spring-security, originally Phase C / feature 043)
 */
public final class AntPathMatcher {

    private final Pattern compiled;
    private final String antPattern;

    public AntPathMatcher(String antPattern) {
        if (antPattern == null) {
            throw new IllegalArgumentException("antPattern must not be null");
        }
        this.antPattern = antPattern;
        this.compiled = Pattern.compile(toRegex(antPattern));
    }

    /**
     * The glob this matcher was constructed from, verbatim — never the compiled regex.
     *
     * <p>Feature 317 (research D2): the source string was previously discarded, so a
     * {@link FileSelector} could report <em>that</em> a path was excluded but not <em>which glob</em>
     * excluded it, which is exactly what a query-time exclusion diagnostic has to name. Retaining it
     * here rather than as a parallel list on {@code FileSelector} is deliberate: {@code
     * FileSelector.compile} filters blank patterns, so a parallel list would have to reproduce that
     * filter to stay index-aligned and could silently desync.
     *
     * @since 317
     */
    public String pattern() {
        return antPattern;
    }

    public boolean matches(String path) {
        if (path == null) {
            return false;
        }
        return compiled.matcher(path).matches();
    }

    /**
     * Translate an Ant glob to a Java regex. Handles ** before * before ?
     * to avoid ambiguity (** must be substituted as a single unit first).
     */
    private static String toRegex(String antPattern) {
        StringBuilder regex = new StringBuilder("^");
        int i = 0;
        int len = antPattern.length();
        while (i < len) {
            char c = antPattern.charAt(i);
            // Recognize "/**" with the leading slash as part of the unit so the
            // base path matches without a trailing slash too:
            //   "/admin/**"  →  "^/admin(?:/.*)?$"  matches "/admin", "/admin/x"
            //   "/admin/**/" →  "^/admin(?:/.*)?/"  preserves trailing slash
            if (c == '/' && i + 2 < len
                    && antPattern.charAt(i + 1) == '*' && antPattern.charAt(i + 2) == '*') {
                boolean atEnd = (i + 3 == len);
                boolean midSlash = (i + 3 < len && antPattern.charAt(i + 3) == '/');
                if (atEnd) {
                    regex.append("(?:/.*)?");
                    i += 3;
                    continue;
                } else if (midSlash) {
                    regex.append("(?:/.*)?/");
                    i += 4;
                    continue;
                }
                // Fallthrough: weird "/**xyz" — treat `/` as literal and continue.
            }
            if (c == '*' && i + 1 < len && antPattern.charAt(i + 1) == '*') {
                // Bare "**" not preceded by / — matches anything including slashes.
                regex.append(".*");
                i += 2;
            } else if (c == '*') {
                // Single * — zero or more chars within a segment (no /).
                regex.append("[^/]*");
                i++;
            } else if (c == '?') {
                // ? — single char, not /.
                regex.append("[^/]");
                i++;
            } else if ("\\.[]{}()+-^$|".indexOf(c) >= 0) {
                // Escape regex metacharacters.
                regex.append('\\').append(c);
                i++;
            } else {
                regex.append(c);
                i++;
            }
        }
        regex.append('$');
        return regex.toString();
    }
}
