package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 349 (T018–T021) — the filesystem complement: candidates become roots with provenance. */
class FilesystemComplementRootDetectorTest {

    @TempDir
    Path root;

    @Test
    void resolvesConventionalDirectoriesAtAnyDepthWithTheComplementOrigin() throws Exception {
        mkdirs("a/src/main/java", "deep/nest/b/src/test/java",
                "c/src/main/resources", "c/src/test/resources");

        assertThat(detect().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path,
                        root -> root.kind().name(),
                        ProjectProfileRootResolver.ResolvedRoot::origin)
                .containsExactlyInAnyOrder(
                        // The DETECTOR proposes all four kinds. Whether a resource root survives is
                        // the RESOLVER's decision (it keeps one only when a named detector already
                        // published that kind), asserted in ProjectProfileResolverTest.
                        tuple("a/src/main/java", "java.source", "filesystem-complement"),
                        tuple("deep/nest/b/src/test/java", "java.test", "filesystem-complement"),
                        tuple("c/src/main/resources", "resource.main", "filesystem-complement"),
                        tuple("c/src/test/resources", "resource.test", "filesystem-complement"));
    }

    @Test
    void proposesResourceKindsAndLeavesTheDecisionToTheResolver() throws Exception {
        // Asserted on its own so the detector/resolver split cannot be lost inside a larger
        // expectation: this class proposes, ProjectProfileResolver disposes.
        mkdirs("c/src/main/resources", "c/src/test/resources");

        assertThat(detect().roots()).extracting(root -> root.kind().name())
                .containsExactlyInAnyOrder("resource.main", "resource.test");
    }

    @Test
    void recoversTheNestedBuildFileShapeThatResolvesToZeroToday() throws Exception {
        // The row's motivating case, in miniature: no build file at the indexed root at all.
        mkdirs("modules/apps/users-admin/users-admin-web/src/main/java",
                "modules/apps/users-admin/users-admin-api/src/main/java");

        assertThat(detect().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactlyInAnyOrder(
                        "modules/apps/users-admin/users-admin-api/src/main/java",
                        "modules/apps/users-admin/users-admin-web/src/main/java");
    }

    @Test
    void namesTheOwningModuleDirectoryAsTheModulePath() throws Exception {
        mkdirs("modules/apps/thing/src/main/java");

        assertThat(detect().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::modulePath)
                .containsExactly("modules/apps/thing");
    }

    @Test
    void refusesBuildOutputHiddenAndWorkspaceCandidatesWithoutResolvingThem() throws Exception {
        mkdirs("ok/src/main/java", "build/x/src/main/java", "target/y/src/main/java",
                ".hidden/src/main/java", ".effective-retrieval/z/src/main/java");

        assertThat(detect().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("ok/src/main/java");
    }

    @Test
    void refusesTheBareLegacyLayoutSoLiferaysCoreModuleStaysAtZero() throws Exception {
        // FR-016, stated rather than hidden: portal-impl carries 2,408 Java files under bare
        // src/ and test/, and this feature does not reach them.
        mkdirs("portal-impl/src/com/liferay", "portal-impl/test/com/liferay");

        assertThat(detect().roots()).isEmpty();
    }

    @Test
    void producesNoRootsAndNoDiagnosticsForATreeWithNoConventionalDirectory() throws Exception {
        // gerrit's Bazel shape and opencms-core's legacy shape both land here.
        mkdirs("java/com/google/gerrit", "javatests/com/google/gerrit", "src-gwt/org/opencms");

        ProjectRootInventory inventory = detect();
        assertThat(inventory.roots()).isEmpty();
        assertThat(inventory.diagnostics()).isEmpty();
    }

    @Test
    void neverTraversesASymlinkedDirectorySoAnEscapingPathIsNotEvenACandidate() throws Exception {
        // Containment here is enforced by NOT FOLLOWING the link at all — walkFileTree does not
        // follow symlinks by default, so an escaping directory never reaches preVisitDirectory and
        // never becomes a candidate. That is strictly stronger than resolving it and refusing
        // afterwards, and it is why the complement emits no `symlink_escapes_project_root`
        // diagnostic: there is nothing to refuse.
        //
        // Written this way because the first version of this test asserted the diagnostic and failed
        // against correct code. The observable that matters is that no root is produced.
        Path outside = Files.createTempDirectory("escape");
        try {
            Files.createDirectories(outside.resolve("src/main/java"));
            Files.createSymbolicLink(root.resolve("link"), outside);
            mkdirs("inside/src/main/java");

            assertThat(detect().roots())
                    .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                    .containsExactly("inside/src/main/java");
            assertThat(new ProjectDirectoryScan().scan(root).enteredDirectories())
                    .doesNotContain("link", "link/src", "link/src/main/java");
        } finally {
            deleteRecursively(outside);
        }
    }

    @Test
    void aSymlinkedConventionalDirectoryInsideTheRootIsAlsoNotFollowed() throws Exception {
        // The same rule costs a real capability, stated rather than discovered later: a monorepo that
        // symlinks a module's source directory does not get that directory as a root. The escape
        // hatch is `retrieval-profile.yml`, which names roots explicitly.
        mkdirs("real/src/main/java");
        Files.createSymbolicLink(root.resolve("aliased"), root.resolve("real"));

        assertThat(detect().roots())
                .extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("real/src/main/java");
    }

    private ProjectRootInventory detect() {
        return new FilesystemComplementRootDetector()
                .detect(root, new ProjectDirectoryScan().scan(root));
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }

    private static void deleteRecursively(Path path) throws Exception {
        try (var walk = Files.walk(path)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }
}
