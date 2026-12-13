package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T005, SC-007) — the Java source plugin actually declares its structural-plausibility
 * rule, discovered the way the runtime discovers it.
 *
 * <p><strong>Why this test carries unusual weight.</strong> Core-runtime holds NO built-in rule by
 * design (Principle I): a registry built from plugins that declare nothing reports EVERY generation
 * clean. That is a deliberate false-green, and this test is the only thing standing between it and
 * production. If this declaration were deleted, renamed, or silently dropped from the SPI, every other
 * test in the feature would still pass — the registry tests use stub plugins, and the status tests
 * construct verdicts directly. This repo has shipped exactly that shape of false green before, which is
 * why the assertion is on the real {@code ServiceLoader} path and pins the exact triple rather than
 * merely checking the list is non-empty.
 */
class StructuralPlausibilityDeclarationTest {

    @Test
    void javaSourcePluginDeclaresExactlyTheMethodCallsRule() {
        RetrievalPlugin plugin = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(JavaSourceRetrievalPlugin.class::isInstance)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "JavaSourceRetrievalPlugin is not ServiceLoader-discoverable; the rule could "
                                + "never reach the runtime registry"));

        assertThat(plugin.structuralPlausibilityRules())
                .containsExactly(new StructuralPlausibilityRule("java.method", 1000, "calls"));
    }

    @Test
    void theDeclaredLinkTypeIsThePluginsOwnCallLinkType() {
        // Pins the declaration to the constant the mint site actually uses, so a future rename of
        // JavaCallEvidenceFactory.LINK_TYPE cannot leave the rule pointing at a link type nothing emits
        // — which would silently make the rule fire on every healthy Java project.
        StructuralPlausibilityRule rule =
                new JavaSourceRetrievalPlugin().structuralPlausibilityRules().get(0);

        assertThat(rule.requiredLinkType()).isEqualTo(JavaCallEvidenceFactory.LINK_TYPE);
    }

    @Test
    void theDeclaredKindIsOneThePluginActuallyProduces() {
        // Same failure mode from the other side: a rule keyed on a kind this plugin never emits could
        // never fire, making the guard permanently vacuous while every test still passed.
        JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();
        StructuralPlausibilityRule rule = plugin.structuralPlausibilityRules().get(0);

        assertThat(plugin.descriptor().artifactKinds()).contains(rule.kind());
    }

    @Test
    void aPluginThatDeclaresNothingContributesNoRules() {
        // The additive contract: the SPI default is empty, so no other plugin is forced to opt in.
        RetrievalPlugin bare = new RetrievalPlugin() {
            @Override
            public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
                return new io.effective.retrieval.core.api.model.PluginDescriptor(
                        "bare", "1.0.0", List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of());
            }
        };

        assertThat(bare.structuralPlausibilityRules()).isEmpty();
    }
}
