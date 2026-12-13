package io.effective.retrieval.javaparse.enrich;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Feature 260 (FR-002/003/003a/004/005/011, A7): the shared canonical-containment validator that governs
 * which {@code dependencyJars}/{@code bytecodeRoots} candidates may be opened. Applied IDENTICALLY in both
 * jar-loading lanes (ASM enricher {@link AsmBytecodeEnricher} + JavaSymbolSolver) so the two cannot
 * diverge (FR-006). See {@code contracts/external-root-admission.md} and the spec Security pseudocode.
 *
 * <p>Security posture (default-deny): an entry whose canonical real path lands OUTSIDE {@code projectRoot}
 * is admitted ONLY when it is contained — on a path-ELEMENT boundary, real-path resolved — under at least
 * one explicitly declared, validated external root. In-tree (under-projectRoot) entries take an unchanged
 * lexical fast path so the no-declaration / in-tree case is byte-identical to the pre-feature baseline
 * (FR-005, I4). The guard is PURE: a DENY never opens the candidate (no {@code JarFile}/{@code
 * JarTypeSolver}; the glob base is gated before {@code expandGlob} runs).
 */
public final class ExternalRootGuard {

    /** Why a declared root was rejected (FR-002 {@code reason} enum). */
    private enum UnusableReason {
        NOT_ABSOLUTE,
        MISSING,
        NOT_A_DIRECTORY,
        NOT_READABLE
    }

    private final Path projectRoot;
    /** {@code projectRoot.toRealPath()} if it succeeds, else {@code null} (declared-root-only fallback). */
    private final Path projectRootReal;
    /** Lexically-normalized projectRoot for the in-tree fast path (no FS access). */
    private final Path projectRootNormalized;
    /** Canonical real paths of the surviving declared roots (de-duplicated). */
    private final List<Path> realRoots;
    private final boolean declared;
    private final int admittedRootCount;
    private final int droppedRootCount;
    private final String generationId;
    private final Consumer<Diagnostic> sink;

    private ExternalRootGuard(Path projectRoot, Path projectRootReal, Path projectRootNormalized,
            List<Path> realRoots, boolean declared, int admittedRootCount, int droppedRootCount,
            String generationId, Consumer<Diagnostic> sink) {
        this.projectRoot = projectRoot;
        this.projectRootReal = projectRootReal;
        this.projectRootNormalized = projectRootNormalized;
        this.realRoots = realRoots;
        this.declared = declared;
        this.admittedRootCount = admittedRootCount;
        this.droppedRootCount = droppedRootCount;
        this.generationId = generationId;
        this.sink = sink;
    }

    /**
     * Validate the declared roots once and build a guard. Each bad root emits one
     * {@code external_root_unusable} carrying a distinguishing {@code reason} (FR-002/008); validation
     * never throws and continues with surviving roots.
     *
     * @param projectRoot the indexing project root (may be {@code null} — A7)
     * @param declaredRoots raw {@code externalDependencyRoots} path strings
     * @param generationId diagnostic generation id
     * @param sink diagnostic sink
     */
    public static ExternalRootGuard create(Path projectRoot, List<String> declaredRoots,
            String generationId, Consumer<Diagnostic> sink) {
        Consumer<Diagnostic> safeSink = sink == null ? d -> { } : sink;
        List<String> roots = declaredRoots == null ? List.of() : declaredRoots;
        boolean declared = !roots.isEmpty();

        // De-duplicate surviving canonical roots so a candidate under overlapping declared roots is counted
        // once (spec edge "Duplicate / overlapping declared roots").
        Set<Path> realRoots = new LinkedHashSet<>();
        int admitted = 0;
        int dropped = 0;
        for (String raw : roots) {
            UnusableReason reason = validateRoot(raw);
            if (reason != null) {
                emitUnusable(safeSink, generationId, raw, reason);
                dropped++;
                continue;
            }
            try {
                realRoots.add(Path.of(raw).toRealPath());
                admitted++;
            } catch (IOException ex) {
                // A race between the directory checks and toRealPath (e.g. removed mid-validation): treat as
                // missing rather than throwing.
                emitUnusable(safeSink, generationId, raw, UnusableReason.MISSING);
                dropped++;
            }
        }

        Path projectRootReal = null;
        Path projectRootNormalized = null;
        if (projectRoot != null) {
            projectRootNormalized = projectRoot.normalize();
            try {
                projectRootReal = projectRoot.toRealPath();
            } catch (IOException ex) {
                // Edge: project root missing/unreadable during a live index — fall back to declared-root
                // containment only (no in-tree real root available); never throw.
                projectRootReal = null;
            }
        }
        return new ExternalRootGuard(projectRoot, projectRootReal, projectRootNormalized,
                List.copyOf(realRoots), declared, admitted, dropped, generationId, safeSink);
    }

    /** FR-002: classify a declared root, returning the rejection reason or {@code null} when usable. */
    private static UnusableReason validateRoot(String raw) {
        Path path;
        try {
            path = Path.of(raw);
        } catch (RuntimeException ex) {
            return UnusableReason.NOT_ABSOLUTE;
        }
        if (!path.isAbsolute()) {
            return UnusableReason.NOT_ABSOLUTE;
        }
        if (!Files.exists(path)) {
            return UnusableReason.MISSING;
        }
        if (!Files.isDirectory(path)) {
            return UnusableReason.NOT_A_DIRECTORY;
        }
        if (!Files.isReadable(path)) {
            return UnusableReason.NOT_READABLE;
        }
        return null;
    }

