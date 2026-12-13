package io.effective.retrieval.plugin.lexicaljoin;

/**
 * Feature 287 (FR-001) — the two concrete {@code lexical.} link-type strings this plugin owns. Both
 * start with the core-api reserved marker {@link io.effective.retrieval.core.api.plugin.LexicalLinkTypes#NAMESPACE}.
 */
public final class LexicalLinkTypes {

    /** {@code java.method} -&gt; {@code config.property}, by unique distinctive-literal key match. */
    public static final String RESOLVES_CONFIG_KEY = "lexical.resolves_config_key";

    /** {@code config.property} -&gt; {@code java.class}, by unique FQN value match. */
    public static final String BINDS_CLASS = "lexical.binds_class";

    private LexicalLinkTypes() {
    }
}
