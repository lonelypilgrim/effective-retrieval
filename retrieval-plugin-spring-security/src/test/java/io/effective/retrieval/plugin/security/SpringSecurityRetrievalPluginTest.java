package io.effective.retrieval.plugin.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

class SpringSecurityRetrievalPluginTest {

    @Test
    void pluginDescriptorIdIsSpringSecurity() {
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().id()).isEqualTo("spring-security");
    }

    @Test
    void pluginDescriptorVersionMovedPastTheMergeBase() {
        // Feature 504 bumped the version so upgraded installs re-extract; pin "not the 503 value".
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().version()).isNotEqualTo("0.1.0");
    }

    @Test
    void pluginDescriptorRegistersSecurityRuleAsOnlyArtifactKind() {
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().artifactKinds())
                .containsExactly("security.rule", MigrationRiskFields.KIND);
    }

    @Test
    void pluginDescriptorRegistersSecurityProtectsLinkType() {
        // Feature 049: spring-security now owns the security.protects reverse link
        // (security.rule → struts.action by URL pattern match).
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().linkTypes())
                .containsExactly("security.protects", MigrationRiskFields.HAS_RISK);
    }

    @Test
    void pluginDescriptorDeclaresDiagnosticCodesInOrder() {
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().diagnostics())
                .containsExactly(
                        "spring-security.no_roots_match",
                        "spring-security.malformed_settings",
                        "spring-security.unsafe_path",
                        "spring-security.defaults_displaced",
                        "spring-security.parse_failure",
                        "spring-security.misplaced_intercept_url",
                        "spring-security.file_too_large",
                        // Feature 100 FR-013: unknown-key diagnostic.
                        "spring-security.unknown_setting");
    }

    @Test
    void pluginExposesOneArtifactExtractorAndOneLinkExtractor() {
        // Feature 049: linkExtractors() is no longer empty — spring-security now
        // emits security.protects reverse links.
        SpringSecurityRetrievalPlugin plugin = new SpringSecurityRetrievalPlugin();
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
    }

    @Test
    void serviceLoaderDiscoversTheSpringSecurityPlugin() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> p.descriptor().id().equals("spring-security"));
        assertThat(found).isTrue();
    }

    @Test
    void pluginDescriptorHasNoPluginDependencies() {
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().required()).isEmpty();
        assertThat(new SpringSecurityRetrievalPlugin().descriptor().optional()).isEmpty();
    }
}
