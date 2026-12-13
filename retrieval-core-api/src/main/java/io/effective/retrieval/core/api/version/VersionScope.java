package io.effective.retrieval.core.api.version;

/**
 * Feature 122: the generic, framework-agnostic scope at which a version decision is taken. The
 * scope key is forward-slash normalized and MUST be project-relative — absolute filesystem paths
 * are rejected so a decision key never leaks an environment-specific path (FR-002a).
 *
 * <p>{@code precedence()} orders specificity FILE &gt; PATH &gt; SOURCE_ROOT &gt; PROJECT (FR-016),
 * consumed by the 122B override engine via {@link FrameworkSelectionStore#mostSpecific}.
 */
public record VersionScope(ScopeType type, String scopeKey) {

    /** v1 scope tiers; NO ARTIFACT (artifact ids contain {@code :}, FR-002). */
    public enum ScopeType {
        PROJECT,
        SOURCE_ROOT,
        PATH,
        FILE
    }

    public VersionScope {
        if (type == null) {
            throw new IllegalArgumentException("scope type is required");
        }
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("scopeKey is required");
        }
        scopeKey = scopeKey.replace('\\', '/').trim();
        if (isAbsolute(scopeKey)) {
            throw new IllegalArgumentException("scopeKey must be project-relative, not absolute: " + scopeKey);
        }
    }

    /** FR-016 specificity ladder: FILE=3 &gt; PATH=2 &gt; SOURCE_ROOT=1 &gt; PROJECT=0. */
    public int precedence() {
        return switch (type) {
            case FILE -> 3;
            case PATH -> 2;
            case SOURCE_ROOT -> 1;
            case PROJECT -> 0;
        };
    }

    private static boolean isAbsolute(String normalized) {
        if (normalized.startsWith("/")) {
            return true;
        }
        // Windows drive-letter prefix (e.g. C:/...), independent of the host OS Path parser.
        return normalized.length() >= 2
                && Character.isLetter(normalized.charAt(0))
                && normalized.charAt(1) == ':';
    }
}
