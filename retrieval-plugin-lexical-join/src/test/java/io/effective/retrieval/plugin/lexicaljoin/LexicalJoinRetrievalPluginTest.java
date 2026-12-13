package io.effective.retrieval.plugin.lexicaljoin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 287 — the {@link RetrievalPlugin} SPI descriptor: declares ONLY the two {@code lexical.}
 * link types (no artifact kinds, per the Non-Goal "the feature emits links only") and registers both
 * extractors.
 */
class LexicalJoinRetrievalPluginTest {

    private final LexicalJoinRetrievalPlugin plugin = new LexicalJoinRetrievalPlugin();

    @Test
    void descriptorDeclaresOnlyTheTwoLexicalLinkTypesAndNoArtifactKinds() {
        var descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("lexical-join");
        assertThat(descriptor.linkTypes()).containsExactlyInAnyOrder(
                LexicalLinkTypes.RESOLVES_CONFIG_KEY, LexicalLinkTypes.BINDS_CLASS);
        assertThat(descriptor.artifactKinds()).isEmpty();
    }

    @Test
    void registersBothLinkExtractors() {
        assertThat(plugin.linkExtractors()).hasSize(2);
        assertThat(plugin.linkExtractors()).anyMatch(e -> e instanceof ResolvesConfigKeyLinkExtractor);
        assertThat(plugin.linkExtractors()).anyMatch(e -> e instanceof BindsClassLinkExtractor);
    }

    @Test
    void emitsNoArtifactExtractors() {
        assertThat(plugin.artifactExtractors()).isEmpty();
    }
}