    /** Number of declared roots that validated as usable (distinct canonical paths). */
    public int admittedRootCount() {
        return admittedRootCount;
    }

    /** Number of declared roots dropped as unusable. */
    public int droppedRootCount() {
        return droppedRootCount;
    }

    /** Whether the {@code externalDependencyRoots} field was declared non-empty (drives FR-009). */
    public boolean declared() {
        return declared;
    }

    /**
     * Decide admission for ONE concrete candidate path (a jar file or a {@code bytecodeRoots} directory).
     * On DENY, emits {@code external_root_denied} and the caller MUST NOT open the path (I2). The decision
     * is made on the canonical real path for out-of-tree candidates and lexically for in-tree ones
     * (FR-004/005/011).
     */
    public boolean admit(Path candidate) {
        if (projectRoot == null) {
            return admitWithoutProjectRoot(candidate);
        }
        // Existing wiring: a relative entry resolves against projectRoot; an absolute entry is used as-is.
        Path resolved = candidate.isAbsolute() ? candidate : projectRoot.resolve(candidate);
        // FAST in-tree path (FR-005): lexical normalize, NO FS access. A missing in-tree jar stays a
        // downstream no-op (never pre-open-denied) — byte-identical baseline.
        if (resolved.normalize().startsWith(projectRootNormalized)) {
            return true;
        }
        // Out-of-tree (absolute elsewhere, or relative-../-escape): containment must be PROVEN.
        if (!Files.exists(resolved)) {
            return deny(resolved); // can't prove containment, never open (A5)
        }
        Path real;
        try {
            real = resolved.toRealPath();
        } catch (IOException ex) {
            return deny(resolved);
        }
        // Symlink lands back under projectRoot's real path → admit (in-tree-by-real-path).
        if (projectRootReal != null && real.startsWith(projectRootReal)) {
            return true;
        }
        if (containedUnderDeclaredRoot(real)) {
            return true;
        }
        return deny(resolved);
    }

    /**
     * A7: no in-tree fast path — every candidate goes through the declared-root gate. A relative entry
     * cannot be resolved without a projectRoot, and a non-existent entry cannot be proven contained, so
     * both are denied. An absolute, existing candidate is admitted only under a declared root.
     */
    private boolean admitWithoutProjectRoot(Path candidate) {
        if (!candidate.isAbsolute()) {
            return deny(candidate);
        }
        if (!Files.exists(candidate)) {
            return deny(candidate);
        }
        Path real;
        try {
            real = candidate.toRealPath();
        } catch (IOException ex) {
            return deny(candidate);
        }
        if (containedUnderDeclaredRoot(real)) {
            return true;
        }
        return deny(candidate);
    }

    /**
     * FR-003a: gate a glob entry's resolved BASE directory BEFORE any enumeration. Returns true iff the
     * base dir passes containment; on false emits {@code external_root_denied} and the caller MUST NOT call
     * {@code expandGlob} (no directory listing of out-of-gate locations — T7).
     */
    public boolean admitGlobBase(Path globPath) {
        Path base = globPath.getParent();
        if (base == null) {
            return deny(globPath);
        }
        return admit(base);
    }

    /**
     * FR-009 dedup helper: if {@code candidate} resolves to a real path contained under a declared root,
     * return that canonical real-path string (for distinct counting); otherwise {@code null}. In-tree
     * fast-path entries return {@code null} (they are not "resolved under a declared root"). Never opens
     * the candidate.
     */
    public String canonicalIfUnderDeclaredRoot(Path candidate) {
        Path resolved = (projectRoot != null && !candidate.isAbsolute())
                ? projectRoot.resolve(candidate) : candidate;
        if (!Files.exists(resolved)) {
            return null;
        }
        Path real;
        try {
            real = resolved.toRealPath();
        } catch (IOException ex) {
            return null;
        }
        return containedUnderDeclaredRoot(real) ? real.toString() : null;
    }

    /** FR-011: element-boundary containment of a real path under any surviving declared real root. */
    private boolean containedUnderDeclaredRoot(Path real) {
        for (Path root : realRoots) {
            if (real.startsWith(root)) {
                return true;
            }
        }
        return false;
    }

    private boolean deny(Path candidate) {
        sink.accept(new Diagnostic(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED, DiagnosticSeverity.WARN,
                "Denied dependency-jar/bytecode-root path outside the project root and every declared "
                        + "external root: " + candidate,
                List.of(), "retrieval-profile.yml", List.of(),
                "Declare a covering directory under pluginSettings.java-parse.externalDependencyRoots, "
                        + "or remove the out-of-tree path.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("path", candidate.toString(), "reason", "not-under-projectRoot-or-declared-root")));
        return false;
    }

    private static void emitUnusable(Consumer<Diagnostic> sink, String generationId, String rootPath,
            UnusableReason reason) {
        sink.accept(new Diagnostic(JavaParseDiagnosticCodes.EXTERNAL_ROOT_UNUSABLE, DiagnosticSeverity.WARN,
                "Declared external dependency root is unusable (" + reason + "): " + rootPath,
                List.of(), "retrieval-profile.yml", List.of(),
                "Fix pluginSettings.java-parse.externalDependencyRoots to point at an existing, readable, "
                        + "absolute directory.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("root", rootPath, "reason", reason.name())));
    }
}
