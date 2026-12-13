package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 070 — {@link StrutsSettings} parsing: defaults, opt-in flag, pattern
 * scoping, and per-key {@code struts-xml.malformed_settings} behavior (mirrors
 * the SearchSettings precedent). Exact assertions on diagnostics + parsed values.
 */
class StrutsSettingsTest {

    @Test
    void absentSettingsDefaultToEnabledWithNoWarning() {
        // Feature 079: default ON.
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(profile(Map.of()), diags::add);

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(diags).isEmpty();
    }

    @Test
    void nullProfileDefaultsToEnabled() {
        StrutsSettings settings = StrutsSettings.from(null, d -> { });
        assertThat(settings.enabled()).isTrue();
        assertThat(settings.actionPathPatterns()).containsExactly("/**");
    }

    @Test
    void explicitTrueAndPatternsParsed() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of("/admin/**", "/sign/**"))), diags::add);

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.actionPathPatterns()).containsExactly("/admin/**", "/sign/**");
        assertThat(diags).isEmpty();
    }

    @Test
    void malformedEnabledFlagDefaultsToTrueWithOneWarn() {
        // Feature 079: malformed → the default (ON), still one WARN.
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap("yes", List.of("/**"))), diags::add);

        assertThat(settings.enabled()).isTrue();
        assertThat(warns(diags)).hasSize(1);
        assertThat(warns(diags).get(0).details())
                .containsEntry("key", "pluginSettings.struts-xml.resolveByActionPath");
    }

    @Test
    void malformedPatternsTypeDefaultsWithOneWarn() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, "not-a-list")), diags::add);

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(warns(diags)).hasSize(1);
        assertThat(warns(diags).get(0).details())
                .containsEntry("key", "pluginSettings.struts-xml.actionPathPatterns");
    }

    @Test
    void emptyPatternListTreatedAsMalformed() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of())), diags::add);

        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(warns(diags)).hasSize(1);
    }

    @Test
    void nonStringPatternElementTreatedAsMalformed() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of("/ok/**", 42))), diags::add);

        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(warns(diags)).hasSize(1);
    }

    @Test
    void strutsEntryWrongTypeDefaultsWithOneWarn() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(Map.of("struts-xml", "not-a-map")), diags::add);

        assertThat(settings.enabled()).isTrue(); // Feature 079: malformed sub-map → default ON
        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(warns(diags)).hasSize(1);
    }

    @Test
    void bothKeysMalformedEmitsOneWarnPerKey() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings.from(profile(strutsMap("yes", 42)), diags::add);

        assertThat(warns(diags)).hasSize(2);
    }

    @Test
    void pathMatchesRespectsConfiguredPatterns() {
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of("/admin/**"))), d -> { });

        assertThat(settings.pathMatches("/admin/x")).isTrue();
        assertThat(settings.pathMatches("/admin/x/y")).isTrue();
        assertThat(settings.pathMatches("/public/y")).isFalse();
        assertThat(settings.pathMatches(null)).isFalse();
        assertThat(settings.pathMatches("")).isFalse();
    }

    @Test
    void strutsEntryPresentButEmptyMapDefaultsNoWarn() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(Map.of("struts-xml", Map.of())), diags::add);

        assertThat(settings.enabled()).isTrue(); // Feature 079: empty struts-xml map → default ON
        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(diags).isEmpty();
    }

    @Test
    void explicitFalseDisablesWithNoWarn() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(false, List.of("/admin/**"))), diags::add);

        assertThat(settings.enabled()).isFalse();
        assertThat(settings.actionPathPatterns()).containsExactly("/admin/**");
        assertThat(diags).isEmpty();
    }

    @Test
    void singlePatternReplacesDefault() {
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of("/sign/**"))), d -> { });

        assertThat(settings.actionPathPatterns()).containsExactly("/sign/**");
        assertThat(settings.pathMatches("/sign/now")).isTrue();
        assertThat(settings.pathMatches("/admin/x")).isFalse();
    }

    @Test
    void multiplePatternsMatchIfAnyMatches() {
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, List.of("/admin/**", "/sign/**"))), d -> { });

        assertThat(settings.pathMatches("/admin/x")).isTrue();
        assertThat(settings.pathMatches("/sign/y")).isTrue();
        assertThat(settings.pathMatches("/public/z")).isFalse();
    }

    @Test
    void blankPatternElementIsMalformed() {
        List<Diagnostic> diags = new ArrayList<>();
        StrutsSettings settings = StrutsSettings.from(
                profile(strutsMap(true, java.util.Arrays.asList("/ok/**", "   "))), diags::add);

        assertThat(settings.actionPathPatterns()).containsExactly("/**");
        assertThat(warns(diags)).hasSize(1);
    }

    // ---- fixtures ----

    private static List<Diagnostic> warns(List<Diagnostic> diags) {
        return diags.stream()
                .filter(d -> "struts-xml.malformed_settings".equals(d.code())).toList();
    }

    /** Builds a full pluginSettings map: {@code {"struts-xml": {resolveByActionPath, actionPathPatterns}}}. */
    private static Map<String, Object> strutsMap(Object resolveByActionPath, Object actionPathPatterns) {
        return Map.of("struts-xml", Map.of("resolveByActionPath", resolveByActionPath,
                "actionPathPatterns", actionPathPatterns));
    }

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
