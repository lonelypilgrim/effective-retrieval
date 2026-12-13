package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Feature 194: the shared project-root create-guard — a deterministic, side-effect-free rule set
 * evaluated at the two OPERATOR surfaces before anything touches disk
 * ({@code RetrievalCliFacade.index} before {@code IndexWriterLock.tryAcquire};
 * {@code McpRetrievalFacade.indexProject} before {@code AsyncIndexingCoordinator.submit} and before
 * its sync-ctor branch). It refuses junk roots (non-existent / flag-shaped / filesystem root /
 * empty directory) with stable {@code index.root_*} diagnostics and emits the WARN-only
 * project-marker heuristic on the proceed path (documentation-only corpora are supported — never
 * refused).
 *
 * <p>Rule precedence (FR-004 — exactly one refusal fires): suspicious-shape (FR-002) → existence
 * (FR-001) → emptiness (FR-003, the only force-overridable rule). The marker WARN (FR-007) is only
 * evaluated on the proceed path, and the (expensive) project-profile auto-detection runs ONLY when
 * no marker file is present, so marker-rich roots (OpenMRS/shopizer) never pay a second profile
 * resolution (plan-critique IP-1).
 *
 * <p>Deliberately NOT placed at the {@code RetrievalService.indexProject} seam (adjudication F1/D5):
 * the service is the embedded/library seam and direct-service test fixtures legitimately index bare
 * temp dirs. Re-open criterion: any NEW production caller of {@code RetrievalService.indexProject}
 * MUST add this guard call.
 *
 * @since 194
 */
public final class ProjectRootGuard {

    /** The tool's own workspace directory, excluded from the FR-003 emptiness check. */
    static final String WORKSPACE_DIR_NAME = ".effective-retrieval";

    /** FR-007 pinned marker set; presence of ANY suppresses the markerless WARN (and the resolve). */
    static final List<String> PROJECT_MARKERS = List.of(
            "pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
            "package.json", ".git");

    /** Stable producer for guard diagnostics (no generation is minted on a refusal — RC-004). */
    private static final String PRODUCER = "project-root-guard";

    /** The no-generation precedent value used by both facades' status diagnostics. */
    private static final String NO_GENERATION = "not-indexed";

    /** Guard verdict: exactly one refusal, or a proceed carrying 0..2 WARNs in pinned rule order. */
    public sealed interface Verdict permits Refusal, Proceed {
    }

    /** A refusal — the single ERROR diagnostic to surface; nothing may be created on disk. */
    public record Refusal(Diagnostic diagnostic) implements Verdict {
    }

    /** A proceed — WARNs (pinned order: [root_empty_dir(force-override)?, root_no_project_markers?]). */
    public record Proceed(List<Diagnostic> warnings) implements Verdict {
        public Proceed {
            warnings = List.copyOf(warnings == null ? List.of() : warnings);
        }
    }

    private ProjectRootGuard() {
    }

    /**
     * Evaluates the guard rule set against {@code normalizedRoot} (callers pass
     * {@code toAbsolutePath().normalize()} output — existing facade semantics; symlinks are followed
     * by the {@code Files} probes, matching the spec's "evaluate the resolved target" edge case).
     */
    public static Verdict evaluate(Path normalizedRoot, boolean force) {
        return evaluate(normalizedRoot, force, () -> { });
    }

