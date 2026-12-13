package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, T042 — the roster mechanism is classpath-relative, not tuned to one module.
 *
 * <p>The primary oracle lives in {@code retrieval-mcp}, where <b>10</b> plugins resolve. This module
 * resolves <b>24</b> (every plugin except {@code retrieval-plugin-tests-junit}), and the
 * distribution the MCP server actually runs resolves <b>25</b>. A test that pinned any of those
 * numbers would be correct in exactly one place and wrong in the other two — which is precisely why
 * {@code SC-001}'s oracle is <i>set equality against discovery in the same process</i> and why
 * {@code Refuse} forbids a literal count.
 *
 * <p>This test exists to prove that claim rather than assert it: the same code, on a materially
 * different classpath, still reports exactly what discovery finds.
 */
class PluginRosterClasspathRelativeTest {

    @Test
    @DisplayName("on a 24-plugin classpath the served roster still equals discovery, with no literal anywhere")
    void servedRosterEqualsDiscoveryOnADifferentClasspath() {
        Set<String> discovered = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .map(PluginDescriptor::id)
                .collect(Collectors.toCollection(TreeSet::new));

        Set<String> served = new PluginMetadataTools().pluginSummaries().stream()
                .map(PluginMetadataTools.PluginSummary::pluginId)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(discovered)
                .as("this module must resolve materially more plugins than retrieval-mcp's 10, or it "
                        + "adds no evidence beyond the primary oracle")
                .hasSizeGreaterThan(10);
        assertThat(served)
                .as("the served roster must equal discovery here too — the mechanism is not tuned to "
                        + "the module its unit test happens to run in")
                .isEqualTo(discovered);
    }
}
