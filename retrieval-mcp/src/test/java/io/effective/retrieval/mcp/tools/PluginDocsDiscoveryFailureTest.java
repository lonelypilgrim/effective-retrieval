package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 377 / ROADMAP {@code #264}, FR-020c — <b>the leg the record-list seam structurally cannot
 * reach.</b>
 *
 * <p><b>Why this class exists (diff gate r1, Important 3).</b> {@code PluginDocsDiagnosticsTest}
 * drives {@code docsFrom(List&lt;PluginLifecycleRecord&gt;, …)} for the healthy, failed-peer and
 * failed-self legs. None of them can see {@code Discovery.diagnostics()}: a provider that fails to
 * LOAD produces no descriptor and therefore no record at all, so the record list is the wrong
 * instrument for it. The union of the two diagnostic sources lived inline in {@code docsResponse}
 * where no test reached it — deleting it would have left every SC-010 leg green. That is a guard
 * weaker than its own description, so the union moved onto its own package-private seam and this
 * class drives it.
 *
 * <p>"The requested plugin ITSELF failed discovery" (FR-020c) means exactly this case: the provider
 * threw during {@code ServiceLoader} lookup or construction, {@code discover()} recorded
 * {@code plugin.discovery_failed:<class>}, and there is nothing to serve. The response must be the
 * explicit not-found <b>and</b> that non-empty code — never a bare not-found, because "this plugin
 * authors no documentation" and "this plugin never loaded" would then look identical on the wire.
 */
class PluginDocsDiscoveryFailureTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    private static PluginDescriptor descriptor(String id, List<PluginDependency> required,
            List<PluginDocumentationSection> sections) {
        return new PluginDescriptor(id, "0.1.0", required, List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(),
                sections.isEmpty() ? List.of() : List.of(new PluginDocumentation(id, sections)));
    }

    @Test
    @DisplayName("FR-020c: a plugin that FAILED DISCOVERY gets an explicit not-found AND the discovery code")
    void aPluginThatFailedDiscoveryIsNotFoundAndSaysWhy() {
        // The provider never loaded, so there is NO descriptor for it -- only a discovery diagnostic.
        PluginMetadataTools.Discovery discovery = new PluginMetadataTools.Discovery(
                List.of(descriptor("java-source", List.of(),
                        List.of(new PluginDocumentationSection("overview", "Overview", "", "body")))),
                List.of("plugin.discovery_failed:com.example.BrokenPlugin"));

        PluginMetadataTools.DocsResponse response =
                tools.docsFrom(discovery, "broken-plugin", "overview");

        assertThat(response.summary().found())
                .as("nothing loaded for it, so there is nothing to serve")
                .isFalse();
        assertThat(response.summary().content())
                .as("372 FR-005a: the reason travels in `content`, never a blank success")
                .isNotBlank()
                .contains("broken-plugin");
        assertThat(response.diagnostics())
                .as("FR-020c: absent data and BROKEN data must not look alike. Without the discovery "
                        + "leg this list is empty and the response is a bare not-found")
                .containsExactly("plugin.discovery_failed:com.example.BrokenPlugin");
    }

    @Test
    @DisplayName("FR-020c: a HEALTHY section still resolves while another provider failed to load")
    void aHealthySectionResolvesWhileAnotherProviderFailedToLoad() {
        PluginMetadataTools.Discovery discovery = new PluginMetadataTools.Discovery(
                List.of(descriptor("java-source", List.of(),
                        List.of(new PluginDocumentationSection("overview", "Overview", "", "body")))),
                List.of("plugin.discovery_failed:com.example.BrokenPlugin"));

        PluginMetadataTools.DocsResponse response =
                tools.docsFrom(discovery, "java-source", "overview");

        assertThat(response.summary().found()).isTrue();
        assertThat(response.summary().content()).isEqualTo("body");
        assertThat(response.diagnostics())
                .containsExactly("plugin.discovery_failed:com.example.BrokenPlugin");
    }

    @Test
    @DisplayName("the two diagnostic sources are UNIONED, sorted and de-duplicated — not one or the other")
    void discoveryAndLifecycleCodesAreBothCarried() {
        // sql-schema loaded but requires a plugin that did not, so it is lifecycle-FAILED; a third
        // provider failed to load outright. Both facts must reach the wire.
        PluginMetadataTools.Discovery discovery = new PluginMetadataTools.Discovery(
                List.of(descriptor("java-source", List.of(),
                                List.of(new PluginDocumentationSection("overview", "Overview", "", "body"))),
                        descriptor("sql-schema",
                                List.of(new PluginDependency("PLUGIN", "absent-plugin", "", false, "")),
                                List.of())),
                List.of("plugin.discovery_failed:com.example.BrokenPlugin"));

        PluginMetadataTools.DocsResponse response =
                tools.docsFrom(discovery, "java-source", "overview");

        assertThat(response.diagnostics())
                .as("a union that dropped either source would still look plausible with only one of "
                        + "these codes present")
                .containsExactly("plugin.discovery_failed:com.example.BrokenPlugin",
                        "plugin.required_missing:absent-plugin");
    }

    /**
     * <b>A decided behaviour, pinned so it is specified rather than accidental.</b> A plugin that
     * LOADED but is lifecycle-{@code FAILED} (an unmet required dependency) still has a descriptor and
     * still authored real documentation. Its section is <b>served</b>, with the failure travelling
     * alongside — withholding it would be a narrower surface for no gain, and the agent can still see
     * that the plugin is broken. FR-020c's not-found applies to a plugin that never LOADED, which is
     * a different fact and is pinned by the first test above.
     */
    @Test
    @DisplayName("a lifecycle-FAILED plugin that still authored a section SERVES it, with the failure alongside")
    void aLifecycleFailedPluginStillServesItsDocumentation() {
        PluginMetadataTools.Discovery discovery = new PluginMetadataTools.Discovery(
                List.of(descriptor("sql-schema",
                        List.of(new PluginDependency("PLUGIN", "absent-plugin", "", false, "")),
                        List.of(new PluginDocumentationSection("overview", "Overview", "", "sql body")))),
                List.of());

        PluginMetadataTools.DocsResponse response =
                tools.docsFrom(discovery, "sql-schema", "overview");

        assertThat(response.summary().found())
                .as("the content is real and the plugin authored it; the failure is reported, not "
                        + "used as a reason to hide documentation")
                .isTrue();
        assertThat(response.summary().content()).isEqualTo("sql body");
        assertThat(response.diagnostics()).containsExactly("plugin.required_missing:absent-plugin");
    }

    @Test
    @DisplayName("SABOTAGE: dropping the discovery leg turns the FR-020c response into a bare not-found")
    void droppingTheDiscoveryLegLeavesABareNotFound() {
        // The record-list overload is exactly the code path that remains if the union is deleted.
        // Driving it over the same population shows what the response degrades to: the not-found
        // survives, and the REASON does not. That is the regression the union prevents.
        PluginMetadataTools.DocsResponse withoutDiscovery = tools.docsFrom(
                List.of(), List.of(), "broken-plugin", "overview");

        assertThat(withoutDiscovery.summary().found()).isFalse();
        assertThat(withoutDiscovery.diagnostics())
                .as("a bare not-found: indistinguishable from a plugin that simply authors nothing")
                .isEmpty();
    }
}
