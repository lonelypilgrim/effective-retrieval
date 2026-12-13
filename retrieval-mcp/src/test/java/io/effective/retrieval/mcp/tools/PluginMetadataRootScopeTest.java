package io.effective.retrieval.mcp.tools;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T042 — US4/FR-017: pluginResolvedRootScope(id) projection.
 *
 * <p>For plugins using PluginRootResolver, returns a structured map with origin/configuredKey/
 * rootKind/skipReason per resolved root. For legacy-resolver plugins (mybatis, spring-beans,
 * jpa-fallback), returns a {@code resolution: "legacy"} marker with NO fabricated metadata (D-4).
 *
 * <p>Since the introspection surface has no live project or profile, it returns the cold-state
 * (no index) response: a list indicating the plugin's resolver type.
 */
class PluginMetadataRootScopeTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    // --- Legacy resolver plugins return resolution: "legacy" (D-4) ---

    @Test
    void mybatisIsLegacyResolver() {
        Map<String, Object> result = tools.pluginResolvedRootScope("mybatis");
        assertThat(result).containsEntry("resolution", "legacy");
    }

    @Test
    void mybatisLegacyResultHasNoFabricatedOrigin() {
        Map<String, Object> result = tools.pluginResolvedRootScope("mybatis");
        // D-4: no fabricated origin/configuredKey metadata for legacy resolvers
        assertThat(result).doesNotContainKey("origin");
        assertThat(result).doesNotContainKey("configuredKey");
    }

    @Test
    void springBeansIsLegacyResolver() {
        Map<String, Object> result = tools.pluginResolvedRootScope("spring-beans");
        assertThat(result).containsEntry("resolution", "legacy");
    }

    @Test
    void springBeansLegacyResultHasNoFabricatedOrigin() {
        Map<String, Object> result = tools.pluginResolvedRootScope("spring-beans");
        assertThat(result).doesNotContainKey("origin");
        assertThat(result).doesNotContainKey("configuredKey");
    }

    // --- PluginRootResolver plugins return resolution: "plugin-root-resolver" (not legacy) ---

    @Test
    void strutsXmlUsesPluginRootResolver() {
        Map<String, Object> result = tools.pluginResolvedRootScope("struts-xml");
        // struts-xml uses PluginRootResolver, so resolution is NOT "legacy"
        assertThat(result).doesNotContainEntry("resolution", "legacy");
        assertThat(result).containsKey("resolution");
    }

    @Test
    void freemarkerUsesPluginRootResolver() {
        Map<String, Object> result = tools.pluginResolvedRootScope("freemarker");
        assertThat(result).doesNotContainEntry("resolution", "legacy");
    }

    // --- Unknown plugin id ---

    @Test
    void unknownPluginIdReturnsEmptyMap() {
        Map<String, Object> result = tools.pluginResolvedRootScope("no-such-plugin");
        // Production has NO error-map branch: PluginMetadataTools.pluginResolvedRootScope returns
        // exactly Map.of() when the id is unregistered (the `!known` guard). The exact empty-map is
        // the contract, not merely non-null.
        assertThat(result).isEqualTo(Map.of());
    }

    // --- Result is bounded ---

    @Test
    void resultIsBounded() {
        Map<String, Object> result = tools.pluginResolvedRootScope("struts-xml");
        assertThat(result).hasSizeLessThan(20);
    }

    // --- Deterministic ---

    @Test
    void resultIsDeterministic() {
        Map<String, Object> first = tools.pluginResolvedRootScope("struts-xml");
        Map<String, Object> second = tools.pluginResolvedRootScope("struts-xml");
        assertThat(first).isEqualTo(second);
    }
}
