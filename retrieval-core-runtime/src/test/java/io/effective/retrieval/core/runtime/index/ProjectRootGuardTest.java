package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 194 (FR-001..004/007/009, TQ enumeration items 2/3/15): every guard rule BOTH directions,
 * the full force-override matrix, refusal precedence, and exact pinned message strings
 * (contracts/messages-and-envelopes.md §2).
 */
class ProjectRootGuardTest {

    @TempDir
    Path tempDir;

    // ---- FR-001 existence: both directions, both force values, M3 file-as-root clause ----

    @Test
    void nonExistentRootRefusedWithRootNotFoundAndPinnedMessage() {
        Path missing = tempDir.resolve("no-such-dir");
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(missing, false);
        Diagnostic diagnostic = refusalOf(verdict);
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.message()).isEqualTo(
                "Project root '" + missing + "' does not exist. No workspace was created. A mis-quoted "
                        + "command line (e.g. er index --project-root <path>) is a common cause — the root "
                        + "is positional: er index <path>.");
    }

    @Test
    void forceNeverOverridesTheExistenceRefusal() {
        Path missing = tempDir.resolve("no-such-dir");
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(missing, true));
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
    }

    @Test
    void fileAsRootRefusedWithTheExistsButNotADirectoryClause() throws Exception {
        Path file = Files.writeString(tempDir.resolve("a-file.txt"), "x");
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(file, false));
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertThat(diagnostic.message()).isEqualTo(
                "Project root '" + file + "' is not usable (exists but is not a directory). No workspace "
                        + "was created. A mis-quoted command line (e.g. er index --project-root <path>) is "
                        + "a common cause — the root is positional: er index <path>.");
    }

    @Test
    void existingDirectoryWithAFilePassesWithoutDiagnostics() throws Exception {
        Path root = projectDir("proj", "pom.xml");
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(root, false);
        assertThat(verdict).isInstanceOf(ProjectRootGuard.Proceed.class);
        assertThat(((ProjectRootGuard.Proceed) verdict).warnings()).isEmpty();
    }

    // ---- FR-002 suspicious shape: each rule refused / clean paths pass; never overridable ----

    @Test
    void flagLikeNameElementRefusedAsSuspiciousWithPinnedMessage() throws Exception {
        Path flagDir = tempDir.resolve("--project-root");
        Files.createDirectories(flagDir);
        Files.writeString(flagDir.resolve("f.txt"), "x");
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(flagDir, false));
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.message()).isEqualTo(
                "Project root '" + flagDir + "' looks like a mis-quoted command line (flag-like or "
                        + "'='-containing path element, or the filesystem root). Refusing to create a "
                        + "workspace. Use a clean absolute path: er index <path>.");
    }

    @Test
    void deeperFlagLikeElementRefusedEvenWhenTheLeafIsClean() throws Exception {
        // Spec edge case: /data/--archive/proj — the documented accepted false-positive.
        Path nested = tempDir.resolve("--archive").resolve("proj");
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("f.txt"), "x");
        assertThat(refusalOf(ProjectRootGuard.evaluate(nested, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    @Test
    void equalsContainingElementRefusedAsTheDocumentedFalsePositive() throws Exception {
        // 'run=42' is a legitimate-looking dir name but the '=' rule refuses it by design (the real
        // observed junk dir was literally '--project-root=/'); remediation = use a clean path.
        Path runDir = tempDir.resolve("run=42");
        Files.createDirectories(runDir);
        Files.writeString(runDir.resolve("f.txt"), "x");
        assertThat(refusalOf(ProjectRootGuard.evaluate(runDir, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    @Test
    void filesystemRootRefusedAsSuspiciousAndForceIsInert() {
        Path fsRoot = Path.of("/");
        assertThat(refusalOf(ProjectRootGuard.evaluate(fsRoot, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
        assertThat(refusalOf(ProjectRootGuard.evaluate(fsRoot, true)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    @Test
    void depthOnePathIsNotSuspicious() {
        // A depth-1 path like /home has ONE name element — only zero-element paths (the fs root) are
        // suspicious by rule (c). Using a non-existent depth-1 name keeps the test hermetic: the
        // verdict falls through to FR-001 not_found, proving the suspicious rule did NOT fire first.
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(Path.of("/er-194-no-such-root"), false));
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);
    }

    @Test
    void normalizedRelativeDashInputIsRefusedAsSuspicious() throws Exception {
        // The './-foo' mis-quote class: callers normalize, leaving a '-foo' name element.
        Path dashDir = tempDir.resolve("-foo");
        Files.createDirectories(dashDir);
        Files.writeString(dashDir.resolve("f.txt"), "x");
        Path normalized = tempDir.resolve("./-foo").toAbsolutePath().normalize();
        assertThat(refusalOf(ProjectRootGuard.evaluate(normalized, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    // ---- FR-004 precedence: exactly one refusal, pinned order ----

    @Test
    void suspiciousBeatsNotFoundForAFlagLikeMissingPath() {
        Path missingFlag = tempDir.resolve("--does-not-exist");
        assertThat(refusalOf(ProjectRootGuard.evaluate(missingFlag, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    @Test
    void suspiciousBeatsEmptinessForAnEmptyEqualsDir() throws Exception {
        Path emptyEquals = tempDir.resolve("a=b");
        Files.createDirectories(emptyEquals);
        assertThat(refusalOf(ProjectRootGuard.evaluate(emptyEquals, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_SUSPICIOUS);
    }

    // ---- FR-003 emptiness: both directions, workspace exclusion, pinned message ----

    @Test
    void emptyDirectoryRefusedWithoutForceNamingTheOverride() throws Exception {
        Path empty = Files.createDirectories(tempDir.resolve("empty"));
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(empty, false));
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_EMPTY_DIR);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.message()).isEqualTo(
                "Project root '" + empty + "' is an empty directory (nothing to index). No workspace was "
                        + "created. Pass --force (CLI) or force:true (MCP) to index it anyway.");
    }

    @Test
    void oneFileDirectoryPassesTheEmptinessRule() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("one-file"));
        Files.writeString(root.resolve("data.bin"), "x");
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(root, false);
        assertThat(verdict).isInstanceOf(ProjectRootGuard.Proceed.class);
    }

    @Test
    void workspaceOnlyDirectoryStillRefusedAsEmpty() throws Exception {
        // The historical junk-dir shape: only a leftover .effective-retrieval inside.
        Path root = Files.createDirectories(tempDir.resolve("junk"));
        Files.createDirectories(root.resolve(".effective-retrieval"));
        assertThat(refusalOf(ProjectRootGuard.evaluate(root, false)).code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_EMPTY_DIR);
    }

    @Test
    void workspacePlusOneFileDirectoryPasses() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("ws-plus-file"));
        Files.createDirectories(root.resolve(".effective-retrieval"));
        Files.writeString(root.resolve("notes.md"), "# n");
        assertThat(ProjectRootGuard.evaluate(root, false)).isInstanceOf(ProjectRootGuard.Proceed.class);
    }

    // ---- FR-009 force matrix + Q1 two-WARN row (enumeration items 3 and 15) ----

    @Test
    void emptyDirUnderForceProceedsWithExactlyTwoWarnsInPinnedOrder() throws Exception {
        Path empty = Files.createDirectories(tempDir.resolve("empty-forced"));
        ProjectRootGuard.Proceed proceed = (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(empty, true);
        assertThat(proceed.warnings()).hasSize(2);
        Diagnostic emptyWarn = proceed.warnings().get(0);
        Diagnostic markerWarn = proceed.warnings().get(1);
        assertThat(emptyWarn.code()).isEqualTo(IndexDiagnosticCodes.ROOT_EMPTY_DIR);
        assertThat(emptyWarn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(emptyWarn.message()).isEqualTo(
                "Project root '" + empty + "' is an empty directory; indexing proceeded because force was "
                        + "set.");
        assertThat(markerWarn.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
        assertThat(markerWarn.severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void markerlessNonEmptyDirProceedsWithExactlyTheMarkerWarnBothForceValues() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("markerless"));
        Files.writeString(root.resolve("data.bin"), "x");
        for (boolean force : new boolean[] {false, true}) {
            ProjectRootGuard.Proceed proceed =
                    (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(root, force);
            assertThat(proceed.warnings()).hasSize(1);
            Diagnostic warn = proceed.warnings().getFirst();
            assertThat(warn.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
            assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(warn.message()).isEqualTo(
                    "Project root '" + root + "' has no build file, VCS marker, or recognized source "
                            + "layout. Indexing proceeds (documentation-only corpora are supported).");
        }
    }

    @Test
    void normalMarkerRichRootProceedsWithZeroNewDiagnosticsBothForceValues() throws Exception {
        Path root = projectDir("normal", "pom.xml");
        for (boolean force : new boolean[] {false, true}) {
            ProjectRootGuard.Proceed proceed =
                    (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(root, force);
            assertThat(proceed.warnings()).isEmpty();
        }
    }

    // ---- FR-007 marker suppression: each marker + detected source layout, both directions ----

    @Test
    void everyPinnedMarkerIndividuallySuppressesTheMarkerWarn() throws Exception {
        for (String marker : ProjectRootGuard.PROJECT_MARKERS) {
            Path root = Files.createDirectories(tempDir.resolve("marker-" + marker.replace('.', '_')));
            Files.writeString(root.resolve("data.bin"), "x");
            if (".git".equals(marker)) {
                Files.createDirectories(root.resolve(marker));
            } else {
                Files.writeString(root.resolve(marker), "");
            }
            ProjectRootGuard.Proceed proceed =
                    (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(root, false);
            assertThat(proceed.warnings())
                    .as("marker %s must suppress the WARN", marker)
                    .isEmpty();
        }
    }

    @Test
    void detectedSourceLayoutSuppressesTheMarkerWarnWithoutAnyMarkerFile() throws Exception {
        // No marker file, but the root-Java fallback (src/main/java) yields a detected source root.
        Path root = Files.createDirectories(tempDir.resolve("layout-only"));
        Files.createDirectories(root.resolve("src/main/java"));
        ProjectRootGuard.Proceed proceed = (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(root, false);
        assertThat(proceed.warnings()).isEmpty();
    }

    @Test
    void markdownOnlyCorpusProceedsWithExactlyOneMarkerWarn() throws Exception {
        Path docs = Files.createDirectories(tempDir.resolve("docs-only"));
        Files.writeString(docs.resolve("guide.md"), "# guide");
        ProjectRootGuard.Proceed proceed = (ProjectRootGuard.Proceed) ProjectRootGuard.evaluate(docs, false);
        assertThat(proceed.warnings()).hasSize(1);
        assertThat(proceed.warnings().getFirst().code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
    }

    // ---- symlink + diagnostic-shape pins ----

    @Test
    void symlinkToARealProjectDirectoryFollowsTheLinkAndPasses() throws Exception {
        Path target = projectDir("link-target", "pom.xml");
        Path link = tempDir.resolve("link");
        Files.createSymbolicLink(link, target);
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(link, false);
        assertThat(verdict).isInstanceOf(ProjectRootGuard.Proceed.class);
        assertThat(((ProjectRootGuard.Proceed) verdict).warnings()).isEmpty();
    }

    @Test
    void refusalDiagnosticsMintNoGenerationAndCarryTheGuardProducer() {
        Diagnostic diagnostic = refusalOf(ProjectRootGuard.evaluate(tempDir.resolve("nope"), false));
        assertThat(diagnostic.generationId()).isEqualTo("not-indexed");
        assertThat(diagnostic.producer()).isEqualTo("project-root-guard");
    }

    private Path projectDir(String name, String marker) throws Exception {
        Path root = Files.createDirectories(tempDir.resolve(name));
        Files.writeString(root.resolve(marker), "<project/>");
        Files.writeString(root.resolve("Some.java"), "class Some {}");
        return root;
    }

    private static Diagnostic refusalOf(ProjectRootGuard.Verdict verdict) {
        assertThat(verdict).isInstanceOf(ProjectRootGuard.Refusal.class);
        return ((ProjectRootGuard.Refusal) verdict).diagnostic();
    }

    // ---- Feature 349 (FR-025a, rule 51): the probe stays gated behind a project marker --------

    @Test
    void aMarkerPresentMeansTheGuardNEVERRunsItsSecondFullResolveProbe() throws Exception {
        // Non-change regression. The guard runs a SECOND full ProjectProfileResolver.resolve(), which
        // after feature 349 costs a filesystem walk. It is gated behind "no project marker found",
        // and `.git` is a marker — so every real checkout short-circuits and the walk is paid once
        // per index rather than twice. If that gate were lost, every index would silently double its
        // root-resolution cost, and no existing test would notice.
        Files.createDirectories(tempDir.resolve(".git"));
        Files.createDirectories(tempDir.resolve("src/main/java"));

        // Feature 357: counted LOCALLY. This was a before/after delta on a process-global AtomicLong,
        // which a concurrent evaluate() in the same JVM could inflate between the two reads.
        java.util.concurrent.atomic.AtomicInteger probes = new java.util.concurrent.atomic.AtomicInteger();
        ProjectRootGuard.evaluate(tempDir, false, probes::incrementAndGet);

        assertThat(probes.get()).isZero();
    }

    @Test
    void noMarkerMeansTheProbeDoesRunExactlyOnce() throws Exception {
        // The other direction, so the assertion above cannot pass by the probe never running at all.
        Files.createDirectories(tempDir.resolve("docs"));
        Files.writeString(tempDir.resolve("docs/readme.txt"), "text");

        java.util.concurrent.atomic.AtomicInteger probes = new java.util.concurrent.atomic.AtomicInteger();
        ProjectRootGuard.evaluate(tempDir, false, probes::incrementAndGet);

        assertThat(probes.get()).isEqualTo(1);
    }
}
