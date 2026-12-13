package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 466 (FR-004): {@link PluginRootResolver.ResolvedScope#fromPluginSettings()} is true exactly
 * when {@code resolveScope} took the valid {@code pluginSettings.<id>.roots} arm, including when every
 * configured root is missing, and false on the malformed-fallback, sourceRoots and defaults arms.
 */
class PluginRootResolverScopeOriginTest {

    private static final String PLUGIN_ID = "demo-plugin";
    private static final List<String> DEFAULTS = List.of("src/main");

    @TempDir
    Path projectRoot;

    @Test
    void validOverrideIsFromPluginSettings() throws IOException {
        Files.createDirectories(projectRoot.resolve("custom"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = resolve(
                profile(Map.of(PLUGIN_ID, Map.of("roots", List.of("custom"))), Map.of()), sink);

        assertThat(scope.includedPaths()).containsExactly(projectRoot.resolve("custom").toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
        assertThat(scope.fromPluginSettings()).isTrue();
    }

    @Test
    void validOverrideWhoseRootsAreAllMissingIsFromPluginSettings() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = resolve(
                profile(Map.of(PLUGIN_ID, Map.of("roots", List.of("nope"))), Map.of()), sink);

        assertThat(scope.includedPaths()).isEmpty();
        assertThat(sink).extracting(Diagnostic::code).containsExactly(PLUGIN_ID + ".no_roots_match");
        assertThat(scope.fromPluginSettings()).isTrue();
    }

    static Stream<Arguments> malformedOverrides() {
        return Stream.of(
                Arguments.of("non-list", "custom"),
                Arguments.of("empty list", List.of()),
                Arguments.of("absolute path", List.of("/etc/templates")),
                Arguments.of("traversal", List.of("../escape")),
                Arguments.of("non-string entry", List.of(42)),
                Arguments.of("blank entry", List.of("   ")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedOverrides")
    void malformedOverrideFallsBackAndIsNotFromPluginSettings(String rule, Object roots) throws IOException {
        Files.createDirectories(projectRoot.resolve("custom"));
        Files.createDirectories(projectRoot.resolve("src/main"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = resolve(
                profile(Map.of(PLUGIN_ID, Map.of("roots", roots)), Map.of()), sink);

        assertThat(sink).extracting(Diagnostic::code).containsExactly(PLUGIN_ID + ".malformed_settings");
        assertFallbackArm(scope);
        assertThat(scope.fromPluginSettings()).as(rule).isFalse();
    }

    @Test
    void sourceRootsArmIsNotFromPluginSettings() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/resources"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = resolve(profile(Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources"))), sink);

        assertFallbackArm(scope);
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::origin).containsExactly("sourceRoots");
        assertThat(scope.fromPluginSettings()).isFalse();
    }

    @Test
    void defaultsArmIsNotFromPluginSettings() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main"));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = resolve(profile(Map.of(), Map.of()), sink);

        assertFallbackArm(scope);
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::origin).containsExactly("default");
        assertThat(sink).isEmpty();
        assertThat(scope.fromPluginSettings()).isFalse();
    }

    @Test
    void overrideRootsCarryTheOriginConstant() throws IOException {
        Files.createDirectories(projectRoot.resolve("custom"));

        PluginRootResolver.ResolvedScope scope = resolve(
                profile(Map.of(PLUGIN_ID, Map.of("roots", List.of("custom", "missing"))), Map.of()),
                new ArrayList<>());

        assertThat(PluginRootResolver.ORIGIN_PLUGIN_SETTINGS).isEqualTo("plugin-settings");
        assertThat(scope.roots()).hasSize(2)
                .allSatisfy(root -> assertThat(PluginRootResolver.ORIGIN_PLUGIN_SETTINGS.equals(root.origin())).isTrue());
    }

    /** S6d precondition: the scope came from a non-override arm and holds at least one root. */
    private static void assertFallbackArm(PluginRootResolver.ResolvedScope scope) {
        assertThat(scope.roots()).isNotEmpty();
        assertThat(scope.roots()).allSatisfy(root -> assertThat(root.origin()).isIn("sourceRoots", "default"));
    }

    private PluginRootResolver.ResolvedScope resolve(ProjectProfile profile, List<Diagnostic> sink) {
        return PluginRootResolver.resolveScope(profile, PLUGIN_ID, projectRoot, DEFAULTS, sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                sourceRoots, null);
    }
}
