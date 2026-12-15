package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.runtime.impact.diff.CountingLauncher;
import io.effective.retrieval.core.runtime.impact.diff.ProcessLauncher;
import io.effective.retrieval.core.runtime.impact.diff.TempGitRepo;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T011, US1, US3.2): diff seeds through {@code RetrievalService}, on a real repository and index. */
class DiffSeedsEndToEndTest {

    private static final String PATH = "src/p/T.java";
    private static final String T = "java.class:p.T";
    private static final String A = "java.method:p.T#a()";
    private static final String D = "java.method:p.T#d()";
    private static final String CA = "java.method:q.CA#ca()";
    private static final String CD = "java.method:q.CD#cd()";
    private static final String V1 = """
            package p;
            import q.X;
            class T {
              void a() {
                one();
              }
              void d() {
                dee();
              }
            }
            """;
    private static final String V1_A_EDITED = V1.replace("one();", "two();");
    private static final String V1_D_DELETED = """
            package p;
            import q.X;
            class T {
              void a() {
                one();
              }
            }
            """;
    private static final RetrievalControls CONTROLS = new RetrievalControls(0.25, 200, 65_536, 8, 8, 200, true,
            Set.of(), Set.of());

    @TempDir
    Path root;

    @Test
    void aWorkingTreeEditSeedsTheMethodItTouchesAndItsCallersAreRows() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        repo.write(PATH, V1_A_EDITED);

        ImpactResult result = service.impact(diff(null, null));

