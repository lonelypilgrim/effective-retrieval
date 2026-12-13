package io.effective.retrieval.core.api.plugin;

/**
 * Feature 287 (FR-001) — the reserved namespace marker for the {@code lexical.} cross-tier link
 * tier. This is the ONLY core-api addition tied to the tier: the two retrieval chokepoints
 * ({@code GraphTraversalService.findImpactedScoped}, {@code RetrievalService}'s traverse link
 * filter) recognize the tier generically via {@code link.type().startsWith(NAMESPACE)} — core
 * learns no framework/plugin semantics, only a namespace convention. The two concrete link-type
 * strings ({@code lexical.resolves_config_key}, {@code lexical.binds_class}) are owned by
 * {@code retrieval-plugin-lexical-join} (Principle I: no plugin->plugin dependency, and core does
 * not name the plugin's link types).
 */
public final class LexicalLinkTypes {

    /** Every lexical-tier link type starts with this prefix. */
    public static final String NAMESPACE = "lexical.";

    private LexicalLinkTypes() {
    }
}
