package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 066 — generic-by-default affix lists, project-configurable via {@code pluginSettings.search},
 * with custom lists REPLACING defaults and malformed values degrading gracefully via the reused
 * {@code search.malformed_settings} diagnostic.
 */
class SearchSettingsAffixTest {

    @Test
    void defaultAffixListsAreGenericAndExcludeFrameworkProductNames() {
        SearchSettings settings = SearchSettings.DEFAULT;

        assertThat(settings.affixPrefixes())
                .containsExactly("abstract", "base", "default", "generic", "simple")
                .doesNotContain("ibatis", "mybatis", "jpa", "hibernate", "spring");
        assertThat(settings.affixSuffixes()).containsExactly(
                "impl", "dao", "repository", "service", "controller", "manager",
                "provider", "factory", "bean", "entity", "dto", "vo");
    }

    @Test
    void defaultsStripLayeringAffixesButKeepFrameworkPrefixInCore() {
        SearchSettings d = SearchSettings.DEFAULT;
        assertThat(AffixStripper.domainCore("AbstractOrganizationServiceImpl", d.affixPrefixes(), d.affixSuffixes()))
                .containsExactly("organization");
        // ibatis is not a default prefix, so it stays in the core — the subset rule still qualifies a
        // query core of [organization].
        List<String> core = AffixStripper.domainCore("IbatisOrganizationDao", d.affixPrefixes(), d.affixSuffixes());
        assertThat(core).containsExactly("ibatis", "organization");
        assertThat(core).containsAll(List.of("organization"));
    }

    @Test
    void customAffixListsReplaceDefaultsAndEmitNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        SearchSettings settings = SearchSettings.fromProfile(
                profile(Map.of("affixPrefixes", List.of("Acme"), "affixSuffixes", List.of("Gateway"))),
                sink::add);

        assertThat(sink).isEmpty();
        assertThat(settings.affixPrefixes()).containsExactly("acme");
        assertThat(settings.affixSuffixes()).containsExactly("gateway");
        assertThat(AffixStripper.domainCore("AcmeOrganizationGateway", settings.affixPrefixes(), settings.affixSuffixes()))
                .containsExactly("organization");
        // Default suffix "Dao" is NOT in the custom list, so it is no longer stripped.
        assertThat(AffixStripper.domainCore("OrganizationDao", settings.affixPrefixes(), settings.affixSuffixes()))
                .containsExactly("organization", "dao");
    }

    @Test
    void malformedAffixPrefixesFallsBackToDefaultAndEmitsOneActionableDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        SearchSettings settings = SearchSettings.fromProfile(
                profile(Map.of("affixPrefixes", "not-a-list")), sink::add);

        // Falls back to the default prefix list; suffixes remain default; search not failed.
        assertThat(settings.affixPrefixes()).isEqualTo(SearchSettings.DEFAULT_AFFIX_PREFIXES);
        assertThat(settings.affixSuffixes()).isEqualTo(SearchSettings.DEFAULT_AFFIX_SUFFIXES);
        assertThat(sink).hasSize(1);
        Diagnostic diagnostic = sink.get(0);
        assertThat(diagnostic.code()).isEqualTo("search.malformed_settings");
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.producer()).isEqualTo("search");
        assertThat(diagnostic.message()).contains("pluginSettings.search.affixPrefixes").contains("List");
        assertThat(diagnostic.details()).containsEntry("key", "pluginSettings.search.affixPrefixes")
                .containsEntry("observedType", "String");
        assertThat(diagnostic.recommendedAction()).contains("affixPrefixes");
    }

    @Test
    void blankElementInAffixListFallsBackToDefaultWithDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        SearchSettings settings = SearchSettings.fromProfile(
                profile(Map.of("affixSuffixes", List.of("Dao", "  "))), sink::add);

        assertThat(settings.affixSuffixes()).isEqualTo(SearchSettings.DEFAULT_AFFIX_SUFFIXES);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("pluginSettings.search.affixSuffixes");
        assertThat(sink.get(0).recommendedAction()).contains("affixSuffixes");
    }

    private static ProjectProfile profile(Map<String, Object> searchSettings) {
        return new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("search", searchSettings), List.of(), Map.of(), null);
    }
}
