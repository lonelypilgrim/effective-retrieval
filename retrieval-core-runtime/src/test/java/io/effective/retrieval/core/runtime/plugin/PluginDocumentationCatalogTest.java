package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginDocumentationCatalogTest {
    @Test
    void requiresOverviewSectionsAndSanitizesMarkdown() {
        PluginDocumentationCatalog catalog = new PluginDocumentationCatalog();
        PluginDocumentation docs = new PluginDocumentation("java-source", java.util.List.of(
                new PluginDocumentationSection("overview", "Overview", "docs/overview.md", "Hello <script>x</script>")));

        assertThat(catalog.validate(docs)).isEmpty();
        assertThat(catalog.sanitize(docs.sections().getFirst().markdown())).doesNotContain("<script>");
    }
}
