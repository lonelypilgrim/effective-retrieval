package io.effective.retrieval.core.api.version;

/**
 * Feature 122: generic, framework-agnostic policy vocabulary declared per band in the YAML
 * {@code frameworkSupport} block. {@code UNKNOWN} labels runtime sentinel bands (e.g. an
 * undecided/conflicting band) that are not declared in any descriptor.
 */
public enum SupportLevel {
    CURRENT,
    MAINTENANCE,
    DEPRECATED,
    REMOVED,
    UNKNOWN
}
