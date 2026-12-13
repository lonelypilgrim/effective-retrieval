package io.effective.retrieval.plugin.spring;

/**
 * Feature 522 (FR-002, plan D4) — the ONE path normalisation both sides of a native Feign rendezvous go
 * through: a {@code @RequestLine} path token on the client side, and every stored {@code urlPatterns} entry of
 * a route endpoint (JAX-RS, Spring or any other) on the server side. A rule applied to one side only is a
 * silent miss, so there is deliberately no second implementation.
 *
 * <p>The steps, in order:
 * <ol>
 *   <li>cut at the first {@code ?} (a {@code {?q}} template therefore leaves an unclosed {@code {}, which no
 *       endpoint shares: a precision-safe limit);</li>
 *   <li>prefix {@code /} when absent;</li>
 *   <li>collapse runs of {@code /};</li>
 *   <li>drop a trailing {@code /}, except for the root;</li>
 *   <li>rewrite each {@code {...}} as {@code {}} by brace DEPTH, so a JAX-RS regex variable such as
 *       {@code {id: [0-9]{1,3}}} is one variable. An unbalanced {@code {} is left as written.</li>
 * </ol>
 * Comparison is otherwise character for character, so {@code {}} never equals a literal segment.
 */
final class FeignPaths {

    private FeignPaths() {
    }

    static String normalise(String raw) {
        String path = raw == null ? "" : raw;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        path = collapseSlashes(path);
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return eraseVariables(path);
    }

    private static String collapseSlashes(String path) {
        StringBuilder out = new StringBuilder(path.length());
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '/' && out.length() > 0 && out.charAt(out.length() - 1) == '/') {
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String eraseVariables(String path) {
        StringBuilder out = new StringBuilder(path.length());
        int i = 0;
        while (i < path.length()) {
            char c = path.charAt(i);
            if (c != '{') {
                out.append(c);
                i++;
                continue;
            }
            int close = matchingBrace(path, i);
            if (close < 0) {
                out.append(path, i, path.length()); // unbalanced: keep as written
                break;
            }
            out.append("{}");
            i = close + 1;
        }
        return out.toString();
    }

    /** The index of the '}' closing the '{' at {@code open}, by depth; -1 when it never closes. */
    private static int matchingBrace(String path, int open) {
        int depth = 0;
        for (int i = open; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
