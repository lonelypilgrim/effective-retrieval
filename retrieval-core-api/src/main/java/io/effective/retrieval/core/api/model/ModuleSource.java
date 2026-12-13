package io.effective.retrieval.core.api.model;

/**
 * Feature 127: records whether an artifact's {@code module} label was genuinely declared/discovered
 * ({@link #DECLARED}) or is the {@code "root"} sentinel that {@link Artifact} assigns when no module
 * was specified ({@link #DEFAULTED}).
 *
 * <p>Computed at result-build time via {@code "root".equals(module) ? DEFAULTED : DECLARED}; not stored
 * in the Lucene index (D3).
 *
 * @since 127
 */
public enum ModuleSource {
    /**
     * The module was explicitly declared or discovered by a plugin extractor (any value other than
     * the {@code "root"} sentinel).
     */
    DECLARED,

    /**
     * The module is the {@code "root"} sentinel assigned by {@link Artifact} when no module was
     * specified. Consumers should not treat this as a real build module name.
     */
    DEFAULTED
}
