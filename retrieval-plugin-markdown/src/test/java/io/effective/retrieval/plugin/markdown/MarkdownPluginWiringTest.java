package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * T003 (FR-001) — the {@code ServiceLoader<RetrievalPlugin>} discovers {@link MarkdownRetrievalPlugin}
 * from this module's SPI file, with producer id {@code "markdown"}.
 */
class MarkdownPluginWiringTest {

    @Test
    void serviceLoaderDiscoversMarkdownPlugin() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> p instanceof MarkdownRetrievalPlugin
                        && "markdown".equals(p.descriptor().id()));
        assertThat(found).isTrue();
    }
}
