package io.effective.retrieval.plugin.lexicaljoin;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;

/**
 * Feature 287 — activates the lexical-join plugin via the {@link RetrievalPlugin} SPI (ServiceLoader).
 * Descriptor declares ONLY what is produced: the two {@code lexical.} link types. No artifact kinds are
 * introduced (the feature emits links only, Non-Goal).
 */
public class LexicalJoinRetrievalPlugin implements RetrievalPlugin {

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "lexical-join",
            "0.1.0",
            List.of(),
            List.of(),
            List.of(),
            List.of(LexicalLinkTypes.RESOLVES_CONFIG_KEY, LexicalLinkTypes.BINDS_CLASS),
            List.of(),
            List.of(),
            List.of(),
            List.of()
    );

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(new ResolvesConfigKeyLinkExtractor(), new BindsClassLinkExtractor());
    }
}
