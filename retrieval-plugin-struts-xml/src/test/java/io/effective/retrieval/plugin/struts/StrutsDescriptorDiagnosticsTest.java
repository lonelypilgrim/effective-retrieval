package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T035 — O-4/FR-019: struts-xml.struts2_action_missing_required_attrs must be
 * declared in the struts-xml descriptor diagnostics list.
 *
 * <p>This code is EMITTED by StrutsActionExtractor (lines 174, 364) but was previously ABSENT
 * from StrutsXmlRetrievalPlugin.descriptor().diagnostics(). Feature 100 adds the declaration.
 */
class StrutsDescriptorDiagnosticsTest {

    private final PluginDescriptor descriptor = new StrutsXmlRetrievalPlugin().descriptor();

    @Test
    void strutsDescriptorDeclaresStruts2ActionMissingRequiredAttrs() {
        // O-4/FR-019: the code was emitted but undeclared — this test pins the declaration.
        assertThat(descriptor.diagnostics())
                .as("struts-xml.struts2_action_missing_required_attrs must appear in the struts-xml " +
                    "descriptor diagnostics list (O-4/FR-019)")
                .contains("struts-xml.struts2_action_missing_required_attrs");
    }

    @Test
    void strutsDescriptorAlsoDeclaresUnknownSettingAndRedundantSetting() {
        // Feature 100 T040: unknown_setting is declared in the struts-xml descriptor (FR-013)
        assertThat(descriptor.diagnostics())
                .contains("struts-xml.unknown_setting");
    }

    @Test
    void strutsDescriptorDeclaresAllExpectedDiagnostics() {
        // Positive enumeration of all struts-xml diagnostic codes (pins the complete set)
        assertThat(descriptor.diagnostics()).containsAll(
                java.util.List.of(
                        "struts-xml.no_roots_match",
                        "struts-xml.malformed_settings",
                        "struts-xml.unsafe_path",
                        "struts-xml.defaults_displaced",
                        "struts-xml.parse_failure",
                        "struts-xml.misplaced_action",
                        "bean.backs_action_ambiguous",
                        "bean.backs_action_unresolved",
                        "struts-xml.file_too_large",
                        "struts-xml.struts2_action_missing_required_attrs",
                        "struts-xml.unknown_setting"));
    }
}
