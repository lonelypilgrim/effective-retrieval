package io.effective.retrieval.javaparse.enrich;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CalleeSignature;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.LambdaCallFacts;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.MethodReferenceFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Feature 241 (FR-006/FR-008/FR-011/FR-018, contracts/enricher-spi.md): the ASM-backed
 * {@link JavaSemanticEnricher}. It builds a bytecode-fact index (FQN → {@link TypeFacts}) ONCE per run
 * from the {@link BytecodeRootResolver} output and caches it in the shared {@link ParseRunState}, so
 * every extractor in the run queries the same index.
 *
 * <p>Facts carry {@link Confidence#INFERRED} + {@link EnricherProvenance} (bytecode path + staleness).
 * Resilience: a corrupt/unreadable {@code .class} or jar is SKIPPED with a diagnostic and never throws
 * out of the run; a total index-build failure DISABLES the enricher (empty index) with a diagnostic
 * rather than failing the run. {@code resolveType} resolves supertype/interfaces/annotations;
 * {@code resolveCall} is not yet supported by the ASM lane (call retargeting is deferred) and returns
 * empty.
 */
public final class AsmBytecodeEnricher implements JavaSemanticEnricher {

    /**
     * Feature 347: the slot name belongs to the seam that owns the state, not to {@code ParseRunState}
     * in core-api. Core releases whatever was declared transient and never names a key
     * ({@code CoreOwnsNoJavaParseVocabularyTest} pins that boundary).
     */
    private static final String INDEX_SLOT = "java-parse.asm-fact-index";
    /** Feature 315 (FR-007): the per-run latch keeping the jar-lane summary to exactly one emission. */
    private static final String DEPENDENCY_JARS_INFO_SLOT = "java-parse.dependency-jars-autodetected";
    /** Feature 315 (FR-009): the named sample bound. A true total is still reported alongside it. */
    static final int DEPENDENCY_JAR_SAMPLE_BOUND = 20;

    private final BytecodeRootResolver rootResolver;
    private final EnricherContext context;
    private final FactIndex index;

    private AsmBytecodeEnricher(BytecodeRootResolver rootResolver, EnricherContext context, FactIndex index) {
        this.rootResolver = rootResolver;
        this.context = context;
        this.index = index;
    }

    /**
     * Build (or reuse) the run's ASM enricher. The fact index is built once and stored in
     * {@link ParseRunState}; activation diagnostics ({@code asm.enabled}/{@code asm.skipped}) are emitted
     * the first time the index is built.
     */
    public static AsmBytecodeEnricher forRun(EnricherContext context) {
        return forRun(context, new BytecodeRootResolver(), List.of(), List.of());
    }

    /** Test/wiring-friendly factory with explicit roots/jars (P3 passes profile values here). */
    public static AsmBytecodeEnricher forRun(EnricherContext context, BytecodeRootResolver rootResolver,
            List<Path> explicitRoots, List<Path> explicitJars) {
        FactIndex index = context.runState().computeIfAbsentTransient(INDEX_SLOT, FactIndex::release, () ->
                buildIndex(context, rootResolver, explicitRoots, explicitJars));
        return new AsmBytecodeEnricher(rootResolver, context, index);
    }

    /**
     * Feature 241 (T043/FR-011): the settings-driven factory. {@code enrichers.asm = off} fully
     * suppresses bytecode reading even when compiled roots exist — it does NOT build the index and emits
     * {@code java.parse.asm.skipped reason=disabled-by-profile}. {@code on}/{@code auto} build the index
     * (the no-roots case still self-skips). Explicit {@code bytecodeRoots}/{@code dependencyJars} from
     * the profile override auto-discovery (resolved relative to the project root).
     */
    public static AsmBytecodeEnricher forRun(EnricherContext context,
            io.effective.retrieval.javaparse.JavaParseSettings settings) {
        BytecodeRootResolver resolver = new BytecodeRootResolver();
        return forRun(context, settings, resolver, resolver::discoverRoots);
    }

    /**
     * Feature 286 test seam: a package-private overload taking the ROOT DISCOVERY step as an injectable
     * {@link RootDiscoverer}, mirroring feature 260's {@code GlobExpander}/{@code realExpandForTest}
     * pattern. Defaults to {@code resolver::discoverRoots} via the public 2-arg factory; a test can supply
     * a discoverer that yields an out-of-tree candidate to prove the auto-detect lane still routes every
     * candidate through {@code guard.admit(...)} before opening it (N1).
     */
    static AsmBytecodeEnricher forRun(EnricherContext context,
            io.effective.retrieval.javaparse.JavaParseSettings settings, BytecodeRootResolver resolver,
            RootDiscoverer discoverer) {
        if (settings != null
                && settings.asmActivation() == io.effective.retrieval.javaparse.JavaParseSettings
                        .EnricherActivation.OFF) {
            FactIndex index = context.runState().computeIfAbsentTransient(INDEX_SLOT, FactIndex::release, () -> {
                context.emit(new Diagnostic(JavaParseDiagnosticCodes.ASM_SKIPPED, DiagnosticSeverity.INFO,
                        "ASM bytecode enrichment disabled by profile (java-parse.enrichers.asm = off).",
                        List.of(), "retrieval-profile.yml", List.of(),
                        "Set java-parse.enrichers.asm to auto or on to enable bytecode enrichment.",
                        generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                        Map.of("reason", "disabled-by-profile")));
                return FactIndex.empty();
            });
            return new AsmBytecodeEnricher(resolver, context, index);
        }
        // Feature 260 (FR-002/003/003a/006/009): build the shared containment guard from the declared
        // external roots and route BOTH bytecodeRoots and dependencyJars through it BEFORE any expansion /
        // BytecodeRootResolver enumeration. A denied candidate is never opened (I2).
        ExternalRootGuard guard = ExternalRootGuard.create(context.projectRoot(),
                settings == null ? List.of() : settings.externalDependencyRoots(),
                generationId(context), context::emit);
        List<String> declaredRootStrings = settings == null ? List.of() : settings.bytecodeRoots();
        List<String> declaredJarStrings = settings == null ? List.of() : settings.dependencyJars();
        List<Path> declaredRoots = resolvePaths(context.projectRoot(), declaredRootStrings, guard,
                AsmBytecodeEnricher::expandGlob);
        List<Path> declaredJars = resolvePaths(context.projectRoot(), declaredJarStrings, guard,
                AsmBytecodeEnricher::expandGlob);
        // FR-009 summary is fed the OPERATOR-DECLARED lists only, before any auto-detected roots are added,
        // so it is never inflated by compiled-output auto-detection (FR-005/U5).
        emitExternalRootsSummary(context, guard, declaredJars, declaredRoots);

        List<Path> autoDirs = new ArrayList<>();
        List<Path> autoJars = new ArrayList<>();
        // Feature 315 (FR-003), the governing rule, stated once and structurally rather than in prose:
        // EACH DECLARED LIST SUPPRESSES AUTO-DISCOVERY FOR ITS OWN LANE AND NO OTHER. An absent field
        // and an explicit empty list are indistinguishable and both mean "not declared".
        boolean dirLaneOpen = declaredRootStrings.isEmpty();
        boolean jarLaneOpen = declaredJarStrings.isEmpty();
        // Feature 315 (FR-025): ONE walk, at most, however many lanes are open. Before 315 the walk sat
        // inside the dir-lane gate; splitting that into two sibling gates without hoisting would walk
        // the tree twice per run, on a depth-12 `Files.walk` over the whole project.
        List<BytecodeRootResolver.Root> discovered = dirLaneOpen || jarLaneOpen
                ? discoverer.discover(context.projectRoot())
                : List.of();
        // FR-002: an explicit bytecodeRoots (non-empty) suppresses compiled-output auto-detection
        // entirely (opt-in wins) — unchanged from feature 286 FR-001/FR-005.
        if (dirLaneOpen) {
            for (BytecodeRootResolver.Root candidate : discovered) {
                if (candidate.kind() == BytecodeRootResolver.RootKind.JAR) {
                    continue;
                }
                // FR-003: uniform admission through the SAME guard used for the declared lane. A denied
                // candidate is never opened — the guard already emitted external_root_denied.
                if (guard.admit(candidate.path())) {
                    autoDirs.add(candidate.path());
                    context.emit(new Diagnostic(JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED,
                            DiagnosticSeverity.INFO,
                            "Auto-detected compiled-output root: " + candidate.path(),
                            List.of(), "retrieval-profile.yml", List.of(),
                            "Set java-parse.bytecodeRoots to override auto-detection with an explicit list.",
                            generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                            Map.of("path", candidate.path().toString(), "layout", candidate.layout(),
                                    "origin", "auto-detected")));
                }
            }
        }
        // Feature 315 (FR-001) REVERSES a decision feature 286 recorded. 286's comment here read: "the
        // pre-feature in-tree JAR auto-discovery ran only when BOTH bytecodeRoots and dependencyJars
        // were empty; preserve that gate exactly". That cross-lane coupling meant declaring a compiled
        // root — ER's own documented remedy for an out-of-tree build — silently cost the operator every
        // in-tree dependency jar. The gate is now `dependencyJars` alone.
        //
        // 286's U7 boundary itself is PRESERVED, and it is the other half of the old condition: a
        // declared dependencyJars still never has undeclared in-tree jars re-admitted alongside it.
        if (jarLaneOpen) {
            for (BytecodeRootResolver.Root candidate : discovered) {
                if (candidate.kind() != BytecodeRootResolver.RootKind.JAR) {
                    continue;
                }
                if (guard.admit(candidate.path())) {
                    autoJars.add(candidate.path());
                }
            }
            emitDependencyJarsAutodetected(context, autoJars);
        }

        List<Path> mergedRoots = new ArrayList<>(declaredRoots);
        mergedRoots.addAll(autoDirs);
        List<Path> mergedJars = new ArrayList<>(declaredJars);
        mergedJars.addAll(autoJars);
        // Feature 315 (FR-004a): the settings path has now performed ALL of its guarded discovery, so
        // if both lists are empty there is nothing left to find. Short-circuit here, BEFORE delegating,
        // rather than letting `BytecodeRootResolver.resolve` reach its own auto-discovery branch — that
        // branch runs an UNGUARDED `discoverRoots` walk whose output never passes `guard.admit`, so it
        // can only ever re-admit candidates the guard denied or substitute a classpath the operator
        // never declared. Emitting inside this supplier is what keeps the INFO single across two
        // `forRun` calls sharing one ParseRunState.
        //
        // FR-004b: the NO-settings factories are deliberately NOT covered. That fallback is their only
        // discovery mechanism, so suppressing it there would resolve zero roots for every one of their
        // callers — which is why this lives here and not in `buildIndex`.
        if (mergedRoots.isEmpty() && mergedJars.isEmpty()) {
            // FR-006 honesty: distinguish "there was nothing to find" from "you declared entries and
            // NONE of them resolved". The second shape is reachable without any guard denial — a glob
            // like `bytecodeRoots: [build/classes/java/*]` whose parent does not exist expands to
            // nothing and emits nothing — and before this feature it silently fell through to
            // auto-discovery and produced a working classpath. Suppressing that fallback is the point
            // of FR-004a, but reporting it with the unqualified hint "set java-parse.bytecodeRoots" to
            // an operator who DID set it would be the same absent-vs-misconfigured conflation US2
            // exists to close, one lane over.
            boolean declaredButUnresolved = !declaredRootStrings.isEmpty() || !declaredJarStrings.isEmpty();
            FactIndex empty = context.runState().computeIfAbsentTransient(INDEX_SLOT, FactIndex::release, () -> {
                context.emit(noRootsSkip(generationId(context), declaredButUnresolved,
                        declaredRootStrings.size() + declaredJarStrings.size()));
                return FactIndex.empty();
            });
            return new AsmBytecodeEnricher(resolver, context, empty);
        }
        return forRun(context, resolver, List.copyOf(mergedRoots), List.copyOf(mergedJars));
    }

    /**
     * Feature 315 (FR-005): the verbatim {@code asm.skipped reason=no-roots} INFO, extracted so the
     * FR-004a short-circuit and {@link #buildIndex} cannot drift apart. FR-005 requires this diagnostic
     * to stay byte-identical, and two hand-maintained copies is how "verbatim" stops being true.
     */
    private static Diagnostic noRootsSkip(String generationId) {
        return noRootsSkip(generationId, false, 0);
    }

    /**
     * Feature 315 (FR-006): the same verbatim skip, plus the two details that make a MISCONFIGURED run
     * distinguishable from an empty one. Code, severity and message are byte-identical in both cases —
     * FR-005 requires that — and only {@code declaredButUnresolved}/{@code declaredEntries} and the
     * recovery hint differ, because "set java-parse.bytecodeRoots" is unhelpful advice for an operator
     * who already did.
     */
    private static Diagnostic noRootsSkip(String generationId, boolean declaredButUnresolved,
            int declaredEntries) {
        return new Diagnostic(JavaParseDiagnosticCodes.ASM_SKIPPED, DiagnosticSeverity.INFO,
                "ASM bytecode enrichment skipped: no bytecode roots resolved.", List.of(),
                "retrieval-profile.yml", List.of(),
                declaredButUnresolved
                        ? "Every declared java-parse.bytecodeRoots/dependencyJars entry resolved to "
                                + "nothing (missing path, unmatched glob, or denied by "
                                + "externalDependencyRoots); correct or remove them."
                        : "Build the project (compile classes) or set java-parse.bytecodeRoots.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("reason", "no-roots",
                        "declaredButUnresolved", declaredButUnresolved,
                        "declaredEntries", declaredEntries));
    }

    /**
     * Feature 315 (FR-007/FR-008/FR-009): the bounded summary of what the in-tree jar lane admitted.
     *
     * <p>Before 315 this lane was completely silent while the compiled-output DIRECTORY lane emitted
     * {@link JavaParseDiagnosticCodes#COMPILED_ROOT_AUTODETECTED} per root — so an operator whose
     * {@code trace} returned no paths could not tell "no jars exist" from "jars exist but were denied"
     * from "jars were admitted and simply don't carry that class".
     *
     * <p>ONE bounded summary rather than one INFO per jar: this repository alone has 58 in-tree jars,
     * and a per-jar INFO would put 58 entries in a stream an agent reads. The sample is capped at
     * {@link #DEPENDENCY_JAR_SAMPLE_BOUND} and ordered by absolute path — deliberately independent of
     * any convention ordering, so this diagnostic is stable whether or not FR-012 ever ships.
     *
     * <p>Absence stays absence: zero admitted jars emits NOTHING rather than a zero count. It is also
     * emitted only for AUTO-DISCOVERED jars — a declared {@code dependencyJars} describes declaration,
     * not discovery. Emitting inside a {@link ParseRunState} latch keeps it to one per run; the second
     * copy is otherwise invisible only because a sink filter in another module happens to drop it, and
     * that is not a guarantee this module may rely on.
     */
    private static void emitDependencyJarsAutodetected(EnricherContext context, List<Path> autoJars) {
        if (autoJars.isEmpty()) {
            return;
        }
        // A mutable holder installed through the existing `computeIfAbsent` API: `ParseRunState` has no
        // `put`, and adding one would be a core change FR-023 forbids. The first caller flips it and
        // emits; every later caller in the same run sees it already flipped and returns.
        java.util.concurrent.atomic.AtomicBoolean latch = context.runState()
                .computeIfAbsent(DEPENDENCY_JARS_INFO_SLOT,
                        java.util.concurrent.atomic.AtomicBoolean::new);
        if (!latch.compareAndSet(false, true)) {
            return;
        }

        List<String> sorted = autoJars.stream().map(Path::toString).sorted().toList();
        boolean truncated = sorted.size() > DEPENDENCY_JAR_SAMPLE_BOUND;
        List<String> sample = truncated ? sorted.subList(0, DEPENDENCY_JAR_SAMPLE_BOUND) : sorted;
        context.emit(new Diagnostic(JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED,
                DiagnosticSeverity.INFO,
                // "admitted", never "indexed": this count is taken BEFORE the resolver's root cap, so
                // on a corpus above the cap it can exceed the number actually read.
                "Auto-discovered and admitted " + sorted.size() + " in-tree dependency jar(s); see "
                        + JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED + " for any dropped by the root cap.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Set java-parse.dependencyJars to override auto-discovery with an explicit list.",
                generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                Map.of("count", sorted.size(),
                        "conventionCount", ConventionDependencyDirectory.countConventionJars(autoJars),
                        "sample", List.copyOf(sample),
                        "truncated", truncated)));
    }

    /**
     * Feature 260 (FR-009): one bounded INFO summary when {@code externalDependencyRoots} is DECLARED
     * non-empty (even if every root dropped). {@code jarsResolved} counts DISTINCT canonical real paths of
     * ALL admitted ASM-lane candidates under declared roots — across BOTH {@code dependencyJars} and
     * {@code bytecodeRoots} (so a jar admitted via either, or via a {@code bytecodeRoots} glob, is counted
     * once; plan §"Cross-lane counting"). Out-of-tree only — in-tree fast-path entries are not "resolved
     * under a declared root". Absent/{@code []} ⇒ no summary (A8).
     */
    private static void emitExternalRootsSummary(EnricherContext context, ExternalRootGuard guard,
            List<Path> admittedJars, List<Path> admittedRoots) {
        if (!guard.declared()) {
            return;
        }
        java.util.Set<String> distinctUnderRoot = new java.util.LinkedHashSet<>();
        for (Path candidate : concat(admittedJars, admittedRoots)) {
            String canonical = guard.canonicalIfUnderDeclaredRoot(candidate);
            if (canonical != null) {
                distinctUnderRoot.add(canonical);
            }
        }
        context.emit(new Diagnostic(JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY, DiagnosticSeverity.INFO,
                "External dependency roots: " + guard.admittedRootCount() + " admitted, "
                        + guard.droppedRootCount() + " dropped; " + distinctUnderRoot.size()
                        + " jar(s) resolved under them.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Narrow externalDependencyRoots to the smallest reviewed directories.",
                generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                Map.of("rootsAdmitted", guard.admittedRootCount(),
                        "rootsDropped", guard.droppedRootCount(),
                        "jarsResolved", distinctUnderRoot.size())));
    }

    /** Concatenate two path lists for the FR-009 distinct-canonical count (dependencyJars + bytecodeRoots). */
    private static List<Path> concat(List<Path> a, List<Path> b) {
        List<Path> all = new ArrayList<>(a.size() + b.size());
        all.addAll(a);
        all.addAll(b);
        return all;
    }

    /**
     * Resolve profile {@code bytecodeRoots}/{@code dependencyJars} path strings against the project root
     * (absolute strings are kept as-is). An entry whose FINAL segment contains a glob meta-character
     * ({@code *}, {@code ?}, {@code [}) is expanded — non-recursively and deterministically sorted —
     * against its concrete parent directory, e.g. {@code deps/*.jar} → every jar in {@code deps/}, or
     * {@code build/classes/java/*} → every per-source-set output dir. Only the final segment is treated as
     * a glob (a glob in a parent segment leaves the parent non-resolvable, so the entry expands to
     * nothing). A glob that matches no files contributes no paths; the downstream
     * {@code asm.skipped reason=no-roots} diagnostic still fires when every list ends up empty.
     */
    static List<Path> resolvePaths(Path projectRoot, List<String> paths) {
        // Unguarded variant (existing callers / glob baseline tests): no external-root containment, an
        // admit-all guard preserves byte-identical behavior to the pre-260 path-string layer.
        return resolvePaths(projectRoot, paths, null, AsmBytecodeEnricher::expandGlob);
    }

    /**
     * Feature 260 seam for the glob enumeration so enricher-integration tests can prove {@code expandGlob}
     * is NEVER invoked for an out-of-gate glob base (T041b).
     */
    @FunctionalInterface
    interface GlobExpander {
        List<Path> expand(Path globPath, String pattern);
    }

    /**
     * Feature 286 test seam: the compiled-output root DISCOVERY step, mirroring {@link GlobExpander}.
     * Defaults to {@code resolver::discoverRoots}; a test substitutes a discoverer that yields an
     * out-of-tree candidate (N1) — the real in-tree {@code Files.walk} cannot surface one, since it never
     * escapes {@code projectRoot} lexically.
     */
    @FunctionalInterface
    interface RootDiscoverer {
        List<BytecodeRootResolver.Root> discover(Path projectRoot);
    }

    /**
     * Feature 260 (FR-003/003a/006): resolve {@code bytecodeRoots}/{@code dependencyJars} entries with the
     * shared {@link ExternalRootGuard} (when non-{@code null}) gating EVERY candidate. For a glob entry the
     * base directory is gated BEFORE {@code globExpander} runs (FR-003a, no out-of-gate enumeration); each
     * expanded concrete path is then itself admitted. A denied entry contributes nothing and is never
     * opened. A {@code null} guard preserves the pre-260 byte-identical baseline (admit-all).
     */
    static List<Path> resolvePaths(Path projectRoot, List<String> paths, ExternalRootGuard guard,
            GlobExpander globExpander) {
        if (paths == null || paths.isEmpty()) {
            return List.of();
        }
        List<Path> resolved = new ArrayList<>(paths.size());
        for (String raw : paths) {
            Path candidate = Path.of(raw);
            Path absolute = candidate.isAbsolute() || projectRoot == null ? candidate
                    : projectRoot.resolve(candidate);
            Path fileName = absolute.getFileName();
            if (fileName != null && isGlob(fileName.toString())) {
                // FR-003a: gate the glob base BEFORE enumerating it. A denied base skips expandGlob entirely.
                if (guard != null && !guard.admitGlobBase(absolute)) {
                    continue;
                }
                for (Path expanded : globExpander.expand(absolute, fileName.toString())) {
                    if (guard == null || guard.admit(expanded)) {
                        resolved.add(expanded);
                    }
                }
            } else {
                if (guard == null || guard.admit(absolute)) {
                    resolved.add(absolute);
                }
            }
        }
        return List.copyOf(resolved);
    }

    /** Feature 260 test seam: the real glob expansion, for the in-gate positive wiring test (T043b). */
    static List<Path> realExpandForTest(Path globPath, String pattern) {
        return expandGlob(globPath, pattern);
    }

    /** A path segment is a glob when it carries a glob meta-character recognized by {@code newDirectoryStream}. */
    private static boolean isGlob(String segment) {
        return segment.indexOf('*') >= 0 || segment.indexOf('?') >= 0
                || segment.indexOf('[') >= 0 || segment.indexOf('{') >= 0;
    }

    /** Expand a {@code <dir>/<glob>} path against its concrete parent directory (non-recursive, sorted). */
    private static List<Path> expandGlob(Path globPath, String pattern) {
        Path parent = globPath.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            return List.of();
        }
        List<Path> matches = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, pattern)) {
            stream.forEach(matches::add);
        } catch (IOException | RuntimeException ex) {
            // A glob-expansion failure must not break the run: contribute no paths (resilient, like a
            // corrupt root). RuntimeException covers a malformed glob — newDirectoryStream throws an
            // unchecked PatternSyntaxException for an unclosed '[' / '{'. The downstream no-roots /
            // corrupt-bytecode diagnostics cover the empty case.
            return List.of();
        }
        matches.sort(Comparator.comparing(Path::toString));
        return List.copyOf(matches);
    }

    private static FactIndex buildIndex(EnricherContext context, BytecodeRootResolver rootResolver,
            List<Path> explicitRoots, List<Path> explicitJars) {
        String generationId = generationId(context);
        Consumer<Diagnostic> sink = context::emit;
        try {
            List<BytecodeRootResolver.Root> roots = rootResolver.resolve(context.projectRoot(),
                    explicitRoots, explicitJars, generationId, sink);
            if (roots.isEmpty()) {
                // Feature 315: shared with the FR-004a short-circuit so the two cannot drift.
                sink.accept(noRootsSkip(generationId));
                return FactIndex.empty();
            }
            Map<String, TypeFacts> facts = new LinkedHashMap<>();
            Map<String, JarClassRef> jarClasses = new LinkedHashMap<>();
            Map<String, Path> diskClasses = new LinkedHashMap<>();
            Map<String, Path> compiledClasses = new LinkedHashMap<>();
            List<String> rootLabels = new ArrayList<>();
            for (BytecodeRootResolver.Root root : roots) {
                rootLabels.add(root.path().toString());
                indexRoot(root, context, facts, jarClasses, diskClasses, compiledClasses, generationId, sink);
            }
            sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_ENABLED, DiagnosticSeverity.INFO,
                    "ASM bytecode enrichment active over " + roots.size() + " root(s).", List.of(),
                    "retrieval-profile.yml", List.of(),
                    "Bytecode-derived supertype/interface/annotation facts enrich class artifacts.",
                    generationId, JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("roots", rootLabels, "rootCount", roots.size())));
            return new FactIndex(facts, BytecodeCallIndex.empty(), jarClasses, diskClasses, compiledClasses);
        } catch (RuntimeException ex) {
            // Total index-build failure disables the enricher (empty index) — never fail the run.
            sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_SKIPPED, DiagnosticSeverity.INFO,
                    "ASM bytecode enrichment disabled after an index-build failure.", List.of(),
                    "retrieval-profile.yml", List.of(),
                    "Inspect the bytecode roots; the run proceeds without ASM enrichment.",
                    generationId, JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("reason", "index-build-failure",
                            "exception", ex.getClass().getName(),
                            "message", ex.getMessage() == null ? "" : ex.getMessage())));
            return FactIndex.empty();
        }
    }

    private static void indexRoot(BytecodeRootResolver.Root root, EnricherContext context,
            Map<String, TypeFacts> facts, Map<String, JarClassRef> jarClasses, Map<String, Path> diskClasses,
            Map<String, Path> compiledClasses, String generationId, Consumer<Diagnostic> sink) {
        if (root.kind() == BytecodeRootResolver.RootKind.JAR) {
            catalogJar(root.path(), facts, jarClasses, diskClasses, generationId, sink);
        } else if (root.kind() == BytecodeRootResolver.RootKind.EXPLODED_ARCHIVE) {
            catalogExplodedDir(root.path(), facts, jarClasses, diskClasses, generationId, sink);
        } else {
            indexDir(root.path(), facts, compiledClasses, generationId, sink);
        }
    }

    /**
     * Compiled directories keep TypeFacts (SKIP_CODE) in memory and leave method bodies on the
     * {@code .class} file. {@link FactIndex#callIndexFor} loads one owner's invokes on first query
     * and retains an LRU of those per-class indexes.
     */
    private static void indexDir(Path dir, Map<String, TypeFacts> facts,
            Map<String, Path> compiledClasses, String generationId, Consumer<Diagnostic> sink) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            List<Path> classFiles = stream
                    .filter(p -> p.toString().endsWith(".class"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            for (Path classFile : classFiles) {
                byte[] bytes;
                try {
                    bytes = Files.readAllBytes(classFile);
                } catch (IOException ex) {
                    emitCorrupt(sink, generationId, classFile.toString(), ex);
                    continue;
                }
                Path source = companionSource(classFile);
                boolean stale = isStale(classFile, source);
                String sourcePath = source != null && Files.exists(source) ? source.toString() : "";
                // Feature 347: this used to copy the ENTIRE key set per class file and then rescan it,
                // to discover the at-most-one entry readClass had just added — quadratic in time and
                // garbage on a 30k-class compiled tree, inside the one feature whose purpose is
                // bounding index-time heap. readClass now reports what it added. It still receives the
                // ACCUMULATED map, because its own precedence/collision check keys on it: handing it a
                // fresh map made every compiled-dir collision invisible, which the contract suite
                // caught immediately.
                String addedFqn = readClass(bytes, classFile.toString(), sourcePath, stale, facts,
                        new BytecodeCallIndex.Builder(), generationId, sink, true);
                if (addedFqn != null) {
                    compiledClasses.putIfAbsent(BytecodeNames.canonicalFqn(addedFqn), classFile);
                }
            }
        } catch (IOException ex) {
            emitCorrupt(sink, generationId, dir.toString(), ex);
        }
    }

    /**
     * Jars stay on disk: record {@code FQN → jar entry} from zip names only. TypeFacts load on the
     * first {@link #resolveType} of that FQN. Compiled directories populate TypeFacts with
     * {@code SKIP_CODE} and load call bodies per owner on query.
     */
    private static void catalogJar(Path jar, Map<String, TypeFacts> facts, Map<String, JarClassRef> jarClasses,
            Map<String, Path> diskClasses, String generationId, Consumer<Diagnostic> sink) {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            List<String> names = jarFile.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class"))
                    .sorted()
                    .toList();
            emitMultiReleaseSkip(sink, generationId, jar.toString(), names.stream());
            for (String name : names) {
                String fqn = classEntryToFqn(name);
                if (fqn == null) {
                    continue;
                }
                // Feature 347: the catalog made `facts` empty for jar-only runs, so the collision
                // check below — which keys on `facts` — stopped seeing jar-vs-jar duplicates. It went
                // from 10 diagnostics to 0 on camel. The catalog's own maps are the collision record
                // now, and they are consulted BEFORE the short-circuit that skips an already-known
                // class rather than after it.
                boolean alreadyCatalogued = jarClasses.containsKey(fqn) || diskClasses.containsKey(fqn);
                if (alreadyCatalogued || facts.containsKey(fqn)) {
                    String bytecodePath = jar + "!" + name;
                    sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_ROOT_COLLISION,
                            DiagnosticSeverity.INFO,
                            "Class " + fqn + " found in multiple bytecode roots; keeping the "
                                    + "higher-precedence one.", List.of(), bytecodePath, List.of(),
                            "Ensure a single authoritative compiled output for the class.",
                            generationId, JavaParseDiagnosticCodes.PRODUCER,
                            Map.of("fqn", fqn,
                                    "chosen", chosenBytecodePath(facts, jarClasses, diskClasses, fqn),
                                    "precedence", "compiled-dir>exploded-archive>jar")));
                    continue;
                }
                jarClasses.put(fqn, new JarClassRef(jar, name));
            }
        } catch (IOException ex) {
            emitCorrupt(sink, generationId, jar.toString(), ex);
        }
    }

    /**
     * Exploded {@code WEB-INF/classes} trees are catalogued by {@code .class} path (disk is the class
     * file). Call-index bodies are not retained; TypeFacts load on resolve.
     */
    private static void catalogExplodedDir(Path dir, Map<String, TypeFacts> facts,
            Map<String, JarClassRef> jarClasses, Map<String, Path> diskClasses, String generationId,
            Consumer<Diagnostic> sink) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            List<Path> classFiles = stream
                    .filter(path -> path.toString().endsWith(".class"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            emitMultiReleaseSkip(sink, generationId, dir.toString(), classFiles.stream()
                    .map(path -> dir.relativize(path).toString().replace('\\', '/')));
            for (Path classFile : classFiles) {
                String relative = dir.relativize(classFile).toString().replace('\\', '/');
                String fqn = classEntryToFqn(relative);
                if (fqn == null || jarClasses.containsKey(fqn) || diskClasses.containsKey(fqn)) {
                    continue;
                }
                if (facts.containsKey(fqn)) {
                    sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_ROOT_COLLISION,
                            DiagnosticSeverity.INFO,
                            "Class " + fqn + " found in multiple bytecode roots; keeping the "
                                    + "higher-precedence one.", List.of(), classFile.toString(), List.of(),
                            "Ensure a single authoritative compiled output for the class.",
                            generationId, JavaParseDiagnosticCodes.PRODUCER,
                            Map.of("fqn", fqn,
                                    "chosen", chosenBytecodePath(facts, jarClasses, diskClasses, fqn),
                                    "precedence", "compiled-dir>exploded-archive>jar")));
                    continue;
                }
                diskClasses.put(fqn, classFile);
            }
        } catch (IOException ex) {
            emitCorrupt(sink, generationId, dir.toString(), ex);
        }
    }

    /**
     * Nested class roots inside a packaged archive. A Spring Boot fat jar keeps application classes
     * under {@code BOOT-INF/classes/} and a WAR under {@code WEB-INF/classes/}; mapping the raw entry
     * name would catalogue {@code BOOT-INF.classes.com.foo.Bar}, which matches no project FQN and
     * enriches nothing. The eager reader never had this problem because it took the FQN from the
     * class bytes; the catalog reads names only, so it has to strip the prefix itself.
     */
    private static final List<String> ARCHIVE_CLASS_PREFIXES =
            List.of("BOOT-INF/classes/", "WEB-INF/classes/");

    /**
     * Feature 347 round-4 I-1. {@link #classEntryToFqn} drops every {@code META-INF/} entry, so the
     * versioned classes of a multi-release jar are not catalogued — where the pre-347 eager index
     * read them, giving a versioned variant the chance to supply the enriched supertype and to
     * report an {@code asm.root-collision} against its own base class. Skipping them is the answer a
     * source-level graph wants, but it is still a DIFFERENCE from the implementation this feature
     * claims parity with, so it is published once per root with a count rather than left to be
     * discovered from a diff. No multi-release jar exists in any of the eight local corpora, which
     * is exactly why no measurement here could have surfaced it.
     */
    private static void emitMultiReleaseSkip(Consumer<Diagnostic> sink, String generationId,
            String rootLabel, Stream<String> entryNames) {
        long versioned = entryNames.filter(name -> name.startsWith(MULTI_RELEASE_PREFIX)).count();
        if (versioned == 0) {
            return;
        }
        sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_MULTI_RELEASE_SKIPPED,
                DiagnosticSeverity.INFO,
                "Skipped " + versioned + " versioned class entr" + (versioned == 1 ? "y" : "ies")
                        + " under " + MULTI_RELEASE_PREFIX + "; bytecode facts come from the base "
                        + "classes only.", List.of(), rootLabel, List.of(),
                "If a versioned variant declares different supertypes or members, the graph "
                        + "reflects the base class, not that variant.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("root", rootLabel, "skippedEntries", String.valueOf(versioned))));
    }

    private static final String MULTI_RELEASE_PREFIX = "META-INF/versions/";

    private static String classEntryToFqn(String entryName) {
        if (entryName.startsWith("META-INF/") || entryName.contains("module-info.class")) {
            return null;
        }
        String path = entryName.substring(0, entryName.length() - ".class".length());
        for (String prefix : ARCHIVE_CLASS_PREFIXES) {
            if (path.startsWith(prefix)) {
                path = path.substring(prefix.length());
                break;
            }
        }
        if (path.endsWith("package-info")) {
            return null;
        }
        return path.replace('/', '.');
    }

    /**
     * @return the FQN this call added to {@code facts}, or {@code null} when it added nothing (an
     *     unreadable class, or a collision this method reported). Feature 347: returning it lets the
     *     directory walk record the compiled-class mapping without copying and rescanning the whole
     *     key set per class file, which was quadratic on a large compiled tree.
     */
    private static String readClass(byte[] bytes, String bytecodePath, String sourcePath, boolean stale,
            Map<String, TypeFacts> facts, BytecodeCallIndex.Builder callBuilder, String generationId,
            Consumer<Diagnostic> sink, boolean skipMethodBodies) {
        try {
            ClassFactCollector collector = new ClassFactCollector(callBuilder, bytecodePath, stale);
            // Feature 242 (D6/D7): read method bodies (DROP SKIP_CODE) in the SAME pass to collect invoke
            // instructions for the call index — but only for exploded/dir roots. Jar roots keep SKIP_CODE
            // so TypeFacts still populate without retaining every library invoke+line map.
            // Feature 302 (FR-001): DROP SKIP_DEBUG too — the LineNumberTable is the whole point of this
            // lane's disambiguation, and discarding it is why call sites could only be keyed by name#arity.
            // SKIP_FRAMES STAYS: stack-map frames cost memory and buy nothing here.
            int flags = ClassReader.SKIP_FRAMES;
            if (skipMethodBodies) {
                flags |= ClassReader.SKIP_CODE;
            }
            new ClassReader(bytes).accept(collector, flags);
            if (collector.fqn == null) {
                return null;
            }
            TypeFacts typeFacts = new TypeFacts(collector.fqn, Optional.ofNullable(collector.superType),
                    collector.interfaces, collector.annotations,
                    EnricherProvenance.bytecode(bytecodePath, stale), Confidence.INFERRED);
            // Precedence: roots are processed highest-first, so the first fact for an FQN wins (FR-018).
            if (facts.containsKey(collector.fqn)) {
                sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_ROOT_COLLISION, DiagnosticSeverity.INFO,
                        "Class " + collector.fqn + " found in multiple bytecode roots; keeping the "
                                + "higher-precedence one.", List.of(), bytecodePath, List.of(),
                        "Ensure a single authoritative compiled output for the class.",
                        generationId, JavaParseDiagnosticCodes.PRODUCER,
                        Map.of("fqn", collector.fqn,
                                // Safe here: this branch is entered only when facts already holds the FQN.
                                "chosen", facts.get(collector.fqn).provenance().bytecodePath().orElse(""),
                                "precedence", "compiled-dir>exploded-archive>jar")));
                return null;
            }
            facts.put(collector.fqn, typeFacts);
            if (stale) {
                sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_STALE, DiagnosticSeverity.WARN,
                        "Source for " + collector.fqn + " is newer than its compiled class; bytecode "
                                + "facts may be stale.", List.of(), bytecodePath, List.of(),
                        "Rebuild compiled classes to refresh bytecode-derived facts.",
                        generationId, JavaParseDiagnosticCodes.PRODUCER,
                        Map.of("fqn", collector.fqn, "sourcePath", sourcePath, "bytecodePath", bytecodePath)));
            }
            return collector.fqn;
        } catch (RuntimeException ex) {
            // A corrupt/truncated .class throws inside ASM: skip it with a diagnostic.
            emitCorrupt(sink, generationId, bytecodePath, ex);
        }
        return null;
    }

    private static void emitCorrupt(Consumer<Diagnostic> sink, String generationId, String path, Exception ex) {
        sink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_SKIPPED, DiagnosticSeverity.INFO,
                "Skipped unreadable bytecode: " + path, List.of(), path, List.of(),
                "Rebuild the class or remove the corrupt artifact; the run proceeds.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("reason", "corrupt-bytecode", "path", path,
                        "exception", ex.getClass().getName())));
    }

    /**
     * The companion {@code .java} source-of-record for a {@code .class}, by the bounded convention used by
     * discovery + tests: a {@code .java} sitting next to the {@code .class} (same stem, nested-class
     * suffix stripped: {@code Outer$Inner.class -> Outer.java}). Keeps the staleness check O(1) and avoids
     * an unbounded project scan. Returns {@code null} when the class file name is malformed.
     */
    private static Path companionSource(Path classFile) {
        String name = classFile.getFileName().toString();
        if (!name.endsWith(".class")) {
            return null;
        }
        String stem = name.substring(0, name.length() - ".class".length());
        int dollar = stem.indexOf('$');
        String sourceStem = dollar >= 0 ? stem.substring(0, dollar) : stem;
        return classFile.resolveSibling(sourceStem + ".java");
    }

    /**
     * A {@code .class} is stale (FR-008) when its {@code source} companion exists and is newer. Absent a
     * companion source, not stale.
     */
    private static boolean isStale(Path classFile, Path source) {
        if (source == null) {
            return false;
        }
        try {
            if (Files.exists(source)) {
                return Files.getLastModifiedTime(source).toMillis()
                        > Files.getLastModifiedTime(classFile).toMillis();
            }
        } catch (IOException ex) {
            return false;
        }
        return false;
    }

    private static String generationId(EnricherContext context) {
        if (context.profile() != null && context.profile().profileHash() != null
                && !context.profile().profileHash().isBlank()) {
            return context.profile().profileHash();
        }
        return "artifacts-1";
    }

    @Override
    public EnricherId id() {
        return EnricherId.ASM_BYTECODE;
    }

    @Override
    public boolean isAvailable(EnricherContext ignored) {
        return !index.facts.isEmpty() || !index.jarClasses.isEmpty() || !index.diskClasses.isEmpty();
    }

    @Override
    public Optional<TypeFacts> resolveType(TypeQuery query) {
        return index.type(query.fqn());
    }

    @Override
    public Optional<MethodFacts> resolveCall(CallQuery query) {
        // The 241 callee-keyed resolveCall remains deferred; 242 uses the caller-scoped resolveCallSite.
        return Optional.empty();
    }

    /**
     * Feature 242 (FR-002/FR-006/FR-009/FR-020, D4): the compiler-resolved target for ONE call site, read
     * from the caller method's bytecode invokes. Returns the unique target's owner (static receiver type
     * for virtual/interface invokes; the declaring class for special/static) + JVM descriptor at
     * {@code INFERRED} confidence with bytecode provenance. Empty when: no fresh bytecode for the caller
     * (absent/synthetic/not indexed), the caller's class is stale (FR-009 — source wins), or the
     * {@code (calleeName, calleeArity)} bucket is empty or AMBIGUOUS (>1 distinct target, FR-020). The
     * declaring-type walk for inherited virtual calls is performed by the plugin (it owns the method
     * index); this method surfaces the bytecode-ground-truth owner + descriptor.
     */
    @Override
    public Optional<CallTargetFacts> resolveCallSite(CallSiteQuery query) {
        String callerKey = BytecodeCallIndex.callerKey(query.callerOwnerFqn(), query.callerName(),
                query.callerArity());
        Optional<BytecodeCallIndex.Bucket> maybe = index.callIndexFor(query.callerOwnerFqn())
                .bucket(callerKey, query.calleeName(), query.calleeArity());
        if (maybe.isEmpty()) {
            return Optional.empty();
        }
        BytecodeCallIndex.Bucket bucket = maybe.get();
        if (bucket.stale()) {
            // FR-009: source wins over stale bytecode — skip and report.
            context.diagnosticSink().accept(new Diagnostic(JavaParseDiagnosticCodes.CALL_BYTECODE_SKIPPED,
                    DiagnosticSeverity.INFO, "Bytecode call resolution skipped for stale caller "
                            + query.callerOwnerFqn() + "#" + query.callerName(), List.of(),
                    bucket.bytecodePath(), List.of(), "Rebuild compiled classes to refresh call resolution.",
                    generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("caller", callerKey, "callee", query.calleeName() + "/" + query.calleeArity())));
            return Optional.empty();
        }
        // Feature 302 (FR-005, step 3 of the data-model state machine): AFTER the no-bucket and stale
        // checks, BEFORE the whole-bucket gate. A valid range whose contained invokes name exactly ONE
        // distinct target resolves it. Every other outcome falls through to the unchanged path below
        // (FR-005a) — supplying a range can never resolve LESS than omitting one.
        Optional<BytecodeCallIndex.Bucket> ranged = rangedBucket(query, callerKey);
        if (ranged.isPresent() && ranged.get().targets().size() == 1) {
            BytecodeCallIndex.ResolvedTarget lineTarget = ranged.get().targets().iterator().next();
            return Optional.of(new CallTargetFacts(lineTarget.ownerFqn(), lineTarget.descriptor(),
                    EnricherProvenance.bytecode(ranged.get().bytecodePath(), false), Confidence.INFERRED));
        }
        if (bucket.targets().size() > 1) {
            // FR-020: one caller method invokes >1 distinct same-name/arity target → ambiguous, no retarget.
            context.diagnosticSink().accept(new Diagnostic(JavaParseDiagnosticCodes.CALL_AMBIGUOUS,
                    DiagnosticSeverity.INFO, "Ambiguous bytecode call bucket for " + query.callerOwnerFqn()
                            + "#" + query.callerName() + " calling " + query.calleeName(), List.of(),
                    bucket.bytecodePath(), List.of(), "Multiple same-arity overloads invoked; heuristic edge kept.",
                    generationId(context), JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("caller", callerKey, "callee", query.calleeName() + "/" + query.calleeArity(),
                            "distinctTargets", bucket.targets().size(),
                            // Feature 302 (FR-010): why the line did NOT decide — makes a withheld
                            // resolution attributable instead of silent.
                            JavaParseDiagnosticCodes.LINE_ANCHORING, lineAnchoring(query, callerKey, ranged))));
            return Optional.empty();
        }
        BytecodeCallIndex.ResolvedTarget target = bucket.targets().iterator().next();
        return Optional.of(new CallTargetFacts(target.ownerFqn(), target.descriptor(),
                EnricherProvenance.bytecode(bucket.bytecodePath(), false), Confidence.INFERRED));
    }

    /** The range-restricted bucket for a query, or empty when the query carries no usable position. */
    private Optional<BytecodeCallIndex.Bucket> rangedBucket(CallSiteQuery query, String callerKey) {
        if (!query.hasValidRange()) {
            return Optional.empty();
        }
        return index.callIndexFor(query.callerOwnerFqn())
                .bucketInRange(callerKey, query.calleeName(), query.calleeArity(),
                        query.range().beginLine(), query.range().endLine());
    }

    /**
     * Feature 302 (FR-010): the exhaustive reason a line did not decide an ambiguous bucket. Exactly one
     * of four stable tokens, so the residual ambiguity is attributable and exactly assertable.
     */
    private String lineAnchoring(CallSiteQuery query, String callerKey,
            Optional<BytecodeCallIndex.Bucket> ranged) {
        if (!query.hasValidRange()) {
            return JavaParseDiagnosticCodes.LINE_ANCHORING_NO_QUERY_POSITION;
        }
        if (index.callIndexFor(query.callerOwnerFqn())
                .linesFor(callerKey, query.calleeName(), query.calleeArity()).isEmpty()) {
            return JavaParseDiagnosticCodes.LINE_ANCHORING_UNAVAILABLE;
        }
        if (ranged.isEmpty()) {
            return JavaParseDiagnosticCodes.LINE_ANCHORING_NO_INVOKE_IN_RANGE;
        }
        return JavaParseDiagnosticCodes.LINE_ANCHORING_NOT_UNIQUE;
    }

    /**
     * Feature 302 (FR-007): the compiler-attributed lines of a caller's invokes of the given signature,
     * ascending and distinct. Non-emitting; excludes {@code invokedynamic} and {@code lambda$}-body
     * attributions by construction (FR-009).
     */
    @Override
    public List<Integer> callSiteLines(CallerQuery query, String calleeName, int calleeArity) {
        String callerKey = BytecodeCallIndex.callerKey(query.callerOwnerFqn(), query.callerName(),
                query.callerArity());
        return index.callIndexFor(query.callerOwnerFqn()).linesFor(callerKey, calleeName, calleeArity);
    }

    /**
     * Feature 244 (FR-001/FR-002): enumerate the caller's distinct callee signatures from the per-run
     * bytecode call index, deterministically ordered. The broad-mint pass re-queries each via
     * {@link #resolveCallSite} so the single-target / ambiguity / staleness gate is applied uniformly.
     */
    @Override
    public List<CalleeSignature> callsFrom(CallerQuery query) {
        String callerKey = BytecodeCallIndex.callerKey(query.callerOwnerFqn(), query.callerName(),
                query.callerArity());
        List<BytecodeCallIndex.CalleeRef> refs = index.callIndexFor(query.callerOwnerFqn()).callsFrom(callerKey);
        if (refs.isEmpty()) {
            return List.of();
        }
        List<CalleeSignature> signatures = new java.util.ArrayList<>(refs.size());
        for (BytecodeCallIndex.CalleeRef ref : refs) {
            signatures.add(new CalleeSignature(ref.name(), ref.arity()));
        }
        return List.copyOf(signatures);
    }

    /**
     * Feature 245 (FR-005): enumerate the caller's decoded method-reference targets from the per-run index,
     * deterministically ordered. Each is a single unambiguous compiler-resolved target, so the plugin resolves
     * it directly to a project artifact (no {@link #resolveCallSite} bucket gate).
     */
    @Override
    public List<MethodReferenceFacts> methodReferencesFrom(CallerQuery query) {
        String callerKey = BytecodeCallIndex.callerKey(query.callerOwnerFqn(), query.callerName(),
                query.callerArity());
        List<BytecodeCallIndex.MethodRefTarget> refs =
                index.callIndexFor(query.callerOwnerFqn()).methodReferencesFrom(callerKey);
        if (refs.isEmpty()) {
            return List.of();
        }
        List<MethodReferenceFacts> facts = new java.util.ArrayList<>(refs.size());
        for (BytecodeCallIndex.MethodRefTarget ref : refs) {
            facts.add(new MethodReferenceFacts(ref.name(), ref.arity(), ref.ownerFqn(), ref.descriptor()));
        }
        return List.copyOf(facts);
    }

    /**
     * Feature 246 (FR-003): enumerate the union of lambda-body invokes for an enclosing member from the
     * per-run index, deterministically ordered. Keyed by {@code (ownerFqn, name)} — the query's arity is
     * ignored (the lambda map is name-keyed; overloads over-union, disambiguated by the plugin's AST gate).
     * Each invoke names a single compiler-resolved target, resolved directly via {@code declaringMethod}.
     */
    @Override
    public List<LambdaCallFacts> lambdaCallsFrom(CallerQuery query) {
        String enclosingKey = BytecodeCallIndex.lambdaEnclosingKey(query.callerOwnerFqn(), query.callerName());
        List<BytecodeCallIndex.LambdaCallTarget> targets =
                index.callIndexFor(query.callerOwnerFqn()).lambdaCallsFrom(enclosingKey);
        if (targets.isEmpty()) {
            return List.of();
        }
        List<LambdaCallFacts> facts = new java.util.ArrayList<>(targets.size());
        for (BytecodeCallIndex.LambdaCallTarget target : targets) {
            facts.add(new LambdaCallFacts(target.name(), target.arity(), target.ownerFqn(),
                    target.descriptor()));
        }
        return List.copyOf(facts);
    }

    private record JarClassRef(Path jar, String entryName) {
    }

    /**
     * Directory TypeFacts are eager (SKIP_CODE). Jar/exploded classes are a name catalog; TypeFacts
     * load on first resolve. Compiled-dir call bodies load per owner FQN into an LRU of 64 indexes
     * (the {@code .class} file is the disk store).
     */
    private static final class FactIndex {
        private static final int OWNER_CALL_INDEX_CAP = 64;

        /**
         * Bound on lazily loaded type facts (FR-028). Larger than the call-index cap because
         * {@code TypeFacts} are small records while a call index holds every call site in a class,
         * and type facts are queried far more widely (every supertype resolution).
         */
        private static final int LOADED_TYPE_FACTS_CAP = 512;

        // Feature 347 (FR-016): the four catalog maps are immutable copies and the call index is an
        // immutable value, so releasing them means REPLACING them with empty ones, not clearing them
        // in place — clear() on a Map.copyOf throws, which is how the first attempt at this crashed
        // every index. They are not final for exactly that reason.
        private Map<String, TypeFacts> facts;
        private Map<String, JarClassRef> jarClasses;
        private Map<String, Path> diskClasses;
        private Map<String, Path> compiledClasses;
        // Feature 347 round-4 C-1: `jarClasses`/`diskClasses` are keyed by the BYTECODE name, which
        // keeps `$` for nested types (`com.ex.Outer$Inner`), and `type()` is queried in that same
        // form — that keying is master behaviour and must not change. But `callIndexFor` is queried
        // with the SOURCE form (`JavaCallLinkExtractor.qualifiedTypeName` joins nested declarations
        // with `.`), which is why it canonicalizes first and why `compiledClasses` is stored
        // canonically. Without a canonical view of the other two lanes, every nested-class caller in
        // a jar or exploded-archive root missed both maps and silently lost ASM call retargeting.
        // Sparse on purpose: only names that actually contain `$` get an alias, so the added
        // footprint is proportional to nested classes, not to the whole catalog.
        private Map<String, JarClassRef> jarNestedAliases;
        private Map<String, Path> diskNestedAliases;
        private final Map<String, TypeFacts> loadedJarFacts;
        private BytecodeCallIndex callIndex;
        private final Map<String, BytecodeCallIndex> ownerCallIndexes;

        /**
         * Feature 347 (FR-016): empties every map this index holds. Unbinding the run-state slot is
         * not enough — the enricher instance still has a field pointing here, so without this the
         * catalog and everything lazily loaded into it survives the copy phase this release exists
         * to shrink.
         */
        void release() {
            // Replace the immutable catalogs and drain the mutable caches. A post-release read then
            // sees an EMPTY index rather than throwing: nothing should query the enricher after link
            // extraction, and if something does, "no bytecode facts" is the honest answer and the one
            // this enricher already gives for an absent root.
            facts = Map.of();
            jarClasses = Map.of();
            diskClasses = Map.of();
            compiledClasses = Map.of();
            jarNestedAliases = Map.of();
            diskNestedAliases = Map.of();
            callIndex = BytecodeCallIndex.empty();
            loadedJarFacts.clear();
            ownerCallIndexes.clear();
        }

        private FactIndex(Map<String, TypeFacts> facts, BytecodeCallIndex callIndex,
                Map<String, JarClassRef> jarClasses, Map<String, Path> diskClasses,
                Map<String, Path> compiledClasses) {
            this.facts = Map.copyOf(facts);
            this.callIndex = callIndex;
            this.jarClasses = Map.copyOf(jarClasses);
            this.diskClasses = Map.copyOf(diskClasses);
            this.compiledClasses = Map.copyOf(compiledClasses);
            this.jarNestedAliases = nestedAliases(jarClasses);
            this.diskNestedAliases = nestedAliases(diskClasses);
            // FR-028: a BOUNDED working set. Lazily loaded type facts were an unbounded map, so on a
            // dependency-heavy project the "disk is the store" catalog quietly became a second
            // in-heap index — the shape this feature exists to remove.
            this.loadedJarFacts = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TypeFacts> eldest) {
                    return size() > LOADED_TYPE_FACTS_CAP;
                }
            };
            this.ownerCallIndexes = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, BytecodeCallIndex> eldest) {
                    return size() > OWNER_CALL_INDEX_CAP;
                }
            };
        }

        /**
         * Canonical-form aliases for the nested-class entries of a bytecode-keyed catalog. First
         * writer wins, matching the {@code putIfAbsent} rule the compiled-directory lane already
         * uses, so a root holding both {@code Outer$Inner} and a genuine top-level {@code
         * Outer.Inner} keeps the first deterministically rather than flipping on map order.
         */
        private static <V> Map<String, V> nestedAliases(Map<String, V> catalog) {
            Map<String, V> aliases = null;
            for (Map.Entry<String, V> entry : catalog.entrySet()) {
                if (entry.getKey().indexOf('$') < 0) {
                    continue;
                }
                if (aliases == null) {
                    aliases = new LinkedHashMap<>();
                }
                aliases.putIfAbsent(BytecodeNames.canonicalFqn(entry.getKey()), entry.getValue());
            }
            return aliases == null ? Map.of() : Map.copyOf(aliases);
        }

        static FactIndex empty() {
            return new FactIndex(Map.of(), BytecodeCallIndex.empty(), Map.of(), Map.of(), Map.of());
        }

        /**
         * The owner's call index, loaded on first query from whichever root holds its bytecode.
         *
         * <p><b>Feature 347, corrected after the third final review.</b> Before this feature, a JAR
         * root went through {@code indexJar} and an exploded {@code WEB-INF/classes} root through
         * {@code indexDir}, and BOTH fed the shared call index eagerly. Making them name catalogs
         * dropped their method bodies entirely, and this method consulted {@code compiledClasses}
         * only — so every owner hosted in a jar or an exploded archive returned an EMPTY call index
         * forever. That silently switched off ASM call retargeting and minting (features 242/243/244/
         * 246/302) for those lanes, with no diagnostic, and FR-028's "facts identical to the eager
         * implementation for every query" was false for them. Neither local corpus has a `.class`
         * file, so no measurement here could have shown it.
         *
         * <p>The fix keeps the heap win — bodies still live on disk, not in the index — and restores
         * the facts by loading them per owner from the jar entry or the class file, bounded by the
         * same LRU the compiled lane uses.
         */
        BytecodeCallIndex callIndexFor(String ownerFqn) {
            String fqn = BytecodeNames.canonicalFqn(ownerFqn);
            BytecodeCallIndex cached = ownerCallIndexes.get(fqn);
            if (cached != null) {
                return cached;
            }
            Path classFile = compiledClasses.get(fqn);
            if (classFile != null) {
                BytecodeCallIndex loaded = loadCompiledCallIndex(classFile);
                ownerCallIndexes.put(fqn, loaded);
                return loaded;
            }
            Path diskFile = diskClasses.get(fqn);
            if (diskFile == null) {
                diskFile = diskNestedAliases.get(fqn);
            }
            if (diskFile != null) {
                BytecodeCallIndex loaded = loadCompiledCallIndex(diskFile);
                ownerCallIndexes.put(fqn, loaded);
                return loaded;
            }
            JarClassRef jarRef = jarClasses.get(fqn);
            if (jarRef == null) {
                jarRef = jarNestedAliases.get(fqn);
            }
            if (jarRef != null) {
                BytecodeCallIndex loaded = loadJarCallIndex(jarRef);
                ownerCallIndexes.put(fqn, loaded);
                return loaded;
            }
            return callIndex;
        }

        Optional<TypeFacts> type(String fqn) {
            TypeFacts directory = facts.get(fqn);
            if (directory != null) {
                return Optional.of(directory);
            }
            TypeFacts cached = loadedJarFacts.get(fqn);
            if (cached != null) {
                return Optional.of(cached);
            }
            JarClassRef jarRef = jarClasses.get(fqn);
            if (jarRef != null) {
                TypeFacts loaded = loadJarTypeFacts(jarRef);
                if (loaded != null) {
                    loadedJarFacts.put(fqn, loaded);
                    return Optional.of(loaded);
                }
                return Optional.empty();
            }
            Path classFile = diskClasses.get(fqn);
            if (classFile == null) {
                return Optional.empty();
            }
            TypeFacts loaded = loadDiskTypeFacts(classFile, fqn);
            if (loaded == null) {
                return Optional.empty();
            }
            loadedJarFacts.put(fqn, loaded);
            return Optional.of(loaded);
        }
    }

    /**
     * Path of the class that WON a bytecode-root collision, from whichever record actually holds it:
     * eagerly loaded facts for a compiled-dir root, otherwise the catalog entry for a jar or exploded
     * root. Reading {@code facts} unconditionally NPEs on a jar-vs-jar collision, where nothing was
     * ever loaded eagerly — precisely the case feature 347 widened this diagnostic to cover.
     */
    /**
     * Diagnostic sink for the LAZY load paths.
     *
     * <p>The eager walk reports a corrupt or truncated class through the run's real sink. The lazy
     * loaders run long after that sink's owner has finished, so they cannot reach it — the previous
     * code passed a no-op lambda, which meant a corrupt jar entry discovered on first resolve
     * produced silence and an empty type. Routing them to the JDK logger keeps the operator-visible
     * trail without inventing a diagnostic channel that outlives the extraction context; the
     * enrichment itself remains optional and fail-closed either way.
     */
    private static final java.util.function.Consumer<Diagnostic> LAZY_LOAD_SINK = diagnostic ->
            java.util.logging.Logger.getLogger(AsmBytecodeEnricher.class.getName())
                    .fine(() -> "lazy bytecode load: " + diagnostic.code() + " " + diagnostic.message());

    private static String chosenBytecodePath(Map<String, TypeFacts> facts,
            Map<String, JarClassRef> jarClasses, Map<String, Path> diskClasses, String fqn) {
        TypeFacts loaded = facts.get(fqn);
        if (loaded != null) {
            return loaded.provenance().bytecodePath().orElse("");
        }
        JarClassRef jarRef = jarClasses.get(fqn);
        if (jarRef != null) {
            return jarRef.jar() + "!" + jarRef.entryName();
        }
        Path diskRef = diskClasses.get(fqn);
        return diskRef == null ? "" : diskRef.toString();
    }

    private static TypeFacts loadJarTypeFacts(JarClassRef ref) {
        Map<String, TypeFacts> loaded = new LinkedHashMap<>();
        try (JarFile jarFile = new JarFile(ref.jar().toFile())) {
            JarEntry entry = jarFile.getJarEntry(ref.entryName());
            if (entry == null) {
                return null;
            }
            byte[] bytes;
            try (InputStream in = jarFile.getInputStream(entry)) {
                bytes = in.readAllBytes();
            }
            readClass(bytes, ref.jar() + "!" + ref.entryName(), "", false, loaded,
                    new BytecodeCallIndex.Builder(), "artifacts-1", LAZY_LOAD_SINK, true);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        // Feature 347: return the facts for the entry we asked for, or nothing. The previous
        // "first value wins" fallback could attach ANOTHER class's supertype and annotations to this
        // FQN when the entry-name-to-FQN mapping missed (inner classes, multi-class entries) — a
        // wrong fact is worse than a missing one, and enrichment is optional by construction.
        return loaded.get(classEntryToFqn(ref.entryName()));
    }

    private static TypeFacts loadDiskTypeFacts(Path classFile, String expectedFqn) {
        Map<String, TypeFacts> loaded = new LinkedHashMap<>();
        try {
            byte[] bytes = Files.readAllBytes(classFile);
            readClass(bytes, classFile.toString(), "", false, loaded, new BytecodeCallIndex.Builder(),
                    "artifacts-1", LAZY_LOAD_SINK, true);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        // Feature 347: the facts for the type we asked for, or nothing. The previous
        // "first value wins" fallback could attach ANOTHER class's supertype and annotations to this
        // FQN whenever a .class file yields more than one type (inner classes) or the name mapping
        // misses. A wrong fact is worse than a missing one; enrichment is optional by construction.
        // The jar path was fixed first and this one was missed — the diff gate caught the asymmetry.
        return loaded.get(expectedFqn);
    }

    /** One owner's invokes, read from its entry inside a jar root (feature 347 FR-028). */
    private static BytecodeCallIndex loadJarCallIndex(JarClassRef ref) {
        BytecodeCallIndex.Builder callBuilder = new BytecodeCallIndex.Builder();
        try (JarFile jarFile = new JarFile(ref.jar().toFile())) {
            JarEntry entry = jarFile.getJarEntry(ref.entryName());
            if (entry == null) {
                return BytecodeCallIndex.empty();
            }
            byte[] bytes;
            try (InputStream in = jarFile.getInputStream(entry)) {
                bytes = in.readAllBytes();
            }
            readClass(bytes, ref.jar() + "!" + ref.entryName(), "", false, new LinkedHashMap<>(),
                    callBuilder, "artifacts-1", LAZY_LOAD_SINK, false);
        } catch (IOException | RuntimeException ex) {
            return BytecodeCallIndex.empty();
        }
        return callBuilder.build();
    }

    private static BytecodeCallIndex loadCompiledCallIndex(Path classFile) {
        BytecodeCallIndex.Builder callBuilder = new BytecodeCallIndex.Builder();
        try {
            byte[] bytes = Files.readAllBytes(classFile);
            Path source = companionSource(classFile);
            boolean stale = isStale(classFile, source);
            readClass(bytes, classFile.toString(), "", stale, new LinkedHashMap<>(), callBuilder,
                    "artifacts-1", LAZY_LOAD_SINK, false);
        } catch (IOException | RuntimeException ex) {
            return BytecodeCallIndex.empty();
        }
        return callBuilder.build();
    }

    /**
     * Collects supertype/interfaces/annotations AND (feature 242) the invoke instructions of each
     * non-synthetic method from one class via ASM. Type-fact collection is byte-for-byte unchanged from
     * 241; call collection is additive.
     */
    private static final class ClassFactCollector extends ClassVisitor {
        private String fqn;
        private String superType;
        private final List<String> interfaces = new ArrayList<>();
        private final List<String> annotations = new ArrayList<>();
        private final BytecodeCallIndex.Builder callBuilder;
        private final String bytecodePath;
        private final boolean stale;

        ClassFactCollector(BytecodeCallIndex.Builder callBuilder, String bytecodePath, boolean stale) {
            super(Opcodes.ASM9);
            this.callBuilder = callBuilder;
            this.bytecodePath = bytecodePath;
            this.stale = stale;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaceNames) {
            this.fqn = internalToFqn(name);
            // java/lang/Object has no supertype of interest.
            this.superType = (superName == null || "java/lang/Object".equals(superName))
                    ? null : internalToFqn(superName);
            if (interfaceNames != null) {
                for (String iface : interfaceNames) {
                    interfaces.add(internalToFqn(iface));
                }
            }
        }

        @Override
        public org.objectweb.asm.AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            annotations.add(descriptorToFqn(descriptor));
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            // Feature 246 (Phase 3b, R1/L1): a compiler-synthesized lambda body — record its invokes into the
            // SEPARATE per-enclosing lambda map (NOT byCallee), keyed by the lexically-enclosing source member.
            // MUST run BEFORE the generic synthetic skip below (lambda methods are ACC_SYNTHETIC). The
            // ACC_SYNTHETIC + name guard is airtight against a non-synthetic user method named "lambda$...".
            if ((access & Opcodes.ACC_SYNTHETIC) != 0 && name.startsWith("lambda$")) {
                String enclosing = BytecodeNames.lambdaEnclosingName(name);
                if (enclosing == null) {
                    return null; // static-initializer / unparseable lambda — no real enclosing source method.
                }
                return new LambdaInvokeCollector(callBuilder,
                        BytecodeCallIndex.lambdaEnclosingKey(fqn, enclosing), bytecodePath, stale);
            }
            // FR-005/FR-019: skip synthetic/bridge methods, static initializers, and lambda-desugared
            // bodies — they have no 1:1 source method, so they must never be a retarget caller/callee.
            if ((access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) != 0
                    || "<clinit>".equals(name) || name.startsWith("lambda$")) {
                return null;
            }
            String callerKey = BytecodeCallIndex.callerKey(fqn, name, Type.getArgumentTypes(descriptor).length);
            return new InvokeCollector(callBuilder, callerKey, bytecodePath, stale);
        }

        private static String internalToFqn(String internalName) {
            return internalName.replace('/', '.');
        }

        private static String descriptorToFqn(String descriptor) {
            // descriptor form: Lcom/example/Foo;
            String trimmed = descriptor;
            if (trimmed.startsWith("L") && trimmed.endsWith(";")) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            return trimmed.replace('/', '.');
        }
    }

    /**
     * Feature 242 (FR-001/FR-004, D7): records each {@code INVOKEVIRTUAL/STATIC/SPECIAL/INTERFACE}
     * instruction in one caller method into the call index. Feature 245 (Phase 3a): additionally decodes
     * {@code invokedynamic} {@code LambdaMetafactory} bootstraps (method references) into the SEPARATE
     * method-ref index; other {@code invokedynamic} (string concat, custom) is ignored.
     */
    private static final class InvokeCollector extends MethodVisitor {
        private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";
        private final BytecodeCallIndex.Builder callBuilder;
        private final String callerKey;
        private final String bytecodePath;
        private final boolean stale;
        /**
         * Feature 302 (FR-002): the line most recently declared by {@link #visitLineNumber}, which ASM
         * calls BEFORE the instructions attributed to it. Starts null, so an invoke preceding the first
         * line entry — and every invoke in a class compiled without a line table — records NO line and
         * takes the unchanged whole-bucket path, rather than being attributed to a wrong line.
         */
        private Integer currentLine;

        InvokeCollector(BytecodeCallIndex.Builder callBuilder, String callerKey, String bytecodePath,
                boolean stale) {
            super(Opcodes.ASM9);
            this.callBuilder = callBuilder;
            this.callerKey = callerKey;
            this.bytecodePath = bytecodePath;
            this.stale = stale;
        }

        @Override
        public void visitLineNumber(int line, org.objectweb.asm.Label start) {
            this.currentLine = line;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor,
                boolean isInterface) {
            int calleeArity = Type.getArgumentTypes(descriptor).length;
            callBuilder.addCall(callerKey, bytecodePath, stale, name, calleeArity, owner, descriptor,
                    currentLine);
        }

        /**
         * Feature 245 (FR-001/FR-003): decode a method reference. A method reference compiles to an
         * {@code invokedynamic} whose bootstrap is {@code LambdaMetafactory.metafactory}/{@code altMetafactory};
         * the {@code implMethod} handle (bootstrap static arg index 1) names the referenced target exactly.
         * Constructor refs ({@code H_NEWINVOKESPECIAL} / {@code <init>}) are skipped (boundary parity with
         * 242/243/244); non-LambdaMetafactory indy (string concat, custom) is ignored.
         */
        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                Object... bootstrapMethodArguments) {
            if (!LAMBDA_METAFACTORY.equals(bootstrapMethodHandle.getOwner())
                    || bootstrapMethodArguments.length < 2
                    || !(bootstrapMethodArguments[1] instanceof Handle impl)) {
                return;
            }
            if (impl.getTag() == Opcodes.H_NEWINVOKESPECIAL || "<init>".equals(impl.getName())
                    || "<clinit>".equals(impl.getName())) {
                return;
            }
            int arity = Type.getArgumentTypes(impl.getDesc()).length;
            callBuilder.addMethodRef(callerKey, bytecodePath, stale, impl.getOwner(), impl.getName(),
                    arity, impl.getDesc(), impl.getTag());
        }
    }

    /**
     * Feature 246 (Phase 3b, FR-001): records the regular invoke instructions of one
     * {@code lambda$<enclosing>$<n>} synthetic method into the SEPARATE per-enclosing lambda map, keyed by
     * the lexically-enclosing source member. Only {@code visitMethodInsn} is recorded; nested
     * {@code invokedynamic} (a method reference written INSIDE a lambda body) is intentionally ignored
     * (deferred follow-up) so the lambda lane stays a pure {@code MethodCallExpr}-anchored regular-invoke
     * recovery.
     */
    private static final class LambdaInvokeCollector extends MethodVisitor {
        private final BytecodeCallIndex.Builder callBuilder;
        private final String enclosingKey;
        private final String bytecodePath;
        private final boolean stale;

        LambdaInvokeCollector(BytecodeCallIndex.Builder callBuilder, String enclosingKey, String bytecodePath,
                boolean stale) {
            super(Opcodes.ASM9);
            this.callBuilder = callBuilder;
            this.enclosingKey = enclosingKey;
            this.bytecodePath = bytecodePath;
            this.stale = stale;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor,
                boolean isInterface) {
            int calleeArity = Type.getArgumentTypes(descriptor).length;
            callBuilder.addLambdaCall(enclosingKey, bytecodePath, stale, name, calleeArity, owner, descriptor);
        }
    }
}
