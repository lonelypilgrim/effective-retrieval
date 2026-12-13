package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 067 — the tests-junit plugin is discoverable via ServiceLoader and declares ONLY what it
 * produces, including the required java-source dependency.
 */
class JUnitRetrievalPluginTest {

    @Test
    void serviceLoaderDiscoversTestsJunitPluginExactlyOnce() {
        List<String> ids = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(provider -> provider.get().descriptor().id())
                .filter("tests-junit"::equals)
                .toList();
        assertThat(ids).containsExactly("tests-junit");
    }

    @Test
    void descriptorDeclaresOnlyProducedOutputAndTheJavaSourceDependency() {
        RetrievalPlugin plugin = junitPlugin();
        PluginDescriptor descriptor = plugin.descriptor();

        assertThat(descriptor.id()).isEqualTo("tests-junit");
        assertThat(descriptor.artifactKinds()).containsExactly("test.junit.method");
        // Feature 118: the same_method_as sibling link is now declared alongside tests.
        assertThat(descriptor.linkTypes()).containsExactly("tests", "same_method_as");
        // Feature 259 lane (a): tests.recall_incomplete (the generic recall-incompleteness signal) joins
        // the declared diagnostics, after tests.parse_failed.
        assertThat(descriptor.diagnostics()).containsExactly("tests.production_target_unresolved",
                "tests.test_roots_empty", "profile.source_root_fallback", "profile.source_root_missing",
                "tests.parse_failed", "tests.recall_incomplete", "junit.ambiguous_sibling",
                "junit.missing_sibling");
        // Feature 162 (FR-005): PER_FILE_SAFE appended to the existing test.model capability.
        assertThat(descriptor.capabilities()).containsExactlyInAnyOrder("test.model",
                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE);
        assertThat(descriptor.required()).singleElement()
                .satisfies(dependency -> assertThat(dependency.id()).isEqualTo("java-source"));
        assertThat(plugin.artifactExtractors()).hasSize(1);
        // Feature 118: a second LinkExtractor (the sibling extractor) joins the tests-link extractor.
        assertThat(plugin.linkExtractors()).hasSize(2);
        assertThat(plugin.roleClassifiers()).isEmpty();
    }

    @Test
    void descriptorDeclaresBothJavaMethodAndJavaClassTargetsForTheTestsLink() {
        PluginDescriptor descriptor = junitPlugin().descriptor();

        List<PluginIntegrationRule> testsRules = descriptor.integrations().stream()
                .filter(rule -> rule.linkType().equals("tests"))
                .toList();

        // Both the exact-method (java.method) rule and the class-fallback (java.class) rule are declared.
        assertThat(testsRules).extracting(PluginIntegrationRule::targetKind)
                .containsExactlyInAnyOrder("java.method", "java.class");
        assertThat(testsRules).allSatisfy(rule -> {
            assertThat(rule.sourceKind()).isEqualTo("test.junit.method");
            assertThat(rule.linkType()).isEqualTo("tests");
        });
        // the "tests" link type stays one entry with two TARGET rules; the sibling link is a separate type.
        assertThat(descriptor.linkTypes()).containsExactly("tests", "same_method_as");
    }

    private RetrievalPlugin junitPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("tests-junit"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("tests-junit RetrievalPlugin not discovered"));
    }
}
