package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ProjectProfileResolverTest {
    @TempDir
    Path projectRoot;

    @Test
    void perKindOverrideReplacesNamedKindAndKeepsDetectedKinds() throws Exception {
        // Feature 098 (FR-005): override java.source but keep the auto-detected resource.main.
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .mainResource("orders", "mappers/OrderMapper.xml", "<mapper namespace=\"OrderMapper\"/>")
                .build();
        ProjectProfile explicit = profile(Map.of("java.source", List.of("custom/java")));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, explicit);

        // java.source replaced by the profile; resource.main remains auto-detected.
        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.source", List.of("custom/java"),
                "resource.main", List.of("orders/src/main/resources")));
        // The overridden root carries origin="profile"; the kept root keeps its detected origin.
        assertThat(resolved.roots()).filteredOn(root -> root.path().equals("custom/java"))
                .singleElement()
                .satisfies(root -> assertThat(root.origin()).isEqualTo("profile"));
        assertThat(resolved.roots()).filteredOn(root -> root.path().equals("orders/src/main/resources"))
                .singleElement()
                .satisfies(root -> assertThat(root.origin()).isEqualTo("maven-inferred"));
        // A source_root_overridden INFO is emitted for the overridden kind.
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .contains("profile.source_root_overridden");
        assertThat(resolved.diagnostics())
                .filteredOn(d -> d.code().equals("profile.source_root_overridden"))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.details()).containsEntry("kind", "java.source");
                    assertThat(d.details()).containsEntry("paths", List.of("custom/java"));
                });
    }

    @Test
    void legacyAliasOverrideCanonicalizesToKindName() throws Exception {
        // Writing the legacy alias "java" overrides the canonical java.source kind.
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .build();
        ProjectProfile explicit = profile(Map.of("java", List.of("custom/java")));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, explicit);

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("custom/java")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("profile");
    }

    @Test
    void infersMavenModuleRootsWhenExplicitRootsAreAbsent() throws Exception {
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .testJava("orders", "OrderServiceTest.java", "class OrderServiceTest {}")
                .mainResource("orders", "application.yml", "name: orders")
                .build();

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.source", List.of("orders/src/main/java"),
                "java.test", List.of("orders/src/test/java"),
                "resource.main", List.of("orders/src/main/resources")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("maven-inferred", "maven-inferred", "maven-inferred");
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("orders", "orders", "orders");
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_inferred");
        assertThat(resolved.diagnostics().getFirst().details())
                .containsEntry("rootCount", 3)
                .containsEntry("moduleCount", 1);
    }

    @Test
    void infersGradleAndComponentRootsWhenMavenRootsAreAbsent() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "gradle-service"
                        """)
                .gradleMainJava("gradle-service", "GradleService.java", "class GradleService {}")
                .gradleMainResource("gradle-service", "gradle-service.xml", "<service/>")
                .componentMainJava("framework", "entity", "EntityComponent.java", "class EntityComponent {}")
                .componentMainResource("applications", "order", "order-component.xml", "<component/>");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.source", List.of(
                        "framework/entity/src/main/java",
                        "gradle-service/src/main/java"),
                "resource.main", List.of(
                        "applications/order/src/main/resources",
                        "gradle-service/src/main/resources")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "applications/order/src/main/resources",
                        "framework/entity/src/main/java",
                        "gradle-service/src/main/java",
                        "gradle-service/src/main/resources");
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred", "component-inferred", "gradle-inferred", "gradle-inferred");
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_inferred");
        assertThat(resolved.diagnostics().getFirst().details())
                .containsEntry("rootCount", 4)
                .containsEntry("moduleCount", 3);
    }

    @Test
    void everyDetectorContributesAndMavenWinsOnlyWhereTheyOVERLAP() throws Exception {
        // CHANGED BY FEATURE 349 (FR-002a/FR-002b), and NAMED IN THE SPEC as the one shipped
        // expectation this feature deliberately changes. This test used to assert
        // containsExactly("orders/src/main/java") — i.e. that the Gradle and component sources were
        // EXCLUDED because Maven produced roots first. That short-circuit is rider (a) of ROADMAP
        // #186: a repository with a root pom and Gradle submodules never ran the Gradle detector at
        // all. "Maven inference is authoritative" survives as a statement about PRECEDENCE on a
        // SHARED directory (asserted separately), not about suppressing other detectors.
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .build();
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "gradle-service"
                        """)
                .gradleMainJava("gradle-service", "GradleService.java", "class GradleService {}")
                .componentMainJava("framework", "entity", "EntityComponent.java", "class EntityComponent {}");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("orders/src/main/java", "maven-inferred"),
                        tuple("gradle-service/src/main/java", "gradle-inferred"),
                        tuple("framework/entity/src/main/java", "component-inferred"));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_inferred");
    }

    @Test
    void perKindOverrideReplacesAllDetectedRootsOfThatKind() throws Exception {
        // The profile names java.source, so BOTH gradle and component java roots are replaced.
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "gradle-service"
                        """)
                .gradleMainJava("gradle-service", "GradleService.java", "class GradleService {}")
                .componentMainJava("framework", "entity", "EntityComponent.java", "class EntityComponent {}");
        ProjectProfile explicit = profile(Map.of("java.source", List.of("custom/java")));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, explicit);

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("custom/java")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("custom/java");
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("profile");
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .contains("profile.source_root_overridden");
    }

    @Test
    void aTopLevelSourceDirectoryResolvesAsAComplementRootNotAFabricatedFallback() throws Exception {
        // CHANGED BY FEATURE 349 (FR-022b). This test previously asserted origin "fallback" for a
        // top-level src/main/java. The fabricated fallback root is gone: the complement resolves the
        // same directory with real provenance, and the terminal branch now publishes NO root at all.
        // The reason is not cosmetic — a branch that recreates a path from Files.isDirectory alone
        // would re-admit a directory the scan REFUSED (an escaping symlink), bypassing containment.
        Path source = projectRoot.resolve("src/main/java");
        Files.createDirectories(source);

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("src/main/java")));
        assertThat(resolved.roots()).singleElement().satisfies(root -> {
            assertThat(root.path()).isEqualTo("src/main/java");
            assertThat(root.origin()).isEqualTo("filesystem-complement");
            assertThat(root.modulePath()).isNull();
            assertThat(root.included()).isTrue();
        });
        // CHANGED BY FEATURE 349: roots WERE found, so no fallback diagnostic fires at all — the
        // resolution is now an ordinary inferred one.
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_inferred");
        // `missing_root_pom` is no longer emitted here: it rides the terminal diagnostic, which
        // only fires when the COMPLETE scan produced nothing (FR-022a). Roots were found, so it does
        // not fire — and the reason value stays reachable, asserted in
        // missingRootPomAppearsInTheFallbackDetailsIFFThereIsNoRootPom.
        assertThat(resolved.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly((Object) null);
    }

    @Test
    void rootJavaFallbackPreservesGradleAndComponentSkippedCandidateDiagnostics() throws Exception {
        Path outside = Files.createTempDirectory("synthetic-resolver-outside");
        Files.createDirectories(outside.resolve("src/main/java"));
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "missing-gradle"
                        include "linked-gradle"
                        """)
                .componentMainJava("plugins", ".effective-retrieval", "Workspace.java", "class Workspace {}");
        Files.createSymbolicLink(projectRoot.resolve("linked-gradle"), outside);
        Files.createDirectories(projectRoot.resolve("src/main/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("src/main/java")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("src/main/java");
        // CHANGED BY FEATURE 349: origin is now filesystem-complement (FR-022b), and
        // profile.source_root_fallback is absent because roots WERE found — it has one producer and
        // one condition now, the resolver's terminal branch on a completely empty scan (FR-022).
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("filesystem-complement");
        // The skip diagnostics from the named detectors are preserved, which is what this test
        // exists to pin. The fallback diagnostic is gone because roots WERE found.
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_inferred");
        assertThat(resolved.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly(
                        "symlink_escapes_project_root",
                        "missing_gradle_project",
                        "workspace_metadata",
                        null);
    }

    @Test
    void emptyProfilePreservesMavenAndGradleDiagnosticsWhenNoFallbackExists() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "missing-gradle"
                        include ".hidden-gradle"
                        """)
                .gradleMainJava(".hidden-gradle", "HiddenGradle.java", "class HiddenGradle {}");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).isEmpty();
        assertThat(resolved.roots()).isEmpty();
        // CHANGED BY FEATURE 349: the fallback diagnostic is now emitted LAST, by the resolver's
        // terminal branch, instead of FIRST by the Maven detector. One producer, one condition
        // (FR-022) — and `missing_root_pom` moves with it, still reachable (FR-022a).
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        "profile.source_root_skipped",
                        "profile.source_root_skipped",
                        "profile.source_root_fallback");
        assertThat(resolved.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("hidden_component", "missing_gradle_project", "missing_root_pom");
        // marker
        assertThat(resolved.diagnostics()).extracting(diagnostic -> diagnostic.details().get("root"))
                .containsExactly(".hidden-gradle", "missing-gradle", null);
    }

    @Test
    void gradleAndComponentAliasesToSamePhysicalRootAreDeduplicated() throws Exception {
        MultiLayoutFixtureBuilder.at(projectRoot)
                .settingsGradle("""
                        include "zalias-entity"
                        """)
                .componentMainJava("framework", "entity", "EntityComponent.java", "class EntityComponent {}");
        Files.createSymbolicLink(projectRoot.resolve("zalias-entity"), projectRoot.resolve("framework/entity"));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, profile(Map.of()));

        assertThat(resolved.profile().sourceRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("framework/entity/src/main/java")));
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("framework/entity/src/main/java");
        assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred");
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        "profile.source_root_skipped",
                        "profile.source_root_inferred");
        assertThat(resolved.diagnostics().getFirst().details())
                .containsEntry("reason", "duplicate_physical_root")
                .containsEntry("root", "zalias-entity/src/main/java")
                .containsEntry("duplicateOf", "framework/entity/src/main/java");
        assertThat(resolved.diagnostics().get(1).details()).containsEntry("rootCount", 1);
    }

    private ProjectProfile profile(Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(), sourceRoots,
                "profile-hash");
    }

    // =====================================================================================
    // Feature 349 — all four detectors run; the terminal branch publishes nothing.
    // =====================================================================================

    @Test
    void theComplementRunsWhenAROOTPOMEXISTSAndMavenAlreadyProducedRoots() throws Exception {
        // Rules (1) and (3). Every other fixture in this class either has no pom or no undeclared
        // directory, so re-introducing `if (mavenProducedRoots) skipComplement` would redden nothing
        // and both sabotage rows would record a false 0.
        Files.writeString(projectRoot.resolve("pom.xml"),
                "<project><modules><module>declared</module></modules></project>");
        Files.createDirectories(projectRoot.resolve("declared/src/main/java"));
        Files.createDirectories(projectRoot.resolve("orphan/src/main/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("declared/src/main/java", "maven-inferred"),
                        tuple("orphan/src/main/java", "filesystem-complement"));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_fallback");
    }

    @Test
    void theComplementRunsWhenAROOTSETTINGSFILEEXISTS() throws Exception {
        // Rule (2). The settings file must sit AT the indexed root — every other settings fixture
        // puts it under sub/, so a root-settings short-circuit would go unnoticed.
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"named\"\n");
        Files.createDirectories(projectRoot.resolve("named/src/main/java"));
        Files.createDirectories(projectRoot.resolve("unnamed/src/main/java"));

        assertThat(resolve().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("named/src/main/java", "gradle-inferred"),
                        tuple("unnamed/src/main/java", "filesystem-complement"));
    }

    @Test
    void aSettingsFileThatNamesNOTHINGDoesNotSuppressTheComplement() throws Exception {
        // Rule (26) — correction 1's exact mechanism, and the reason liferay-portal is recoverable.
        // modules/settings.gradle there has one conditional include on a file that does not exist,
        // so the settings parse yields zero projects. An inversion "Gradle named nothing, so skip
        // the complement" would put that corpus straight back to zero artifacts.
        Files.createDirectories(projectRoot.resolve("modules"));
        Files.writeString(projectRoot.resolve("modules/settings.gradle"),
                "apply plugin: \"com.liferay.settings.plugin\"\n");
        Files.createDirectories(projectRoot.resolve("modules/apps/a/src/main/java"));
        Files.createDirectories(projectRoot.resolve("modules/apps/b/src/main/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("modules/apps/a/src/main/java", "filesystem-complement"),
                        tuple("modules/apps/b/src/main/java", "filesystem-complement"));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_fallback");
    }

    @Test
    void theUS1IndependentTestTheExactSetWithBothOrigins() throws Exception {
        // The spec's US1 acceptance criterion, verbatim. A "non-zero roots" assertion is explicitly
        // NOT the criterion: the complement finds both directories whether or not the settings file
        // was read correctly, so only the per-path ORIGIN discriminates (FR-008b). Rule (33).
        Files.createDirectories(projectRoot.resolve("sub"));
        Files.writeString(projectRoot.resolve("sub/settings.gradle"), "include \":a\"\n");
        Files.createDirectories(projectRoot.resolve("sub/a/src/main/java"));
        Files.createDirectories(projectRoot.resolve("sub/b/src/main/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        root -> root.kind().name(),
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("sub/a/src/main/java", "java.source", "gradle-inferred"),
                        tuple("sub/b/src/main/java", "java.source", "filesystem-complement"));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_fallback");
    }

    @Test
    void aDirectoryClaimedByMavenAndGradleSurvivesOnceAsMavenInferred() throws Exception {
        // Rule (44). Asserted as an OUTCOME, never as an argument order.
        Files.writeString(projectRoot.resolve("pom.xml"),
                "<project><modules><module>both</module></modules></project>");
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"both\"\n");
        Files.createDirectories(projectRoot.resolve("both/src/main/java"));

        assertThat(resolve().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly(tuple("both/src/main/java", "maven-inferred"));
    }

    @Test
    void aDirectoryClaimedByMavenAndComponentSurvivesOnceAsMavenInferred() throws Exception {
        // Rule (45).
        Files.writeString(projectRoot.resolve("pom.xml"),
                "<project><modules><module>framework/entity</module></modules></project>");
        Files.createDirectories(projectRoot.resolve("framework/entity/src/main/java"));

        assertThat(resolve().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly(tuple("framework/entity/src/main/java", "maven-inferred"));
    }

    @Test
    void aTreeWithNoConventionalDirectoryResolvesNOTHINGAndSaysTheScanRan() throws Exception {
        // Rule (39) and US1 scenario 4. gerrit's and opencms-core's shape.
        Files.createDirectories(projectRoot.resolve("java/com/example"));
        Files.createDirectories(projectRoot.resolve("src-gwt/org/example"));

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots()).isEmpty();
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .contains("profile.source_root_fallback");
        assertThat(resolved.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_fallback"))
                .allSatisfy(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry("scanned", true).containsEntry("rootsFound", 0));
    }

    @Test
    void missingRootPomAppearsInTheFallbackDetailsIFFThereIsNoRootPom() throws Exception {
        // Rule (40), both directions. Asserted positively as well as negatively, because deleting
        // the details value would otherwise fail nothing.
        Files.createDirectories(projectRoot.resolve("java/com/example"));

        assertThat(resolve().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_fallback"))
                .allSatisfy(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry("reason", "missing_root_pom"));

        Files.writeString(projectRoot.resolve("pom.xml"), "<project><artifactId>x</artifactId></project>");

        assertThat(resolve().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_fallback"))
                .allSatisfy(diagnostic -> assertThat(diagnostic.details())
                        .doesNotContainKey("reason"));
    }

    @Test
    void neitherFallbackNorMissingRootPomAppearsWhenRootsResolveWithoutARootPom() throws Exception {
        // The OFBiz path: no root pom, but the component detector and the complement find roots.
        Files.createDirectories(projectRoot.resolve("framework/entity/src/main/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots()).isNotEmpty();
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_fallback");
        assertThat(resolved.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .doesNotContain("missing_root_pom");
    }

    @Test
    void aRefusedRootJavaDirectoryIsNOTReAdmittedByTheTerminalBranch() throws Exception {
        // Rules (48) and (49) — the containment-bypass guard. The withdrawn FR-022b claim was that
        // the fabricated fallback root is unreachable "because if the directory exists the
        // complement already resolved it". False: the complement can SEE it and refuse it. A
        // terminal branch testing only Files.isDirectory would recreate exactly the path the scan
        // just refused, re-admitting a containment refusal.
        Path outside = Files.createTempDirectory("escape");
        try {
            Files.createDirectories(outside.resolve("unused"));
            Files.createDirectories(projectRoot.resolve("src/main"));
            Files.createSymbolicLink(projectRoot.resolve("src/main/java"), outside);

            ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

            assertThat(resolved.roots()).isEmpty();
            assertThat(resolved.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                    .doesNotContain("fallback");
            assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                    .contains("profile.source_root_fallback");
        } finally {
            try (var walk = Files.walk(outside)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void noResolutionEverEmitsARootCarryingTheFallbackOrigin() throws Exception {
        // Rule (49). `fallback` stays in the closed origin vocabulary for compatibility (FR-023) and
        // is never produced (FR-022b).
        Files.createDirectories(projectRoot.resolve("src/main/java"));

        assertThat(resolve().roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .doesNotContain("fallback");
        assertThat(resolve().roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsOnly("filesystem-complement");
    }

    @Test
    void aSettingsNamedModulesTestRootResolvesAsGradleInferredThroughTheRESOLVER() throws Exception {
        // US2's discriminating assertion, on the resolve() path rather than only on the detector.
        // The complement ALWAYS keeps java.test, so a presence-only assertion here would stay green
        // with FR-010 deleted — only the ORIGIN separates "the settings file named this module" from
        // "the walk found the directory".
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"svc\"\n");
        Files.createDirectories(projectRoot.resolve("svc/src/main/java"));
        Files.createDirectories(projectRoot.resolve("svc/src/test/java"));

        assertThat(resolve().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        root -> root.kind().name(),
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("svc/src/main/java", "java.source", "gradle-inferred"),
                        tuple("svc/src/test/java", "java.test", "gradle-inferred"));
    }

    @Test
    void aTruncatedWalkSaysSoEVENWhenRootsWereFound() throws Exception {
        // The partial-walk flag used to ride only the terminal diagnostic, so a truncated scan that
        // still found roots reported an ordinary inferred result — the silent undercount feature 345
        // exists to stop.
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));
        Path unreadable = Files.createDirectories(projectRoot.resolve("locked"));
        unreadable.toFile().setReadable(false);
        try {
            assertThat(resolve().diagnostics())
                    .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_inferred"))
                    .isNotEmpty()
                    .allSatisfy(diagnostic ->
                            assertThat(diagnostic.details()).containsEntry("partialWalk", true));
        } finally {
            unreadable.toFile().setReadable(true);
        }
    }

    @Test
    void aComplementResourceRootSurvivesONLYWhenANamedDetectorAlreadyPublishedThatKind()
            throws Exception {
        // Feature 099 makes resolved sourceRoots REPLACE a plugin's default roots, and config plugins
        // like liquibase default to the WHOLE TREE. So a complement resource root must not appear on
        // a project that has none — it would silently shrink discovery — but it is welcome on a
        // project already scoped by a named detector, where it widens a scope that already existed.
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"named\"\n");
        Files.createDirectories(projectRoot.resolve("named/src/main/java"));
        Files.createDirectories(projectRoot.resolve("named/src/main/resources"));
        Files.createDirectories(projectRoot.resolve("loose/src/main/java"));
        Files.createDirectories(projectRoot.resolve("loose/src/main/resources"));

        assertThat(resolve().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        tuple("named/src/main/java", "gradle-inferred"),
                        tuple("named/src/main/resources", "gradle-inferred"),
                        tuple("loose/src/main/java", "filesystem-complement"),
                        // survives because `resource.main` IS published by the Gradle detector here
                        tuple("loose/src/main/resources", "filesystem-complement"));
    }

    @Test
    void aComplementResourceRootIsDROPPEDWhenNoNamedDetectorPublishedThatKind() throws Exception {
        // No build file anywhere: liquibase and friends would fall back to the whole tree, and a
        // complement resource root would displace that fallback.
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));
        Files.createDirectories(projectRoot.resolve("a/src/main/resources"));
        Files.createDirectories(projectRoot.resolve("a/src/test/resources"));

        assertThat(resolve().roots())
                .extracting(root -> root.kind().name())
                .containsExactly("java.source");
    }

    @Test
    void aTopLevelSourceDirectoryNowGainsItsTESTSibling() throws Exception {
        // What the old single-root fallback could never do: it typed java.source alone, so a
        // top-level src/test/java was invisible.
        //
        // The resource sibling is deliberately NOT resolved by the complement. Publishing it would
        // REPLACE the whole-tree default roots of every config plugin that asks for resource kinds
        // (liquibase defaults to List.of(".")), so a changelog outside src/main/resources would
        // silently stop being found — a coverage regression caught by a shipped contract test.
        Files.createDirectories(projectRoot.resolve("src/main/java"));
        Files.createDirectories(projectRoot.resolve("src/test/java"));
        Files.createDirectories(projectRoot.resolve("src/main/resources"));

        assertThat(resolve().roots())
                .extracting(root -> root.kind().name())
                .containsExactlyInAnyOrder("java.source", "java.test");
    }

    @Test
    void aProfileOverriddenKindReceivesNoComplementRootWhileOtherKindsStillDo() throws Exception {
        // Rules (35) and (36). Feature 025's and feature 098's authority rule, preserved.
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));
        Files.createDirectories(projectRoot.resolve("a/src/test/java"));
        Files.createDirectories(projectRoot.resolve("custom/java"));

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, profile(Map.of("java.source", List.of("custom/java"))));

        assertThat(resolved.profile().sourceRoots())
                .containsEntry("java.source", List.of("custom/java"));
        assertThat(resolved.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .contains(tuple("custom/java", "profile"),
                        tuple("a/src/test/java", "filesystem-complement"))
                .doesNotContain(tuple("a/src/main/java", "filesystem-complement"));
    }

    @Test
    void theOriginVocabularyIsAClosedSet() {
        // Rule (34). A sixth origin cannot appear unremarked.
        assertThat(ProjectProfileResolver.ORIGINS).containsExactlyInAnyOrder(
                "explicit", "profile", "maven-inferred", "gradle-inferred", "component-inferred",
                "filesystem-complement", "fallback");
    }

    @Test
    void perOriginCountsIncludeTheComplement() throws Exception {
        // Rule (41).
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));

        assertThat(resolve().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_inferred"))
                .isNotEmpty()
                .allSatisfy(diagnostic -> {
                    // containsKey first, so removing the entry FAILS the assertion instead of
                    // throwing an NPE out of the assertion expression. A red from a crash still
                    // guards the rule, but it reports the wrong thing to whoever reads the log.
                    assertThat(diagnostic.details()).containsKey("originCounts");
                    // Asserted on the MAP, not on its toString — a substring check would pass on any
                    // rendering that merely mentions the origin.
                    @SuppressWarnings("unchecked")
                    Map<String, Integer> counts =
                            (Map<String, Integer>) diagnostic.details().get("originCounts");
                    assertThat(counts).containsEntry("filesystem-complement", 1);
                });
    }

    @Test
    void aBuildFileDirectoryContributingNoRootIsRecordedWithItsReason() throws Exception {
        // Rule (37) — the difference between an honest empty and feature 345's lie.
        Files.createDirectories(projectRoot.resolve("empty"));
        Files.writeString(projectRoot.resolve("empty/build.gradle"), "");
        Files.createDirectories(projectRoot.resolve("real/src/main/java"));

        assertThat(resolve().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_inferred"))
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.details()).containsEntry("emptyModuleCount", 1);
                    assertThat(diagnostic.details().get("emptyModules").toString()).contains("empty");
                    assertThat(diagnostic.details())
                            .containsEntry("emptyModuleReason", "build_file_without_source_root");
                });
    }

    @Test
    void theEmptyModuleRecordIsBoundedWithTruncationMetadataAndAnOmittedCount() throws Exception {
        // Rule (38). liferay-portal carries 3,147 build.gradle files and camel 718 poms; one
        // diagnostic per directory would flood index-status.
        for (int index = 0; index < 25; index++) {
            Path dir = projectRoot.resolve("mod" + index);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("build.gradle"), "");
        }
        Files.createDirectories(projectRoot.resolve("real/src/main/java"));

        assertThat(resolve().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_inferred"))
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.details()).containsEntry("emptyModuleCount", 25);
                    assertThat((java.util.List<?>) diagnostic.details().get("emptyModules"))
                            .hasSize(ProjectProfileResolver.EMPTY_MODULE_SAMPLE_CAP);
                    assertThat(diagnostic.details()).containsEntry("emptyModulesTruncated", true);
                    assertThat(diagnostic.details()).containsEntry("emptyModulesOmitted",
                            25 - ProjectProfileResolver.EMPTY_MODULE_SAMPLE_CAP);
                });
    }

    @Test
    void aZeroRootResolutionSTILLCarriesTheEmptyModuleRecordOnTheFallbackDiagnostic()
            throws Exception {
        // Rule (53) / FR-019c. profile.source_root_inferred does not fire when nothing was inferred,
        // so without this the record would have no carrier at all in exactly the resolution that
        // needs it most: a repository of build files with no conventional source directory anywhere.
        Files.createDirectories(projectRoot.resolve("mod"));
        Files.writeString(projectRoot.resolve("mod/build.gradle"), "");

        ProjectProfileResolver.ResolvedProjectProfile resolved = resolve();

        assertThat(resolved.roots()).isEmpty();
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_inferred");
        assertThat(resolved.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("profile.source_root_fallback"))
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.details()).containsEntry("emptyModuleCount", 1);
                    assertThat(diagnostic.details().get("emptyModules").toString()).contains("mod");
                });
        assertThat(resolved.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .doesNotContain("build_file_without_source_root");
    }

    @Test
    void exactlyOneDirectoryScanRunsPerResolution() throws Exception {
        // Rule (42), wiring half. Counted on an INJECTED scan, because counting calls to a static
        // JDK method has no observable and would false-green. This is the assertion that stops the
        // locator or the empty-module record from opening a second walkFileTree.
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"a\"\n");
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));
        Files.writeString(projectRoot.resolve("a/build.gradle"), "");

        ProjectDirectoryScan counting = new ProjectDirectoryScan();
        new ProjectProfileResolver(new MavenProjectRootDetector(), new GradleProjectRootDetector(),
                new ComponentLayoutRootDetector(), counting).resolve(projectRoot, null);

        assertThat(counting.invocations()).isEqualTo(1);
    }

    @Test
    void twoConsecutiveResolutionsOfAnUnchangedTreeAgreeExactly() throws Exception {
        // Rule (43). This is INCREMENTAL CORRECTNESS, not tidiness: ProfileInputHash hashes the
        // resolved sourceRoots, so a root set that varied between runs would force a full rebuild on
        // every index, forever.
        // SEVERAL settings files, several modules each, and several build-file-only directories.
        // Found by sabotage: a single-settings-file fixture cannot detect a shuffled settings order,
        // because shuffling a one-element list is a no-op — the guard recorded 0 reds. Determinism
        // is only observable across a set with more than one member.
        Files.writeString(projectRoot.resolve("settings.gradle"), "include \"a\"\ninclude \"d\"\n");
        Files.createDirectories(projectRoot.resolve("zzz"));
        Files.writeString(projectRoot.resolve("zzz/settings.gradle"), "include \"m\"\n");
        Files.createDirectories(projectRoot.resolve("aaa"));
        Files.writeString(projectRoot.resolve("aaa/settings.gradle"), "include \"m\"\n");
        Files.createDirectories(projectRoot.resolve("a/src/main/java"));
        Files.createDirectories(projectRoot.resolve("a/src/test/java"));
        Files.createDirectories(projectRoot.resolve("d/src/main/java"));
        Files.createDirectories(projectRoot.resolve("zzz/m/src/main/java"));
        Files.createDirectories(projectRoot.resolve("aaa/m/src/main/resources"));
        Files.createDirectories(projectRoot.resolve("b/src/main/resources"));
        for (String name : List.of("c", "e", "f")) {
            Files.createDirectories(projectRoot.resolve(name));
            Files.writeString(projectRoot.resolve(name).resolve("build.gradle"), "");
        }

        ProjectProfileResolver.ResolvedProjectProfile first = resolve();
        ProjectProfileResolver.ResolvedProjectProfile second = resolve();

        assertThat(render(second)).isEqualTo(render(first));
    }

    private static String render(ProjectProfileResolver.ResolvedProjectProfile resolved) {
        StringBuilder builder = new StringBuilder();
        resolved.roots().forEach(root -> builder.append(root.kind().name()).append('|')
                .append(root.path()).append('|').append(root.origin()).append('|')
                .append(root.modulePath()).append('\n'));
        resolved.diagnostics().forEach(diagnostic -> builder.append(diagnostic.code()).append('|')
                .append(new java.util.TreeMap<>(diagnostic.details())).append('\n'));
        builder.append(new java.util.TreeMap<>(resolved.profile().sourceRoots()));
        return builder.toString();
    }

    private ProjectProfileResolver.ResolvedProjectProfile resolve() {
        return new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, null);
    }
}
