package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectRootInventoryTest {
    @TempDir
    Path projectRoot;

    @Test
    void mergeDeduplicatesByPathKeepsFirstOriginAndSortsIncludedRoots() {
        ProjectRootInventory gradle = ProjectRootInventory.of(
                List.of("applications/order", "framework/entity"),
                List.of(
                        root("resource.main", "applications/order/src/main/resources", "gradle-inferred",
                                "applications/order"),
                        root("java.source", "framework/entity/src/main/java", "gradle-inferred",
                                "framework/entity")),
                List.of());
        ProjectRootInventory component = ProjectRootInventory.of(
                List.of("applications/order", "framework/service"),
                List.of(
                        root("java.source", "applications/order/src/main/java", "component-inferred",
                                "applications/order"),
                        root("resource.main", "applications/order/src/main/resources", "component-inferred",
                                "applications/order"),
                        root("java.source", "framework/service/src/main/java", "component-inferred",
                                "framework/service")),
                List.of());

        ProjectRootInventory merged = ProjectRootInventory.merge(List.of(gradle, component));

        assertThat(merged.modulePaths()).containsExactly("applications/order", "framework/entity",
                "framework/service");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly(
                        "applications/order/src/main/java",
                        "applications/order/src/main/resources",
                        "framework/entity/src/main/java",
                        "framework/service/src/main/java");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred", "gradle-inferred", "gradle-inferred", "component-inferred");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("applications/order", "applications/order", "framework/entity",
                        "framework/service");
        assertThat(merged.diagnostics()).extracting(Diagnostic::code).isEmpty();
    }

    @Test
    void mergePreservesDiagnosticsInDeterministicOrder() {
        Diagnostic second = MavenProjectRootDetector.diagnostic("profile.source_root_skipped",
                io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN,
                "Second synthetic skip.",
                java.util.Map.of("root", "zeta/src/main/java", "reason", "missing_gradle_project"));
        Diagnostic first = MavenProjectRootDetector.diagnostic("profile.source_root_skipped",
                io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN,
                "First synthetic skip.",
                java.util.Map.of("root", "alpha/src/main/java", "reason", "outside_project_root"));

        ProjectRootInventory merged = ProjectRootInventory.merge(List.of(
                ProjectRootInventory.of(List.of(), List.of(), List.of(second)),
                ProjectRootInventory.of(List.of(), List.of(), List.of(first))));

        assertThat(merged.diagnostics()).containsExactly(first, second);
    }

    @Test
    void factoryNormalizesModulePathsAndCopiesInputsWithoutSharingMutableCollections() {
        List<String> modulePaths = new java.util.ArrayList<>(List.of("zeta", "alpha", "alpha"));
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new java.util.ArrayList<>(List.of(
                root("java.source", "zeta/src/main/java", "gradle-inferred", "zeta"),
                root("java.source", "alpha/src/main/java", "component-inferred", "alpha"),
                root("java.source", "alpha/src/main/java", "gradle-inferred", "alpha")));
        Diagnostic diagnostic = MavenProjectRootDetector.diagnostic("profile.source_root_skipped",
                io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN,
                "Synthetic skip.",
                java.util.Map.of("root", "alpha/src/main/java", "reason", "duplicate_root"));

        ProjectRootInventory inventory = ProjectRootInventory.of(modulePaths, roots, List.of(diagnostic));
        modulePaths.add("late-mutation");
        roots.clear();

        assertThat(inventory.modulePaths()).containsExactly("alpha", "zeta");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("alpha/src/main/java", "alpha/src/main/java", "zeta/src/main/java");
        assertThat(inventory.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred", "gradle-inferred", "gradle-inferred");
        assertThat(inventory.diagnostics()).containsExactly(diagnostic);
    }

    @Test
    void mergeSkipsDuplicatePhysicalRootsResolvedThroughSymlinkAliases() throws Exception {
        Files.createDirectories(projectRoot.resolve("canonical/src/main/java"));
        Files.createDirectories(projectRoot.resolve("zalias/src/main"));
        Files.createSymbolicLink(projectRoot.resolve("zalias/src/main/java"),
                projectRoot.resolve("canonical/src/main/java"));
        ProjectRootInventory inventory = ProjectRootInventory.of(
                List.of("canonical", "zalias"),
                List.of(
                        root("java.source", "zalias/src/main/java", "gradle-inferred", "zalias"),
                        root("java.source", "canonical/src/main/java", "component-inferred", "canonical")),
                List.of());

        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot, List.of(inventory));

        assertThat(merged.modulePaths()).containsExactly("canonical", "zalias");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("canonical/src/main/java");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred");
        assertThat(merged.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("duplicate_physical_root");
        assertThat(merged.diagnostics().getFirst().details())
                .containsEntry("root", "zalias/src/main/java")
                .containsEntry("duplicateOf", "canonical/src/main/java");
    }

    @Test
    void mergeReplacesEarlierSymlinkAliasWhenCanonicalRelativeRootAppearsLater() throws Exception {
        Files.createDirectories(projectRoot.resolve("framework/entity/src/main/java"));
        Files.createDirectories(projectRoot.resolve("alias/src/main"));
        Files.createSymbolicLink(projectRoot.resolve("alias/src/main/java"),
                projectRoot.resolve("framework/entity/src/main/java"));
        ProjectRootInventory gradleAlias = ProjectRootInventory.of(
                List.of("alias"),
                List.of(root("java.source", "alias/src/main/java", "gradle-inferred", "alias")),
                List.of());
        ProjectRootInventory componentCanonical = ProjectRootInventory.of(
                List.of("framework/entity"),
                List.of(root("java.source", "framework/entity/src/main/java", "component-inferred",
                        "framework/entity")),
                List.of());

        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot, List.of(gradleAlias, componentCanonical));

        assertThat(merged.modulePaths()).containsExactly("alias", "framework/entity");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("framework/entity/src/main/java");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("component-inferred");
        assertThat(merged.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("duplicate_physical_root");
        assertThat(merged.diagnostics().getFirst().details())
                .containsEntry("root", "alias/src/main/java")
                .containsEntry("duplicateOf", "framework/entity/src/main/java");
    }

    @Test
    void mergeIgnoresNullInventoriesAndNullRootsWhileKeepingUsableRoots() throws Exception {
        Files.createDirectories(projectRoot.resolve("usable/src/main/java"));
        ProjectRootInventory usable = ProjectRootInventory.of(
                java.util.Arrays.asList("usable", null, " "),
                java.util.Arrays.asList(null, root("java.source", "usable/src/main/java", "gradle-inferred",
                        "usable")),
                java.util.Collections.singletonList(null));

        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot, java.util.Arrays.asList(null, usable));

        assertThat(merged.modulePaths()).containsExactly("usable");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("usable/src/main/java");
        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactly("gradle-inferred");
        assertThat(merged.diagnostics()).isEmpty();
    }

    private ProjectProfileRootResolver.ResolvedRoot root(
            String kind,
            String path,
            String origin,
            String modulePath
    ) {
        return new ProjectProfileRootResolver.ResolvedRoot(ProjectProfileRootKinds.JAVA_SOURCE.name().equals(kind)
                ? ProjectProfileRootKinds.JAVA_SOURCE
                : ProjectProfileRootKinds.RESOURCE_MAIN, kind, path, origin, modulePath, true, null);
    }

    // ---- Feature 349 (T022, T058): the order-independent nested-set refusal (FR-014) ---------

    @Test
    void theNESTINGPASSItselfIsOrderIndependent() {
        // Calls refuseNestedRoots DIRECTLY with unsorted input. Going through merge() cannot test
        // this: merge sorts, and the ProjectRootInventory constructor sorts again, so both "orders"
        // reach the pass identically. The final review caught that — the previous version of this
        // guard did the same work twice and called it two cases.
        ProjectProfileRootResolver.ResolvedRoot parent = complement("a/src/test/resources");
        ProjectProfileRootResolver.ResolvedRoot nested =
                complement("a/src/test/resources/projects/p/src/main/java");

        List<Diagnostic> ancestorFirstDiagnostics = new java.util.ArrayList<>();
        List<Diagnostic> descendantFirstDiagnostics = new java.util.ArrayList<>();

        assertThat(ProjectRootInventory.refuseNestedRoots(List.of(parent, nested),
                        ancestorFirstDiagnostics))
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/test/resources");
        assertThat(ProjectRootInventory.refuseNestedRoots(List.of(nested, parent),
                        descendantFirstDiagnostics))
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/test/resources");
        // Both fixtures use complement roots, for which refuseNestedRoots suppresses the diagnostic
        // (FR-026b path 1), so both lists are empty in every reachable state. Asserted as EMPTY
        // rather than as "same size", which would compare 0 to 0 and read like a third case.
        assertThat(ancestorFirstDiagnostics).isEmpty();
        assertThat(descendantFirstDiagnostics).isEmpty();
    }

    @Test
    void refusesANestedConventionalRootThroughTheFullMergePath() throws Exception {
        // The end-to-end shape through merge(). This test does NOT establish order independence and
        // must not be cited for it: ProjectRootInventory.of sorts in its constructor and merge sorts
        // again, so both arms below do identical work. theNESTINGPASSItselfIsOrderIndependent above
        // is the guard — it calls the pass directly with unsorted input.
        mkdirs("a/src/test/resources/projects/p/src/main/java");
        ProjectProfileRootResolver.ResolvedRoot parent = complement("a/src/test/resources");
        ProjectProfileRootResolver.ResolvedRoot nested =
                complement("a/src/test/resources/projects/p/src/main/java");

        ProjectRootInventory ancestorFirst = ProjectRootInventory.merge(projectRoot,
                List.of(ProjectRootInventory.of(List.of(), List.of(parent, nested), List.of())));
        ProjectRootInventory descendantFirst = ProjectRootInventory.merge(projectRoot,
                List.of(ProjectRootInventory.of(List.of(), List.of(nested, parent), List.of())));

        assertThat(ancestorFirst.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/test/resources");
        assertThat(descendantFirst.roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/test/resources");
    }

    @Test
    void nestingRefusalAppliesAcrossEveryPairOfKindsNotOnlyJavaUnderJava() throws Exception {
        mkdirs("m/src/main/resources/t/src/test/java");
        ProjectProfileRootResolver.ResolvedRoot parent = complement("m/src/main/resources");
        ProjectProfileRootResolver.ResolvedRoot nested = complement("m/src/main/resources/t/src/test/java");

        assertThat(ProjectRootInventory.merge(projectRoot,
                        List.of(ProjectRootInventory.of(List.of(), List.of(nested, parent), List.of())))
                .roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("m/src/main/resources");
    }

    @Test
    void aNearMissPathIsNotNestedAtTheMERGELayerEither() throws Exception {
        // The merge must ask ConventionalSourceLayout, not re-derive containment. Found by sabotage:
        // replacing the call with `root.path().startsWith(existing.path())` left every other case in
        // this class green, because none of them had a longer near-miss. Raw prefix says
        // "a/src/main/javax/src/main/java" is under "a/src/main/java"; segment-wise says it is not,
        // and it is not — the segment is `javax`.
        mkdirs("a/src/main/java", "a/src/main/javax/src/main/java");

        assertThat(ProjectRootInventory.merge(projectRoot, List.of(ProjectRootInventory.of(List.of(),
                        List.of(complement("a/src/main/java"),
                                complement("a/src/main/javax/src/main/java")), List.of())))
                .roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/main/java", "a/src/main/javax/src/main/java");
    }

    @Test
    void aSiblingIsNotNestedAndSurvives() throws Exception {
        mkdirs("a/src/main/java", "b/src/main/java");
        assertThat(ProjectRootInventory.merge(projectRoot, List.of(ProjectRootInventory.of(List.of(),
                        List.of(complement("a/src/main/java"), complement("b/src/main/java")), List.of())))
                .roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/main/java", "b/src/main/java");
    }

    @Test
    void aNamedDetectorsNestedCandidateIsRefusedWITHTheDiagnosticThatPruningCannotProduce()
            throws Exception {
        mkdirs("a/src/main/java/inner/src/main/java");
        // FR-026b path 2: the complement never enumerates a nested candidate because the walk prunes
        // at the ancestor — but a settings `include` or a pom `<module>` reaches one BY NAME, so that
        // path is enumerated and must be diagnosed. This is the observable pruning cannot give.
        ProjectProfileRootResolver.ResolvedRoot parent = complement("a/src/main/java");
        ProjectProfileRootResolver.ResolvedRoot named = new ProjectProfileRootResolver.ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source",
                "a/src/main/java/inner/src/main/java", "gradle-inferred", "inner", true, null);

        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot,
                List.of(ProjectRootInventory.of(List.of(), List.of(parent, named), List.of())));

        assertThat(merged.roots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/main/java");
        assertThat(merged.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .contains("nested_under_source_root");
    }

    @Test
    void aNestedComplementCandidateIsRefusedSILENTLYBecauseProductionNeverEnumeratesIt()
            throws Exception {
        mkdirs("a/src/main/java/inner/src/main/java");
        // FR-026b path 1: absence from the root set is the whole observable. Emitting a diagnostic
        // here would describe a candidate production's pruned walk never produces.
        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot,
                List.of(ProjectRootInventory.of(List.of(),
                        List.of(complement("a/src/main/java"),
                                complement("a/src/main/java/inner/src/main/java")), List.of())));

        assertThat(merged.roots()).hasSize(1);
        assertThat(merged.diagnostics()).isEmpty();
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(projectRoot.resolve(path));
        }
    }

    private ProjectProfileRootResolver.ResolvedRoot complement(String path) {
        return new ProjectProfileRootResolver.ResolvedRoot(ProjectProfileRootKinds.JAVA_SOURCE,
                "java.source", path, "filesystem-complement", null, true, null);
    }
}
