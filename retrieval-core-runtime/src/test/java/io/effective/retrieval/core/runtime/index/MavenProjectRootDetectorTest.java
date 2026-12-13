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

class MavenProjectRootDetectorTest {
    @TempDir
    Path projectRoot;

    @Test
    void detectsMavenModulesRootsInDeterministicOrderAndExcludesBuildOutputs() throws Exception {
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("web", "com/example/WebController.java", "package com.example; class WebController {}")
                .testJava("web", "com/example/WebControllerTest.java", "package com.example; class WebControllerTest {}")
                .mainJava("accounts", "com/example/AccountService.java", "package com.example; class AccountService {}")
                .mainResource("accounts", "mappers/AccountMapper.xml", "<mapper namespace=\"AccountMapper\"/>")
                .build();
        Path targetGenerated = projectRoot.resolve("accounts/target/generated-sources/com/example/Generated.java");
        Files.createDirectories(targetGenerated.getParent());
        Files.writeString(targetGenerated, "package com.example; class Generated {}");

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.rootPom()).isEqualTo("pom.xml");
        assertThat(inventory.modules()).containsExactly("accounts", "web");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "accounts/src/main/java",
                        "accounts/src/main/resources",
                        "web/src/main/java",
                        "web/src/test/java");
        assertThat(inventory.roots()).extracting(root -> root.kind().name())
                .containsExactly("java.source", "resource.main", "java.source", "java.test");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("maven-inferred", "maven-inferred", "maven-inferred", "maven-inferred");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("accounts", "accounts", "web", "web");
        assertThat(inventory.roots()).allSatisfy(root -> assertThat(root.included()).isTrue());
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .doesNotContain("accounts/target/generated-sources");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void recursivelyDiscoversNestedAggregatorModulesInDeterministicOrder() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("fixture-service", "fixture-aggregator"));
        write(projectRoot.resolve("fixture-service/pom.xml"), pom());
        write(projectRoot.resolve("fixture-service/src/main/java/FixtureService.java"), "class FixtureService {}");
        write(projectRoot.resolve("fixture-aggregator/pom.xml"), pom("fixture-web", "fixture-domain"));
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/pom.xml"), pom());
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/src/main/java/FixtureDomainService.java"),
                "class FixtureDomainService {}");
        write(projectRoot.resolve("fixture-aggregator/fixture-web/pom.xml"), pom());
        write(projectRoot.resolve("fixture-aggregator/fixture-web/src/main/resources/web.xml"), "<web-app/>");

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).containsExactly(
                "fixture-aggregator",
                "fixture-aggregator/fixture-domain",
                "fixture-aggregator/fixture-web",
                "fixture-service");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "fixture-aggregator/fixture-domain/src/main/java",
                        "fixture-aggregator/fixture-web/src/main/resources",
                        "fixture-service/src/main/java");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly(
                        "fixture-aggregator/fixture-domain",
                        "fixture-aggregator/fixture-web",
                        "fixture-service");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void preservesAggregatorOnlyModulesAndDiagnosesMissingNestedModules() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("fixture-aggregator"));
        write(projectRoot.resolve("fixture-aggregator/pom.xml"), pom("fixture-domain", "fixture-missing"));
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/pom.xml"), pom());
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/src/main/java/FixtureDomainService.java"),
                "class FixtureDomainService {}");

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).containsExactly("fixture-aggregator", "fixture-aggregator/fixture-domain");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("fixture-aggregator/fixture-domain/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_skipped");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("modulePath", "fixture-aggregator/fixture-missing")
                .containsEntry("reason", "missing_module_directory");
    }

    @Test
    void doesNotLoadExternalDtdWhenReadingPomModules() throws Exception {
        write(projectRoot.resolve("pom.xml"), """
                <!DOCTYPE project SYSTEM "file:///definitely-not-present/effective-retrieval.dtd">
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>orders</module>
                  </modules>
                </project>
                """);
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).containsExactly("orders");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("orders/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void diagnosesMalformedPomWithoutSilentlyFallingBack() throws Exception {
        write(projectRoot.resolve("pom.xml"), """
                <project>
                  <modules>
                    <module>orders</module>
                """);

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).isEmpty();
        assertThat(inventory.roots()).isEmpty();
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_skipped");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("pomPath", "pom.xml")
                .containsEntry("reason", "pom_parse_failed");
    }

    @Test
    void diagnosesOutOfBoundsModulePathsAndKeepsValidModules() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("../outside-project", "orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).containsExactly("orders");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("orders/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_skipped");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("pomPath", "pom.xml")
                .containsEntry("modulePath", "../outside-project")
                .containsEntry("reason", "invalid_module_path");
    }

    @Test
    void diagnosesMissingModuleDirectoriesAndKeepsRemainingModules() throws Exception {
        MonolithFixtureBuilder.at(projectRoot).mainJava("orders", "OrderService.java", "class OrderService {}")
                .build();
        Files.writeString(projectRoot.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>missing</module>
                    <module>orders</module>
                  </modules>
                </project>
                """);

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).containsExactly("orders");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("orders/src/main/java");
        assertThat(inventory.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_skipped");
        assertThat(inventory.diagnostics().getFirst().details())
                .containsEntry("modulePath", "missing")
                .containsEntry("reason", "missing_module_directory");
    }

    @Test
    void returnsEmptyInventoryWhenNoRootPomIsPresent() {
        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.rootPom()).isNull();
        assertThat(inventory.modules()).isEmpty();
        assertThat(inventory.roots()).isEmpty();
        // CHANGED BY FEATURE 349 (FR-022). This detector used to emit
        // `profile.source_root_fallback` here. A missing root pom is not a fallback — it is one
        // detector finding nothing, which is ordinary on every Gradle, component and Bazel
        // repository, and the diagnostic now has one producer and one condition: the resolver's
        // terminal branch, when the COMPLETE scan produced no roots. The `missing_root_pom` reason
        // is retained and still reachable there, asserted in ProjectProfileResolverTest.
        assertThat(inventory.diagnostics()).isEmpty();
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    // ---- Feature 349 (T047–T048): the root project's own directories (FR-010a / FR-010b) -----

    @Test
    void aRootPomWithNoModulesAttachesItsOwnFourKinds() throws Exception {
        // Before this feature such a project resolved ZERO Maven roots: collectModules is seeded
        // from the root pom's declared modules and addRootIfPresent runs per declared module, never
        // for the root project itself. With no <modules> the loop body never executed.
        write(projectRoot.resolve("pom.xml"), "<project><artifactId>solo</artifactId></project>");
        Files.createDirectories(projectRoot.resolve("src/main/java"));
        Files.createDirectories(projectRoot.resolve("src/test/java"));
        Files.createDirectories(projectRoot.resolve("src/main/resources"));
        Files.createDirectories(projectRoot.resolve("src/test/resources"));

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.roots())
                .extracting(root -> root.kind().name(), ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin,
                        ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactlyInAnyOrder(
                        tuple("java.source", "src/main/java", "maven-inferred", "root"),
                        tuple("java.test", "src/test/java", "maven-inferred", "root"),
                        tuple("resource.main", "src/main/resources", "maven-inferred", "root"),
                        tuple("resource.test", "src/test/resources", "maven-inferred", "root"));
        assertThat(inventory.modules()).contains("root");
    }

    @Test
    void aRootPomWithNoModulesAttachesOnlyTheDirectoriesThatExist() throws Exception {
        write(projectRoot.resolve("pom.xml"), "<project><artifactId>solo</artifactId></project>");
        Files.createDirectories(projectRoot.resolve("src/main/java"));

        assertThat(new MavenProjectRootDetector().detect(projectRoot).roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("src/main/java");
    }

    @Test
    void anUnparseablePomIsNotTreatedAsASingleModuleProject() throws Exception {
        // A malformed pom yields zero declared modules, exactly like a single-module project does.
        // Attaching the root project's directories on that basis would resolve roots for a project
        // whose descriptor could not be read. Found by the shipped
        // diagnosesMalformedPomWithoutSilentlyFallingBack test when FR-010a first landed.
        write(projectRoot.resolve("pom.xml"), "<project><modules><module>orders</module>");
        Files.createDirectories(projectRoot.resolve("src/main/java"));

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.roots()).isEmpty();
        assertThat(inventory.modules()).isEmpty();
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("pom_parse_failed");
    }

    @Test
    void aPomDeclaringONLYINVALIDModulesIsAnAggregatorNotASingleModuleProject() throws Exception {
        // FR-010a distinguishes "declared no <modules>" from "declared modules that were all
        // rejected". Both leave the validated list empty, so only the RAW element count tells them
        // apart. Found by MavenReactorReaderDetectorParityTest, which asserts the detector discovers
        // nothing when the sole declared module escapes the project root.
        write(projectRoot.resolve("pom.xml"),
                "<project><modules><module>../evil</module></modules></project>");
        Files.createDirectories(projectRoot.resolve("src/main/java"));

        MavenProjectRootDetector.MavenModuleInventory inventory =
                new MavenProjectRootDetector().detect(projectRoot);

        assertThat(inventory.modules()).isEmpty();
        assertThat(inventory.roots()).isEmpty();
        assertThat(inventory.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("invalid_module_path");
    }

    @Test
    void anAggregatorRootsOwnDirectoriesAreDeliberatelyLeftToTheComplement() throws Exception {
        // FR-010b: the opposite answer from the case above, on purpose. The complement resolves
        // these with origin filesystem-complement, and the asymmetry is a documented decision
        // rather than an inconsistency to be discovered later.
        write(projectRoot.resolve("pom.xml"),
                "<project><modules><module>child</module></modules></project>");
        write(projectRoot.resolve("child/pom.xml"), "<project><artifactId>child</artifactId></project>");
        Files.createDirectories(projectRoot.resolve("src/main/java"));
        Files.createDirectories(projectRoot.resolve("child/src/main/java"));

        assertThat(new MavenProjectRootDetector().detect(projectRoot).roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("child/src/main/java");
    }
}
