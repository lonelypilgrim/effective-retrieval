package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ComponentLayoutRootDetectorTest {
    @TempDir
    Path projectRoot;

    @Test
    void detectsKnownContainerComponentRootsInDeterministicOrder() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainJava("framework", "entity", "EntityService.java", "class EntityService {}")
                .componentMainResource("framework", "entity", "entitymodel.xml", "<entitymodel/>")
                .componentMainJava("applications", "order", "OrderApplication.java", "class OrderApplication {}")
                .componentMainResource("themes", "common-theme", "theme.properties", "name=common")
                .componentMainJava("plugins", "shipping", "ShippingPlugin.java", "class ShippingPlugin {}");

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly(
                "applications/order",
                "framework/entity",
                "plugins/shipping",
                "themes/common-theme");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "applications/order/src/main/java",
                        "framework/entity/src/main/java",
                        "framework/entity/src/main/resources",
                        "plugins/shipping/src/main/java",
                        "themes/common-theme/src/main/resources");
        assertThat(inventory.roots()).extracting(root -> root.kind().name())
                .containsExactly("java.source", "java.source", "resource.main", "java.source", "resource.main");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred", "component-inferred", "component-inferred", "component-inferred",
                        "component-inferred");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void detectsResourceOnlyComponentsAndIgnoresNonDirectoriesWithoutDiagnostics() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainResource("applications", "order", "order-component.xml", "<component/>")
                .componentMainResource("themes", "common", "theme.properties", "name=common");
        Files.createDirectories(projectRoot.resolve("framework"));
        Files.writeString(projectRoot.resolve("framework/README.txt"), "synthetic note");

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("applications/order", "themes/common");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "applications/order/src/main/resources",
                        "themes/common/src/main/resources");
        assertThat(inventory.roots()).extracting(root -> root.kind().name())
                .containsExactly("resource.main", "resource.main");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred", "component-inferred");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void skipsSourceRootsThatResolveOutsideProjectRootButKeepsSafeSiblingRoots() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-outside-component-source");
        Files.createDirectories(outside.resolve("real-java"));
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainResource("framework", "linked-source", "linked.properties", "name=linked")
                .componentMainJava("framework", "safe-source", "SafeComponent.java", "class SafeComponent {}");
        Files.createDirectories(projectRoot.resolve("framework/linked-source/src/main"));
        Files.createSymbolicLink(projectRoot.resolve("framework/linked-source/src/main/java"),
                outside.resolve("real-java"));

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("framework/linked-source", "framework/safe-source");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "framework/linked-source/src/main/resources",
                        "framework/safe-source/src/main/java");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("symlink_escapes_project_root");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("container", "framework")
                .containsEntry("component", "linked-source")
                .containsEntry("root", "framework/linked-source/src/main/java");
    }

    @Test
    void skipsSymlinkEscapedContainerBeforeEnumeratingComponents() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-outside-component-container");
        Files.createDirectories(outside.resolve("external-component/src/main/java"));
        Files.createSymbolicLink(projectRoot.resolve("framework"), outside);
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainJava("applications", "safe", "SafeApplication.java", "class SafeApplication {}");

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("applications/safe");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("applications/safe/src/main/java");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("symlink_escapes_project_root");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("container", "framework")
                .containsEntry("root", "framework");
    }

    @Test
    void skipsHiddenWorkspaceBuildGeneratedAndSymlinkEscapedComponents() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-outside-component");
        Files.createDirectories(outside.resolve("src/main/java"));
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainJava("framework", "valid", "ValidComponent.java", "class ValidComponent {}")
                .componentMainJava("applications", "build", "BuildOutput.java", "class BuildOutput {}")
                .componentMainJava("plugins", "generated-sources", "Generated.java", "class Generated {}")
                .componentMainJava("themes", ".hidden", "Hidden.java", "class Hidden {}")
                .componentMainJava("plugins", ".effective-retrieval", "Workspace.java", "class Workspace {}");
        Files.createSymbolicLink(projectRoot.resolve("framework/linked"), outside);

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.modulePaths()).containsExactly("framework/valid");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("framework/valid/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped");
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(
                        "generated_or_build_output",
                        "symlink_escapes_project_root",
                        "workspace_metadata",
                        "generated_or_build_output",
                        "hidden_component");
    }

    // ---- Feature 349 (T052): all four kinds, iff present (FR-010) ---------------------------

    @Test
    void attachesJavaTestAndResourceTestForAComponentThatHasThem() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainJava("framework", "entity", "Entity.java", "class Entity {}")
                .componentTestJava("framework", "entity", "EntityTest.java", "class EntityTest {}")
                .componentMainResource("framework", "entity", "entity.properties", "a=b")
                .componentTestResource("framework", "entity", "test.properties", "c=d");

        assertThat(new ComponentLayoutRootDetector().detect(projectRoot).roots())
                .extracting(root -> root.kind().name(), ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("java.source", "framework/entity/src/main/java", "component-inferred"),
                        tuple("java.test", "framework/entity/src/test/java", "component-inferred"),
                        tuple("resource.main", "framework/entity/src/main/resources", "component-inferred"),
                        tuple("resource.test", "framework/entity/src/test/resources", "component-inferred"));
    }

    @Test
    void attachesNoTestRootAndNoDiagnosticForAComponentWithoutTestDirectories() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .componentMainJava("applications", "order", "Order.java", "class Order {}");

        ProjectRootInventory inventory = new ComponentLayoutRootDetector().detect(projectRoot);

        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("applications/order/src/main/java");
        assertThat(inventory.diagnostics()).isEmpty();
    }
}