    /**
     * Feature 357: {@link #evaluate} with an observer invoked each time the expensive auto-detection
     * probe runs, so feature 349's FR-025a assertion ("the probe is paid once per index, not twice")
     * can be made without a process-global counter.
     *
     * <p>It WAS such a counter — a {@code static final AtomicLong} whose mutable CONTENTS every test
     * class in the JVM shared. The test read it as a before/after delta, which narrows the window but
     * does not close it: a concurrent {@code evaluate} landing between the two reads inflates the
     * delta and fails a correct test. Same defect as the three seams this feature removes, wearing
     * {@code final} as a disguise — which is exactly why the FR-007 guard now looks at mutable
     * static CONTENTS and not only at the {@code final} modifier.
     */
    static Verdict evaluate(Path normalizedRoot, boolean force, Runnable onAutoDetectionProbe) {
        // FR-002 — suspicious shape (never overridable): flag-like or '='-containing name element,
        // or zero name elements (the filesystem root).
        if (isSuspicious(normalizedRoot)) {
            return new Refusal(diagnostic(IndexDiagnosticCodes.ROOT_SUSPICIOUS, DiagnosticSeverity.ERROR,
                    "Project root '" + normalizedRoot + "' looks like a mis-quoted command line (flag-like or "
                            + "'='-containing path element, or the filesystem root). Refusing to create a "
                            + "workspace. Use a clean absolute path: er index <path>."));
        }
        // FR-001 — existence (never overridable); file-as-root carries the M3 clause.
        if (!Files.exists(normalizedRoot)) {
            return new Refusal(diagnostic(IndexDiagnosticCodes.ROOT_NOT_FOUND, DiagnosticSeverity.ERROR,
                    "Project root '" + normalizedRoot + "' does not exist. No workspace was created. "
                            + "A mis-quoted command line (e.g. er index --project-root <path>) is a common "
                            + "cause — the root is positional: er index <path>."));
        }
        if (!Files.isDirectory(normalizedRoot)) {
            return new Refusal(diagnostic(IndexDiagnosticCodes.ROOT_NOT_FOUND, DiagnosticSeverity.ERROR,
                    "Project root '" + normalizedRoot + "' is not usable (exists but is not a directory). "
                            + "No workspace was created. A mis-quoted command line (e.g. er index "
                            + "--project-root <path>) is a common cause — the root is positional: "
                            + "er index <path>."));
        }
        // FR-003 — emptiness (the ONLY force-overridable refusal); excludes the tool's own workspace
        // so a junk dir holding only a leftover .effective-retrieval still refuses on re-run.
        boolean empty = isEmptyExcludingWorkspace(normalizedRoot);
        if (empty && !force) {
            return new Refusal(diagnostic(IndexDiagnosticCodes.ROOT_EMPTY_DIR, DiagnosticSeverity.ERROR,
                    "Project root '" + normalizedRoot + "' is an empty directory (nothing to index). "
                            + "No workspace was created. Pass --force (CLI) or force:true (MCP) to index it "
                            + "anyway."));
        }
        List<Diagnostic> warnings = new ArrayList<>(2);
        if (empty) {
            warnings.add(diagnostic(IndexDiagnosticCodes.ROOT_EMPTY_DIR, DiagnosticSeverity.WARN,
                    "Project root '" + normalizedRoot + "' is an empty directory; indexing proceeded because "
                            + "force was set."));
        }
        // FR-007 — marker WARN (proceed path only, never blocks). The project-profile resolution is
        // gated behind "no marker file found" (IP-1): marker-rich roots short-circuit on the cheap
        // Files.exists probes and never pay the Maven/Gradle detection walk.
        if (!hasProjectMarker(normalizedRoot) && autoDetectionFindsNoSourceRoots(normalizedRoot, onAutoDetectionProbe)) {
            warnings.add(diagnostic(IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS, DiagnosticSeverity.WARN,
                    "Project root '" + normalizedRoot + "' has no build file, VCS marker, or recognized "
                            + "source layout. Indexing proceeds (documentation-only corpora are supported)."));
        }
        return new Proceed(warnings);
    }

    private static boolean isSuspicious(Path normalizedRoot) {
        if (normalizedRoot.getNameCount() == 0) {
            return true; // the filesystem root
        }
        for (int i = 0; i < normalizedRoot.getNameCount(); i++) {
            String element = normalizedRoot.getName(i).toString();
            if (element.startsWith("-") || element.contains("=")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEmptyExcludingWorkspace(Path root) {
        try (Stream<Path> entries = Files.list(root)) {
            return entries.noneMatch(entry -> !WORKSPACE_DIR_NAME.equals(entry.getFileName().toString()));
        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to list project root " + root, ex);
        }
    }

    private static boolean hasProjectMarker(Path root) {
        for (String marker : PROJECT_MARKERS) {
            if (Files.exists(root.resolve(marker))) {
                return true;
            }
        }
        return false;
    }

    /**
     * CP-1: {@code ProjectProfileResolver.autoDetect} is private; the public path is
     * {@code resolve(root, null)} (a null configured profile yields the pure auto-detection result —
     * mirrors {@code IndexingCoordinator}'s construction), whose {@code roots()} is empty exactly when
     * all detector branches (Maven, Gradle/component, root-Java fallback) found nothing.
     */
    private static boolean autoDetectionFindsNoSourceRoots(Path root, Runnable onProbe) {
        // Feature 349: this is a SECOND full profile resolution, and it now costs a filesystem walk.
        // It stays gated behind "no project marker" (IP-1) — `.git` is a marker, so every checkout
        // short-circuits and the walk is paid once per index, not twice. Counted so a test can prove
        // the gate still holds rather than assuming it.
        onProbe.run();
        return new ProjectProfileResolver(new MavenProjectRootDetector())
                .resolve(root, null)
                .roots()
                .isEmpty();
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(), null,
                NO_GENERATION, PRODUCER);
    }
}
