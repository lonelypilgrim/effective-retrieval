package io.effective.retrieval.plugin.struts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

class StrutsXmlRetrievalPluginTest {

    @Test
    void descriptorIdIsStrutsXml() {
        assertThat(new StrutsXmlRetrievalPlugin().descriptor().id()).isEqualTo("struts-xml");
    }

    @Test
    void descriptorVersionMovedPastTheMergeBase() {
        // Feature 504 bumped the version so upgraded installs re-extract; pin "not the 503 value".
        assertThat(new StrutsXmlRetrievalPlugin().descriptor().version()).isNotEqualTo("0.1.0");
    }

    @Test
    void descriptorRegistersStrutsActionAsOnlyArtifactKind() {
        assertThat(new StrutsXmlRetrievalPlugin().descriptor().artifactKinds())
                .containsExactly("struts.action", MigrationRiskFields.KIND);
    }

    @Test
    void descriptorRegistersUsesBeanAndRendersTemplateLinkTypes() {
        assertThat(new StrutsXmlRetrievalPlugin().descriptor().linkTypes())
                .containsExactly("bean.backs_action", "renders_template", MigrationRiskFields.HAS_RISK);
    }

    @Test
    void descriptorDeclaresAllDiagnosticCodesInOrder() {
        // Feature 060 C3: replaced struts-xml.unresolved_bean_target with two
        // namespaced bean.* codes (ambiguous + unresolved). The vocabulary grows
        // by one entry (5 → 7) because the new codes draw a clearer line between
        // "no match" (INFO sampled) and "multiple matches" (WARN).
        assertThat(new StrutsXmlRetrievalPlugin().descriptor().diagnostics())
                .containsExactly(
                        "struts-xml.no_roots_match",
                        "struts-xml.malformed_settings",
                        "struts-xml.unsafe_path",
                        "struts-xml.defaults_displaced",
                        "struts-xml.parse_failure",
                        "struts-xml.misplaced_action",
                        "bean.backs_action_ambiguous",
                        "bean.backs_action_unresolved",
                        "struts-xml.file_too_large",
                        // Feature 100 O-4/FR-019: pre-existing diagnostic now declared.
                        "struts-xml.struts2_action_missing_required_attrs",
                        // Feature 100 FR-013: unknown-key diagnostic.
                        "struts-xml.unknown_setting");
    }

    @Test
    void pluginExposesOneArtifactExtractorAndOneLinkExtractor() {
        StrutsXmlRetrievalPlugin plugin = new StrutsXmlRetrievalPlugin();
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
    }

    @Test
    void serviceLoaderDiscoversTheStrutsPlugin() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> p.descriptor().id().equals("struts-xml"));
        assertThat(found).isTrue();
    }
}
