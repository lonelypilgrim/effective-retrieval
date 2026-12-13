package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class GradleProjectRootDetectorTest {
    @TempDir
    Path projectRoot;

    @Test
    void detectsStaticGradleIncludesRootsAndOrdersByRootPath() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        pluginManagement { repositories { gradlePluginPortal() } }
                        // include "commented"
                        include "service-api", ":web:admin"
                        include(':batch')
                        """)
                .gradleMainJava("service-api", "ServiceApi.java", "class ServiceApi {}")
                .gradleMainResource("service-api", "service.xml", "<service/>")
                .gradleMainJava("web/admin", "AdminController.java", "class AdminController {}")
                .gradleMainJava("batch", "BatchJob.java", "class BatchJob {}");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("batch", "service-api", "web/admin");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "batch/src/main/java",
                        "service-api/src/main/java",
                        "service-api/src/main/resources",
                        "web/admin/src/main/java");
        assertThat(inventory.roots()).extracting(root -> root.kind().name())
                .containsExactly("java.source", "java.source", "resource.main", "java.source");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("gradle-inferred", "gradle-inferred", "gradle-inferred", "gradle-inferred");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("batch", "service-api", "service-api", "web/admin");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void ignoresCommentedIncludesStringNoiseAndUnsupportedDynamicIncludes() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradleKts("""
                        // include("commented")
                        val sample = "include(\\":literal-noise\\")"
                        activeComponents().forEach { include(it) }
                        include("static-one")
                        """)
                .gradleMainJava("commented", "Commented.java", "class Commented {}")
                .gradleMainJava("literal-noise", "Noise.java", "class Noise {}")
                .gradleMainJava("static-one", "StaticOne.java", "class StaticOne {}");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("static-one");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("static-one/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_skipped");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("settingsPath", "settings.gradle.kts")
                .containsEntry("reason", "unsupported_dynamic_include");
    }

    @Test
    void mergesSettingsGradleAndKtsProjectsWithoutDuplicateRoots() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "shared-service"
                        include "groovy-only"
                        """)
                .settingsGradleKts("""
                        include("shared-service")
                        include(":kotlin:only")
                        """)
                .gradleMainJava("shared-service", "SharedService.java", "class SharedService {}")
                .gradleMainResource("shared-service", "shared.properties", "name=shared")
                .gradleMainJava("groovy-only", "GroovyOnly.java", "class GroovyOnly {}")
                .gradleMainResource("kotlin/only", "kotlin.properties", "name=kotlin");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("groovy-only", "kotlin/only", "shared-service");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "groovy-only/src/main/java",
                        "kotlin/only/src/main/resources",
                        "shared-service/src/main/java",
                        "shared-service/src/main/resources");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("groovy-only", "kotlin/only", "shared-service", "shared-service");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void skipsSourceRootsThatResolveOutsideProjectRootEvenWhenProjectDirectoryIsInside() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-outside-gradle-source");
        Files.createDirectories(outside.resolve("real-java"));
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "linked-source"
                        include "safe-source"
                        """)
                .gradleMainResource("linked-source", "linked.properties", "name=linked")
                .gradleMainJava("safe-source", "SafeSource.java", "class SafeSource {}");
        Files.createDirectories(projectRoot.resolve("linked-source/src/main"));
        Files.createSymbolicLink(projectRoot.resolve("linked-source/src/main/java"), outside.resolve("real-java"));

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("linked-source", "safe-source");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "linked-source/src/main/resources",
                        "safe-source/src/main/java");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("gradle-inferred", "gradle-inferred");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("symlink_escapes_project_root");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("modulePath", "linked-source")
                .containsEntry("root", "linked-source/src/main/java");
    }

    @Test
    void skipsHiddenWorkspaceAndGeneratedGradleProjectPathsBeforeRootInference() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include ".effective-retrieval"
                        include ".hidden-service"
                        include "build"
                        include "generated-sources"
                        include "visible-service"
                        """)
                .gradleMainJava(".effective-retrieval", "Workspace.java", "class Workspace {}")
                .gradleMainJava(".hidden-service", "HiddenService.java", "class HiddenService {}")
                .gradleMainJava("build", "BuildOutput.java", "class BuildOutput {}")
                .gradleMainJava("generated-sources", "Generated.java", "class Generated {}")
                .gradleMainJava("visible-service", "VisibleService.java", "class VisibleService {}");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("visible-service");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("visible-service/src/main/java");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(
                        "workspace_metadata",
                        "hidden_component",
                        "generated_or_build_output",
                        "generated_or_build_output");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("root"))
                .containsExactly(".effective-retrieval", ".hidden-service", "build", "generated-sources");
    }

    @Test
    void diagnosesMissingInvalidMalformedAndSymlinkEscapedProjects() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-outside-gradle");
        Files.createDirectories(outside.resolve("src/main/java"));
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "valid"
                        include "missing"
                        include "../outside"
                        include "linked"
                        include(
                        """)
                .gradleMainJava("valid", "Valid.java", "class Valid {}");
        Files.createSymbolicLink(projectRoot.resolve("linked"), outside);

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("valid");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("valid/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(
                        "invalid_gradle_project_path",
                        "symlink_escapes_project_root",
                        "malformed_gradle_settings",
                        "missing_gradle_project");
    }

    // ---- Feature 349 (T048–T049): all four kinds, iff the directory exists (FR-010) ----------

    @Test
    void attachesJavaTestAndResourceTestWhenThoseDirectoriesExist() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("include \"svc\"\n")
                .gradleMainJava("svc", "Main.java", "class Main {}")
                .gradleTestJava("svc", "MainTest.java", "class MainTest {}")
                .gradleMainResource("svc", "app.properties", "a=b")
                .gradleTestResource("svc", "test.properties", "c=d");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.roots())
                .extracting(root -> root.kind().name(), ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("java.source", "svc/src/main/java", "gradle-inferred"),
                        tuple("java.test", "svc/src/test/java", "gradle-inferred"),
                        tuple("resource.main", "svc/src/main/resources", "gradle-inferred"),
                        tuple("resource.test", "svc/src/test/resources", "gradle-inferred"));
    }

    @Test
    void attachesNothingForAConventionDirectoryThatDoesNotExistAndDiagnosesNothing() throws Exception {
        // Gradle's conventions do not require a convention directory to exist, so its absence is
        // normal. Diagnosing it would put a WARN on every module without tests.
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("include \"svc\"\n")
                .gradleMainJava("svc", "Main.java", "class Main {}");

        ProjectRootInventory inventory = new GradleProjectRootDetector().detect(projectRoot);

        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("svc/src/main/java");
        assertThat(inventory.diagnostics()).isEmpty();
    }

    @Test
    void aTestOnlyModuleResolvesItsTestRootsWithNoMainSourceAtAll() throws Exception {
        // fineract's shape in miniature: the module has tests and the detector must reach them.
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("include \"itests\"\n")
                .gradleTestJava("itests", "IT.java", "class IT {}");

        assertThat(new GradleProjectRootDetector().detect(projectRoot).roots())
                .extracting(root -> root.kind().name(), ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(tuple("java.test", "itests/src/test/java"));
    }
}
