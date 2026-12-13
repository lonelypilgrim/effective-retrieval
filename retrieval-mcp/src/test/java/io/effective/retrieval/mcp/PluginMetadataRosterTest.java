package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, US1 — {@code get_plugin_info} must report the plugins this server actually has.
 *
 * <p>Before this feature {@code PluginMetadataTools.lifecycleRecords()} was a hardcoded two-element
 * literal ({@code java-source}, {@code spring-beans}) on the live path, so the tool an agent calls to
 * discover what ER can extract answered <b>two</b> — against 25 plugin modules in the reactor and 25
 * on the distribution the MCP server actually runs. Two of its served values were also fabricated:
 * {@code spring-beans.get_plugin_docs} named a tool <b>feature 176 removed</b>, and
 * {@code java-source.search_artifacts} attributed a <b>core</b> tool to a plugin.
 *
 * <p><b>The oracle is discovery, never a literal count.</b> Plugin discovery is classpath-relative —
 * measured: 25 reactor modules, 25 on {@code retrieval-distribution}, 24 on {@code retrieval-tests},
 * <b>10</b> on {@code retrieval-mcp}. A test asserting {@code hasSize(25)} would therefore FAIL here
 * for a correct implementation, and would need editing for the 26th plugin — which is this feature's
 * own defect re-shipped as its test. The served id set is compared to the {@code ServiceLoader} id set
 * resolved <b>in the same process</b>, which is right in every module.
 */
class PluginMetadataRosterTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    private static List<PluginDescriptor> discovered() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
    }

    private static Set<String> discoveredIds() {
        return discovered().stream()
                .map(PluginDescriptor::id)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Set<String> servedIds() {
        return tools.pluginSummaries().stream()
                .map(PluginMetadataTools.PluginSummary::pluginId)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    @DisplayName("the served roster EQUALS the ServiceLoader roster in this process (not a literal count)")
    void servedRosterEqualsDiscovery() {
        Set<String> discovered = discoveredIds();

        assertThat(discovered)
                .as("discovery must find plugins at all, or this oracle is vacuously satisfiable by "
                        + "any implementation that also returns nothing")
                .isNotEmpty();
        assertThat(servedIds())
                .as("get_plugin_info must report exactly the plugins this process can discover. "
                        + "FR-017: equality also forbids a silent cap — a truncated roster is a "
                        + "different set, not a shorter one")
                .isEqualTo(discovered);
    }

    @Test
    @DisplayName("served version and lifecycle state come from the descriptor, not a literal")
    void servedVersionAndStateComeFromTheDescriptor() {
        // Id-set equality alone would pass with fabricated versions and states still on the wire —
        // the pre-impl gate's finding. This asserts the fields, not just the membership.
        Map<String, String> declaredVersions = discovered().stream()
                .collect(Collectors.toMap(PluginDescriptor::id, PluginDescriptor::version, (a, b) -> a));

        for (PluginMetadataTools.PluginSummary served : tools.pluginSummaries()) {
            assertThat(served.version())
                    .as("%s: served version must be the descriptor's own", served.pluginId())
                    .isEqualTo(declaredVersions.get(served.pluginId()));
            assertThat(served.state())
                    .as("%s: served state must be a PluginLifecycleState name, computed by "
                            + "PluginLifecycleService — no new state strings (FR-002)", served.pluginId())
                    .isIn("DOCUMENTATION_REGISTERED", "FAILED");
        }
    }

    @Test
    @DisplayName("SC-002: no served attribution names an unregistered tool or a core tool")
    void noFabricatedToolAttributions() {
        Set<String> registered = McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(io.effective.retrieval.core.api.model.PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));

        for (PluginMetadataTools.PluginSummary served : tools.pluginSummaries()) {
            assertThat(served.toolNames())
                    .as("%s must not name get_plugin_docs (removed by feature 176) nor a core tool it "
                            + "does not own", served.pluginId())
                    .doesNotContain("get_plugin_docs", "search_artifacts");
            for (String tool : served.toolNames()) {
                assertThat(registered)
                        .as("%s names tool '%s', which this server does not register",
                                served.pluginId(), tool)
                        .contains(tool);
            }
        }
    }

    /**
     * <b>Closes the SC-002 gap both reviewers found.</b> {@link #noFabricatedToolAttributions()}
     * blacklists two names and then asserts every served name is <i>registered</i> — so attributing a
     * different registered core tool ({@code impact}, {@code traverse}, …) to a plugin would have
     * passed. SC-002 says no attribution may be fabricated, which is an equality claim, not a
     * membership one.
     */
    @Test
    @DisplayName("SC-002: served toolNames EQUALS the descriptor's own tools, for every plugin")
    void servedToolNamesEqualTheDescriptorsTools() {
        Map<String, List<String>> declared = discovered().stream()
                .collect(Collectors.toMap(PluginDescriptor::id,
                        d -> d.tools().stream().map(t -> t.name()).sorted().toList(), (a, b) -> a));

        for (PluginMetadataTools.PluginSummary served : tools.pluginSummaries()) {
            assertThat(served.toolNames())
                    .as("%s: the served tool list must be the descriptor's own, not a filtered or "
                            + "augmented version of it", served.pluginId())
                    .isEqualTo(declared.get(served.pluginId()));
        }
    }

    @Test
    @DisplayName("US1 AS3: a plugin declaring no tools yields an EMPTY tool list, not an error or another plugin's")
    void toolsModeForAPluginWithoutToolsIsEmpty() {
        String anyPlugin = discoveredIds().iterator().next();

        assertThat(tools.pluginToolSummaries(anyPlugin))
                .as("%s declares no tools, so tools mode is empty — not an error, and never another "
                        + "plugin's tools leaking through a filter that matched nothing", anyPlugin)
                .isEmpty();
    }

    /**
     * Pins the assumption that <b>refuted D3</b>, without inviting a literal count.
     *
     * <p>The plan's original design gave {@code toolNames} an intersection with the registered tool
     * set, wired through a {@code Supplier<Set<String>>}. Measurement killed it: <b>no descriptor
     * declares a tool</b>, so the intersection's left operand is always empty and the mechanism could
     * never change a served value — feature 371's {@code #256} rebuilt.
     *
     * <p>Asserted as "every descriptor has empty {@code tools()}" rather than {@code hasSize(25)},
     * because a count is the roster defect on a different assertion. The day a plugin declares a tool
     * this goes red and someone decides, deliberately, whether an ownership rule is then needed.
     */
    @Test
    @DisplayName("no descriptor declares a tool — the assumption that refuted the intersection design")
    void noDescriptorDeclaresATool() {
        List<String> declaring = discovered().stream()
                .filter(d -> !d.tools().isEmpty())
                .map(d -> d.id() + " declares " + d.tools().size() + " tool(s)")
                .sorted()
                .toList();

        assertThat(declaring)
                .as("if this fails, a plugin now declares an MCP tool and FR-003 needs a deliberate "
                        + "decision about ownership and registration — not a silent widening")
                .isEmpty();
    }
}
