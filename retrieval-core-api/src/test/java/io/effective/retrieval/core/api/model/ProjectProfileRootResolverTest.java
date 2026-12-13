package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProjectProfileRootResolverTest {
    @Test
    void exposesExactBuiltInRootKindNames() {
        assertThat(ProjectProfileRootKinds.JAVA_SOURCE.name()).isEqualTo("java.source");
        assertThat(ProjectProfileRootKinds.JAVA_TEST.name()).isEqualTo("java.test");
        assertThat(ProjectProfileRootKinds.RESOURCE_MAIN.name()).isEqualTo("resource.main");
        assertThat(ProjectProfileRootKinds.RESOURCE_TEST.name()).isEqualTo("resource.test");
        assertThat(ProjectProfileRootKinds.WEB_RESOURCE.name()).isEqualTo("web.resource");
        assertThat(ProjectProfileRootKinds.SQL_SOURCE.name()).isEqualTo("sql.source");
        assertThat(ProjectProfileRootKinds.JSP_SOURCE.name()).isEqualTo("jsp.source");
        assertThat(ProjectProfileRootKinds.FTL_SOURCE.name()).isEqualTo("ftl.source");
        assertThat(ProjectProfileRootKinds.GENERATED_SOURCE.name()).isEqualTo("generated.source");
    }

    @Test
    void rejectsBlankInvalidAndUppercaseRootKindNames() {
        assertThatThrownBy(() -> ProjectProfileRootKind.of(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("project profile root kind");
        assertThatThrownBy(() -> ProjectProfileRootKind.of("Java.Source"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("project profile root kind");
        assertThatThrownBy(() -> ProjectProfileRootKind.of("java/source"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("project profile root kind");
    }

    @Test
    void resolvesStandardKeysLegacyAliasesAndPluginDefinedKindsInDeterministicOrder() {
        ProjectProfile profile = profile(Map.of(
                "java.source", List.of("custom/main/java", "duplicate/path"),
                "java", List.of("legacy/main/java", "duplicate/path"),
                "tests", List.of("legacy/test/java"),
                "vendor.plugin_root", List.of("vendor/src")
        ));

        List<ProjectProfileRootResolver.ResolvedRoot> roots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKind.of("vendor.plugin_root"));

        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("custom/main/java", "duplicate/path", "legacy/main/java",
                        "legacy/test/java", "vendor/src");
        assertThat(roots)
                .extracting(root -> root.kind().name())
                .containsExactly("java.source", "java.source", "java.source", "java.test",
                        "vendor.plugin_root");
        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::configuredKey)
                .containsExactly("java.source", "java.source", "java", "tests", "vendor.plugin_root");
        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("explicit", "explicit", "explicit", "explicit", "explicit");
        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::included)
                .containsExactly(true, true, true, true, true);
    }

    @Test
    void resolvesMavenTestResourcesAliasToResourceTest() {
        ProjectProfile profile = profile(Map.of(
                "testResources", List.of("src/test/resources")
        ));

        List<ProjectProfileRootResolver.ResolvedRoot> roots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.RESOURCE_TEST);

        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("src/test/resources");
        assertThat(roots)
                .extracting(root -> root.kind().name())
                .containsExactly("resource.test");
        assertThat(roots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::configuredKey)
                .containsExactly("testResources");
    }

    @Test
    void ignoresUnknownKeysUnlessThePluginRequestsThatNamespacedKind() {
        ProjectProfile profile = profile(Map.of(
                "unused.plugin_root", List.of("unused"),
                "java", List.of("src/main/java")
        ));

        List<ProjectProfileRootResolver.ResolvedRoot> javaOnly = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE);
        List<ProjectProfileRootResolver.ResolvedRoot> requestedUnknown = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKind.of("unused.plugin_root"));

        assertThat(javaOnly)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("src/main/java");
        assertThat(requestedUnknown)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("unused");
    }

    @Test
    void generatedSourceIsOnlyReturnedWhenExplicitlyRequested() {
        ProjectProfile profile = profile(Map.of(
                "generated.source", List.of("target/generated-sources/annotations"),
                "java", List.of("src/main/java")
        ));

        List<ProjectProfileRootResolver.ResolvedRoot> javaRoots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE);
        List<ProjectProfileRootResolver.ResolvedRoot> generatedRoots = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.GENERATED_SOURCE);

        assertThat(javaRoots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("src/main/java");
        assertThat(generatedRoots)
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("target/generated-sources/annotations");
    }

    @Test
    void resolvedRootsCarryExplicitOriginDefaultsAndOptionalModuleSkipMetadata() {
        ProjectProfileRootResolver.ResolvedRoot explicit = new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.RESOURCE_MAIN, "resources", "src/main/resources");
        ProjectProfileRootResolver.ResolvedRoot inferred = new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "orders/src/main/java",
                "maven-inferred", "orders", true, null);
        ProjectProfileRootResolver.ResolvedRoot skipped = new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "missing/src/main/java",
                "maven-inferred", "missing", false, "missing_directory");

        assertThat(explicit.origin()).isEqualTo("explicit");
        assertThat(explicit.modulePath()).isNull();
        assertThat(explicit.included()).isTrue();
        assertThat(explicit.skipReason()).isNull();
        assertThat(inferred.modulePath()).isEqualTo("orders");
        assertThat(inferred.skipReason()).isNull();
        assertThat(skipped.included()).isFalse();
        assertThat(skipped.skipReason()).isEqualTo("missing_directory");
    }

    @Test
    void rootOriginMetadataRejectsBlankOriginAndSkipReasonForIncludedRoots() {
        assertThatThrownBy(() -> new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "src/main/java",
                " ", null, true, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("origin is required");

        assertThatThrownBy(() -> new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "src/main/java",
                "fallback", null, true, "missing_directory"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("skipReason requires excluded root");
    }

    @Test
    void nullProfileNullRootsAndBlankPathsResolveToEmptyList() {
        ProjectProfile profile = profile(Map.of(
                "java", java.util.Arrays.asList(" ", null, "\t")
        ));

        assertThat(ProjectProfileRootResolver.resolve(null, ProjectProfileRootKinds.JAVA_SOURCE)).isEmpty();
        assertThat(ProjectProfileRootResolver.resolve(profile)).isEmpty();
        assertThat(ProjectProfileRootResolver.resolve(profile, ProjectProfileRootKinds.JAVA_SOURCE)).isEmpty();
    }

    private ProjectProfile profile(Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(), List.of(), sourceRoots,
                "generation-1");
    }
}
