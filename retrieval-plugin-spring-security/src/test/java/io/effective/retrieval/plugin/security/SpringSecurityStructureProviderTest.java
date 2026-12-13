package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 063 — Spring Security structure provider over already-extracted
 * security.rule fields (043). Pure function of {@link Artifact#fields()}.
 */
class SpringSecurityStructureProviderTest {

    private final SpringSecurityStructureProvider provider = new SpringSecurityStructureProvider();

    @Test
    void surfacesRuleFactsWithExactValues() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/setup/analytics/**");
        fields.put("access", "hasRole('ROLE_REPORTS_ACCESS')");
        fields.put("method", "GET");
        fields.put("requiresChannel", "https");
        Artifact rule = rule(fields);

        List<StructureSection> sections = provider.sections(rule, new StructureContext(rule, 50));

        assertThat(sections).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("rule");
            assertThat(s.title()).isEqualTo("Security Rule");
            assertThat(s.items()).extracting(StructureSectionItem::label, StructureSectionItem::kind,
                            StructureSectionItem::value)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("pattern", "fact", "/setup/analytics/**"),
                            org.assertj.core.groups.Tuple.tuple("access", "fact", "hasRole('ROLE_REPORTS_ACCESS')"),
                            org.assertj.core.groups.Tuple.tuple("method", "fact", "GET"),
                            org.assertj.core.groups.Tuple.tuple("requiresChannel", "fact", "https"));
        });
    }

    @Test
    void surfacesProfileDiscriminatorFactsSourceFileAndHttpBlockIndex() {
        // Feature 077: the (sourceFile, httpBlockIndex) pair distinguishes rules from different
        // authentication profiles — surfaced as structured facts (generic, no hardcoded profile names).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/setup/**");
        fields.put("access", "hasRole('ROLE_REPORTS_ACCESS')");
        fields.put("sourceFile", "WEB-INF/applicationContext-security-form.xml");
        fields.put("httpBlockIndex", 1);
        Artifact rule = rule(fields);

        List<StructureSection> sections = provider.sections(rule, new StructureContext(rule, 50));

        assertThat(sections).singleElement().satisfies(s -> assertThat(s.items())
                .extracting(StructureSectionItem::label, StructureSectionItem::value)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("sourceFile",
                                "WEB-INF/applicationContext-security-form.xml"),
                        org.assertj.core.groups.Tuple.tuple("httpBlockIndex", "1")));
    }

    @Test
    void surfacesProfileLabelFact() {
        // Feature 082R(c): the readable profile label is surfaced as a fact so an agent can answer
        // "which profile governs this rule?" directly.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/setup/analytics/**");
        fields.put("access", "hasRole('ROLE_REPORTS_ACCESS')");
        fields.put("profileLabel", "adminChain");
        fields.put("sourceFile", "WEB-INF/applicationContext-security.xml");
        fields.put("httpBlockIndex", 0);
        Artifact rule = rule(fields);

        List<StructureSection> sections = provider.sections(rule, new StructureContext(rule, 50));

        assertThat(sections).singleElement().satisfies(s -> assertThat(s.items())
                .extracting(StructureSectionItem::label, StructureSectionItem::kind,
                        StructureSectionItem::value)
                .contains(org.assertj.core.groups.Tuple.tuple("profileLabel", "fact", "adminChain")));
    }

    @Test
    void absentFieldsAreOmitted() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/public/**");
        fields.put("access", "permitAll");
        Artifact rule = rule(fields);

        List<StructureSection> sections = provider.sections(rule, new StructureContext(rule, 50));

        assertThat(sections).singleElement().satisfies(s ->
                assertThat(s.items()).extracting(StructureSectionItem::label)
                        .containsExactly("pattern", "access"));
    }

    @Test
    void noFieldsProducesNoSection() {
        Artifact rule = rule(new LinkedHashMap<>());

        List<StructureSection> sections = provider.sections(rule, new StructureContext(rule, 50));

        assertThat(sections).isEmpty();
    }

    @Test
    void providerIsDiscoverableViaServiceLoaderForSecurityRule() {
        // FR-006 mechanism: registration makes providersFor("security.rule") non-empty,
        // so ArtifactStructureService skips the generic-fallback path (058-tested).
        List<StructureProvider> discovered = ServiceLoader.load(StructureProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.supportedKinds().contains("security.rule"))
                .toList();
        assertThat(discovered).anySatisfy(p -> {
            assertThat(p).isInstanceOf(SpringSecurityStructureProvider.class);
            assertThat(p.pluginId()).isEqualTo("spring-security");
        });
    }

    private static Artifact rule(Map<String, Object> fields) {
        return new Artifact("security.rule:applicationContext-security.xml:19:0", "security.rule", "web",
                "/setup/analytics/**", "/setup/analytics/**", "Security rule", "rule",
                "src/main/resources/applicationContext-security.xml", fields, "spring-security", "artifacts-1",
                List.of(new Evidence("spring-security", "src/main/resources/applicationContext-security.xml",
                        19, 19, "", "test", Confidence.EXACT)));
    }
}