        // The declaring class is a dependent of its method in a single-origin call too (incoming `declares`).
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, CA);
        assertThat(result.impacted()).allSatisfy(row -> assertThat(row.reachedFrom()).containsExactly(A));
        assertThat(result.origins().entries()).singleElement().satisfies(origin -> {
            assertThat(origin.requestedId()).isEqualTo(A);
            assertThat(origin.seededBy()).containsExactly(new SeedRange(PATH, "BASE", 5, 5));
        });
        assertThat(result.origins().diff().headCommit()).isEqualTo("WORKTREE");
        assertThat(result.origins().diff().mappedFiles()).isEqualTo(1);
    }

    @Test
    void anIndexAtTheBaseSeedsAMethodTheHeadDeletes() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        String base = repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        repo.write(PATH, V1_D_DELETED);
        String head = repo.commit("delete d");

        ImpactResult result = service.impact(diff(base, head));

        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(D);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, CD);
        assertThat(result.origins().diff().baseCommit()).isEqualTo(base);
        assertThat(result.origins().diff().headCommit()).isEqualTo(head);
    }

    @Test
    void anIndexAtTheDeletingHeadNamesTheTypeBodyPointAndSeedsNothing() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        String base = repo.commit("v1");
        repo.write(PATH, V1_D_DELETED);
        String head = repo.commit("delete d");
        RetrievalService service = new DiffIndexFixture(root).file(PATH, V1_D_DELETED)
                .artifact(T, "java.class", PATH, 3, 7).artifact(A, "java.method", PATH, 4, 6)
                .artifact(CA, "java.method", "src/q/CA.java", 1, 3)
                .link(T, A, "declares").link(CA, A, "calls").build();

        ImpactResult result = service.impact(diff(base, head));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.origins().diff().unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 6, 6, "POINT_IN_TYPE_BODY", T));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.no_origins"))
                .singleElement().extracting(Diagnostic::severity).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void anIndexMatchingNeitherSideIsAStaleFile() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().file(PATH, "something else\n").build();
        repo.write(PATH, V1_A_EDITED);

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.origins().diff().unmapped()).containsExactly(
                new UnmappedRegion(PATH, null, null, null, "STALE_FILE", null));
        assertThat(result.impacted()).isEmpty();
    }

    @Test
    void aBinaryFileBesideAMappedFileIsUnmappedWhileTheJavaFileSeeds() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1).writeBytes("res/img.bin", new byte[] {0, 1, 2});
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        repo.write(PATH, V1_A_EDITED).writeBytes("res/img.bin", new byte[] {0, 9, 9});

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(A);
        assertThat(result.origins().diff().unmapped()).containsExactly(
                new UnmappedRegion("res/img.bin", null, null, null, "BINARY", null));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.diff_unavailable");
    }

    @Test
    void moreThanFiftySeedsAreRefusedWithTheTopFiles() {
        String big = "class Big {\n" + IntStream.range(0, 51).mapToObj(i -> "  void m" + i + "() {}\n")
                .collect(Collectors.joining()) + "}\n";
        TempGitRepo repo = TempGitRepo.init(root).write("src/p/Big.java", big);
        repo.commit("v1");
        DiffIndexFixture fixture = new DiffIndexFixture(root).file("src/p/Big.java", big)
                .artifact("java.class:p.Big", "java.class", "src/p/Big.java", 1, 53);
        IntStream.range(0, 51).forEach(i -> fixture.artifact("java.method:p.Big#m" + i + "()", "java.method",
                "src/p/Big.java", i + 2, i + 2));
        RetrievalService service = fixture.build();
        repo.write("src/p/Big.java", big.replace("() {}", "() { x(); }"));

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.origins().originCap()).isEqualTo(50);
        DiffSummary summary = result.origins().diff();
        assertThat(summary.seedCount()).isEqualTo(51);
        assertThat(summary.topFiles()).singleElement().satisfies(f -> {
            assertThat(f.path()).isEqualTo("src/p/Big.java");
            assertThat(f.seeds()).isEqualTo(51);
        });
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.origin_cap_exceeded"))
                .singleElement().satisfies(d -> assertThat(d.recommendedAction()).contains("diffPaths"));
    }

    @Test
    void aDiffCursorIsAMismatchOnceAWorkingTreeEditChangesTheSeeds() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().artifact("java.method:q.CA2#ca2()", "java.method",
                "src/q/CA2.java", 1, 3).link("java.method:q.CA2#ca2()", A, "calls").build();
        repo.write(PATH, V1_A_EDITED.replace("dee();", "dum();"));
        RetrievalControls onePerPage = CONTROLS.withMaxResults(1);
        String cursor = service.impact(new ImpactQuery(null, null, new DiffSeedRequest(null, null, null), false,
                onePerPage, null)).continuation().cursor();
        repo.write(PATH, V1_A_EDITED);

        ImpactResult replay = service.impact(new ImpactQuery(null, null, new DiffSeedRequest(null, null, null),
                false, onePerPage, cursor));

        assertThat(replay.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(replay.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(A);
        assertThat(replay.impacted()).extracting(ImpactHop::artifactId).containsExactly(T);
        assertThat(replay.continuation().offset()).isEqualTo(1);
    }

    @Test
    void equalResolvedOriginsDoNotInterchangeExplicitAndDiffOrDifferentSeedRanges() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        repo.write(PATH, V1_A_EDITED);
        var one = CONTROLS.withMaxResults(1);
        var request = new DiffSeedRequest(null, null, null);
        ImpactResult initial = service.impact(new ImpactQuery(null, null, request, false, one, null));
        String token = initial.continuation().cursor();
        assertThat(initial.impacted()).extracting(ImpactHop::artifactId).containsExactly(T);

        var same = new DiffSeedRequest("HEAD", null, List.of());
        ImpactResult next = service.impact(new ImpactQuery(null, null, same, false, one, token));
        assertThat(next.impacted()).extracting(ImpactHop::artifactId).containsExactly(CA);
        assertThat(next.continuation()).isNull();
        assertThat(next.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.cursor_origin_mismatch");
        for (var query : List.of(new ImpactQuery(null, List.of(A), null, false, one, token),
                new ImpactQuery(null, null, new DiffSeedRequest(null, null, List.of(PATH)), false, one, token))) {
            var restarted = service.impact(query);
            assertThat(restarted.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
            assertThat(restarted.impacted()).isEqualTo(initial.impacted());
            assertThat(restarted.continuation().cursor()).isNotEqualTo(token);
        }

        repo.write(PATH, V1.replace("void a()", "void a( )"));
        var changed = service.impact(new ImpactQuery(null, null, request, false, one, token));
        assertThat(changed.origins().entries()).singleElement().satisfies(origin -> {
            assertThat(origin.resolvedId()).isEqualTo(A);
            assertThat(origin.seededBy()).containsExactly(new SeedRange(PATH, "BASE", 4, 4));
        });
        assertThat(changed.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(changed.impacted()).isEqualTo(initial.impacted());
        assertThat(changed.continuation().cursor()).isNotEqualTo(token);
    }

    @Test
    void aConflictingDiffRequestStartsNoProcess() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        String base = repo.commit("v1");
        CountingLauncher launcher = CountingLauncher.system();
        RetrievalService service = indexedAtV1().build().withImpactProcessLauncher(launcher);

        ImpactResult result = service.impact(new ImpactQuery(A, null, new DiffSeedRequest(base, null, null), false,
                CONTROLS, null));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.origin_mode_conflict");
        assertThat(launcher.calls()).isEmpty();
    }

    @Test
    void anEmptyDiffIsAnInformationalNoOriginsReply() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().diff().changedFiles()).isZero();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.no_origins"))
                .singleElement().extracting(Diagnostic::severity).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void anUntrackedFileIsCountedAndListedButNeverSeeded() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        repo.write(PATH, V1_A_EDITED).write("src/p/New.java", "class New {}\n");

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.origins().diff().untrackedFiles()).isEqualTo(1);
        assertThat(result.origins().diff().untrackedPaths()).containsExactly("src/p/New.java");
        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(A);
    }

    @Test
    void aMissingFactCacheIsUnavailableNeverAGuessedSide() throws Exception {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().build();
        Files.delete(FileFactCache.cachePath(IndexingCoordinator.workspacePath(root)));
        repo.write(PATH, V1_A_EDITED);

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.diff_unavailable"))
                .singleElement().satisfies(d -> assertThat(d.message()).contains("fingerprint"));
    }

    @Test
    void aFactCacheFromAnotherGenerationIsUnavailableNeverMappedOntoThisSnapshot() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = indexedAtV1().factCacheOwner("generation-0").build();
        repo.write(PATH, V1_A_EDITED);

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.diff_unavailable"))
                .singleElement().satisfies(d -> {
                    assertThat(d.message()).isEqualTo("The indexed fingerprints belong to another index generation "
                            + "than the loaded graph (an index run is publishing, one stopped part-way, or a snapshot "
                            + "was imported without its fact cache), so no changed file can be matched to a side.");
                    assertThat(d.recommendedAction()).isEqualTo("Retry once indexing has finished, or re-index the project.");
                });
    }

    @Test
    void aContentReadThatOverrunsItsBoundIsUnavailableNeverAStaleFile() {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1);
        repo.commit("v1");
        ProcessLauncher truncatingBatch = (command, cwd, env, stdin, timeout, max) -> command.contains("--batch")
                ? new ProcessLauncher.Result(-1, new byte[0], false, false, true)
                : ProcessLauncher.system().run(command, cwd, env, stdin, timeout, max);
        RetrievalService service = indexedAtV1().build().withImpactProcessLauncher(truncatingBatch);
        repo.write(PATH, V1_A_EDITED);

        ImpactResult result = service.impact(diff(null, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.diff_unavailable");
        assertThat(result.diagnostics().get(0).message())
                .isEqualTo("git cat-file --batch output exceeded the size bound; narrow diffPaths.");
    }

    private DiffIndexFixture indexedAtV1() {
        return new DiffIndexFixture(root).file(PATH, V1)
                .artifact(T, "java.class", PATH, 3, 10).artifact(A, "java.method", PATH, 4, 6)
                .artifact(D, "java.method", PATH, 7, 9)
                .artifact(CA, "java.method", "src/q/CA.java", 1, 3).artifact(CD, "java.method", "src/q/CD.java", 1, 3)
                .link(T, A, "declares").link(T, D, "declares").link(CA, A, "calls").link(CD, D, "calls");
    }

    private static ImpactQuery diff(String baseRef, String headRef) {
        return new ImpactQuery(null, null, new DiffSeedRequest(baseRef, headRef, null), false, CONTROLS, null);
    }
}
