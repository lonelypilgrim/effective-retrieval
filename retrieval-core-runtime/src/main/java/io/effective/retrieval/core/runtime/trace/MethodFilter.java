package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import java.util.Locale;

/**
 * Feature 169 (FR-009, research.md Q3) — the optional {@code method} disambiguator. Verb-token-first
 * precedence: a value matching a known HTTP verb (GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS,
 * case-insensitive) is an HTTP-verb filter; otherwise it is a handler-Java-method-name filter. An empty
 * {@code httpMethods} set means "all verbs" and MATCHES any verb filter (with an all-verbs reason).
 */
final class MethodFilter {

    private final String value;
    private final boolean verb;

    private MethodFilter(String value, boolean verb) {
        this.value = value;
        this.verb = verb;
    }

    /** Null when no filter was supplied. */
    static MethodFilter parse(String method) {
        if (method == null || method.isBlank()) {
            return null;
        }
        String trimmed = method.trim();
        boolean isVerb = EntrypointTraceReadModel.HTTP_VERBS.contains(trimmed.toUpperCase(Locale.ROOT));
        return new MethodFilter(trimmed, isVerb);
    }

    String value() {
        return value;
    }

    boolean verb() {
        return verb;
    }

    MatchVerdict matches(Artifact entrypoint, List<String> httpMethods, TraceHop handler) {
        if (verb) {
            if (httpMethods.isEmpty()) {
                // Empty httpMethods = all verbs: matches, flagged so the caller emits all_verbs_match.
                return new MatchVerdict(true, true);
            }
            boolean contained = httpMethods.stream().anyMatch(m -> m.equalsIgnoreCase(value));
            return new MatchVerdict(contained, false);
        }
        // Handler-Java-method-name filter: match against the resolved handler's name (its id tail).
        if (handler == null) {
            return new MatchVerdict(false, false);
        }
        String handlerName = methodName(handler.artifactId());
        return new MatchVerdict(handlerName.equalsIgnoreCase(value), false);
    }

    private static String methodName(String artifactId) {
        String tail = artifactId;
        int colon = tail.indexOf(':');
        if (colon >= 0) {
            tail = tail.substring(colon + 1);
        }
        int dot = tail.lastIndexOf('.');
        if (dot >= 0) {
            tail = tail.substring(dot + 1);
        }
        int hash = tail.lastIndexOf('#');
        if (hash >= 0) {
            tail = tail.substring(hash + 1);
        }
        return tail;
    }
}
