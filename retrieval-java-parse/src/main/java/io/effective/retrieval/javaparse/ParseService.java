package io.effective.retrieval.javaparse;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 241 (FR-002/FR-003/SC-003): the single shared Java parse seam. All Java-aware extractors
 * obtain compilation units through this service instead of constructing their own
 * {@code JavaParser}/{@code ParserConfiguration}. The hardcoded {@code JAVA_17} level is removed from
 * every extractor; the level is resolved once per run by {@link JavaLanguageLevelResolver}.
 *
 * <p><b>Single-parse caching (FR-003):</b> the parse cache lives in the per-run {@link ParseRunState}
 * threaded onto every {@link ExtractionContext}/{@code LinkContext} by the coordinator, so a file
 * parsed by one extractor is reused by every other extractor in the run. The cache key is
 * {@code absolute path + resolvedLevel}. The coordinator's extractor loops are sequential, so the
 * cache is single-threaded (no concurrency contract). Identical input yields identical results.
 *
 * <p>Obtain a service via {@link #forRun(ExtractionContext)} (or {@link #forRun(ParseRunState,
 * ProjectProfile, Optional, int, String)} in tests). The first call per run resolves the language
 * level and emits the {@code java.parse.language-level} diagnostics; later calls reuse the cached
 * {@link ParseContext}.
 */
public final class ParseService {

    private static final String CONTEXT_SLOT = "java-parse.parse-context";
    /**
     * Feature 347: the slot names live HERE, on the seam that owns the state, not on
     * {@code ParseRunState} in core-api. Core releases what was declared transient and never learns a
     * key (see {@code CoreOwnsNoJavaParseVocabularyTest}).
     */
    private static final String CACHE_SLOT = "java-parse.parse-cache";
    private static final String DIAGNOSTICS_SLOT = "java-parse.parse-diagnostics";
    /**
     * Paths already reported as too large. Kept OUT of the cache deliberately. Under 347's LRU the
     * marker for a refused file was evictable, and with eight extractors consulting the same tree an
     * evicted marker would re-report the same file up to eight times, inflating the operator-visible
     * refusal count and breaking the "published refusals == emitted diagnostics" identity (FR-011).
     * Feature 484's cache never evicts, but the once-per-run rule stays independent of cache policy.
     */
    private static final String REFUSED_PATHS_SLOT = "java-parse.refused-paths";

    /**
     * Default comment-attribution threshold, retained as a constant because {@link JavaParserBackend}
     * consults it when no settings are threaded through. Files at or above it are parsed without
     * comment attribution. Configurable as {@code java-parse.parseUncacheMinBytes}, a historical name:
     * since feature 484 it has no caching role.
     */
    static final long UNCACHE_MIN_BYTES = JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES;

    /**
     * Feature 484 (FR-005): retained heap bytes per byte of admitted source, used to turn a heap
     * share into the cache's source-byte budget, for trees that are not compacted
     * ({@link AstCompaction.Mode#OFF}). It must be a MEASURED, conservative figure: the maximum
     * per-corpus ratio over WFLY, CAMEL 3.7.4 and CAMEL 3.15.0 in both comment modes (research R6).
     * It is NOT Feature 379's 70–120 B/B, which is the transient per-file parse spike.
     *
     * <p>Measured 2026-11-22 (T029, {@code specs/484-scan-resistant-parse-cache/measurements/
     * retained-ratio.json}): the largest reading was 23.95, the MAT dominator size on CAMEL 3.7.4 at
     * {@code -Xmx4g}; ceil gives 24. Feature 486 renamed it from {@code RETAINED_BYTES_PER_SOURCE_BYTE}
     * so no stale reference compiles. Pinned by {@code ParseCacheConstantsPinTest}.
     */
    public static final int RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED = 24;

    /**
     * Feature 486 (FR-008, research R6): the same measurement for compacted trees
     * ({@link AstCompaction.Mode#NODES}), whose empty node lists share one instance. R6 measured
     * 16.95–17.77 on WFLY 19.0.0.Beta2, CAMEL 3.7.4 and CAMEL 3.15.0 (MAT retained size; the
     * old-generation delta read 14.55–15.44), so the constant is the ceiling of the largest reading
     * ({@code specs/486-ast-heap-compaction/measurements/retained-ratio.json}).
     */
    public static final int RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED = 18;

    /** Feature 486 (research R5): the ratio for trees built under {@code mode}. */
    static int retainedBytesPerSourceByte(AstCompaction.Mode mode) {
        return mode == AstCompaction.Mode.NODES ? RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED
                : RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED;
    }

    /**
     * Feature 484 FR-005c: when more than this share of the maximum heap is occupied as the run's
     * cache is created, the budget is 0 and nothing is cached. Measured 2026-11-22: CLI runs start
     * under 1% occupied; the serve reindex with a warm second project started at 84%, where even a
     * 29 MB budget forced a full collection.
     */
    public static final double OCCUPANCY_CUTOFF_SHARE = 0.5;

    /**
     * Default parse-size cap. JavaParser's token-manager lookahead on generated DSL sources (even
     * 350 KiB) allocates the token linked-list before validators run.
     *
     * <p><b>The historical driver, stated in the past tense on purpose (feature 379, P-6).</b> On
     * the unmerged {@code wip/345-liferay-oom-investigation} branch, camel's 1.2 MiB / 675 KiB /
     * 351 KiB generated files OOM'd {@code -Xmx4g} in {@code GeneratedJavaParserTokenManager}
     * before {@link LexerStateReleaser} could fire. That tree OOM'd at 4 GiB in <b>every</b> cap
     * state it was measured in, including the 128 KiB one that shipped — so it is the reason this
     * cap exists, not a claim about how {@code master} behaves. On merged code feature 376 measured
     * camel at {@code -Xmx4g} exiting 0 in both flag states at the then-128 KiB default. A negative
     * taken on a tree that fails the control does not transfer to a tree that passes it. Feature 379
     * then raised the default to 512 KiB after its pre-registered ladder passed every condition on
     * camel and nifi at {@code -Xmx4g}.
     *
     * <p>Configurable as {@code java-parse.parseMaxFileBytes}; {@code 0} means never refuse.
     */
    static final long PARSE_SKIP_MIN_BYTES = JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES;

    private final ParserBackend backend;
    private final ParseContext parseContext;
    private final AdmissionParsedUnitCache cache;
    private final Set<String> refusedPaths;
    private final List<Diagnostic> diagnostics;
    private final String generationId;
    private int backendParseInvocations;

    private ParseService(ParserBackend backend, ParseContext parseContext, AdmissionParsedUnitCache cache,
            Set<String> refusedPaths, List<Diagnostic> diagnostics, String generationId) {
        this.refusedPaths = refusedPaths;
        this.backend = backend;
        this.parseContext = parseContext;
        this.cache = cache;
        this.diagnostics = diagnostics;
        this.generationId = generationId == null || generationId.isBlank() ? "artifacts-1" : generationId;
    }

    /**
     * Build (or reuse) the run's parse service from an extraction/link context. The language level is
     * resolved once per run and the {@link ParseContext}, parse cache, and diagnostic list are stored in
     * the shared {@link ParseRunState}, so every extractor shares one cache.
     */
    public static ParseService forRun(ExtractionContext context) {
        ProjectProfile profile = context.projectProfile();
        ParseRunState runState = context.parseRunState();
        Optional<Integer> mavenMajor = MavenCompilerLevel.fromRunState(runState);
        String generationId = generationId(profile);
        return forRun(runState, profile, mavenMajor, Runtime.version().feature(), generationId, HeapProbe.runtime());
    }

    /**
     * Test-friendly factory with explicit Maven/runtime inputs. Feature 484: it is hermetic. It uses
     * the running JVM's maximum heap with nothing occupied and no pressure release
     * ({@link HeapProbe#fixed(long)}), so a test's cache hits cannot depend on how full the shared
     * test fork's heap happens to be (diff gate r1). Production goes through
     * {@link #forRun(ExtractionContext)}, which reads the runtime heap.
     */
    public static ParseService forRun(ParseRunState runState, ProjectProfile profile,
            Optional<Integer> mavenMajor, int runtimeMajor, String generationId) {
        return forRun(runState, profile, mavenMajor, runtimeMajor, generationId,
                HeapProbe.fixed(Runtime.getRuntime().maxMemory()));
    }

    /**
     * Feature 484 (FR-010a): as above, with a fixed maximum heap, nothing occupied and no pressure
     * release ({@link HeapProbe#fixed(long)}), so tests can assert exact budgets on any test JVM.
     */
    public static ParseService forRun(ParseRunState runState, ProjectProfile profile,
            Optional<Integer> mavenMajor, int runtimeMajor, String generationId, long maxHeapBytes) {
        return forRun(runState, profile, mavenMajor, runtimeMajor, generationId, HeapProbe.fixed(maxHeapBytes));
    }

    /**
     * Feature 484 (FR-010a, research R12): as above, with the heap readings injected. Production
     * passes {@link HeapProbe#runtime()}. The maximum heap is read once per run, when the parse
     * context is first resolved; the occupancy and the full-collection baseline once, when the cache
     * is created. Later calls reuse both and ignore their own probe.
     */
    public static ParseService forRun(ParseRunState runState, ProjectProfile profile,
            Optional<Integer> mavenMajor, int runtimeMajor, String generationId, HeapProbe probe) {
        return forRun(runState, profile, mavenMajor, runtimeMajor, generationId, probe, AstCompaction.forProcess());
    }

    /**
     * Feature 486 (research R4/R5): as above, with the compactor injected, so tests in this module can
     * run either mode in one JVM. The compactor goes into the run's {@link ParseContext}, which is
     * resolved once per run; every service of the run builds its backend from the context's compactor,
     * never from its own argument, so a run's trees and its budget always agree.
     */
    @SuppressWarnings("unchecked")
    static ParseService forRun(ParseRunState runState, ProjectProfile profile, Optional<Integer> mavenMajor,
            int runtimeMajor, String generationId, HeapProbe probe, AstCompaction compaction) {
        List<Diagnostic> diagnostics =
                runState.computeIfAbsent(DIAGNOSTICS_SLOT, (java.util.function.Supplier<List<Diagnostic>>) ArrayList::new);
        ParseContext parseContext = runState.computeIfAbsent(CONTEXT_SLOT, () ->
                resolveContext(runState, profile, mavenMajor, runtimeMajor, generationId, diagnostics,
                        probe, compaction));
        // Feature 347 (FR-016): both slots are declared TRANSIENT at their creation site. Core drops
        // them before role assignment copies every artifact and link, without naming either. Feature
        // 484: the cache's release action empties it and writes the run's FINE receipt (FR-009a).
        AdmissionParsedUnitCache cache = runState.computeIfAbsentTransient(CACHE_SLOT,
                AdmissionParsedUnitCache::release,
                () -> {
                    long occupied = probe.occupiedHeapBytes();
                    return new AdmissionParsedUnitCache(parseContext.budgetFor(occupied),
                            parseContext.parseCacheMaxEntries(), occupied, probe);
                });
        Set<String> refusedPaths = runState.computeIfAbsentTransient(REFUSED_PATHS_SLOT,
                (java.util.function.Supplier<Set<String>>) LinkedHashSet::new);
        return new ParseService(new JavaParserBackend(parseContext.compaction()), parseContext, cache, refusedPaths,
                diagnostics, generationId);
    }

    private static ParseContext resolveContext(ParseRunState runState, ProjectProfile profile,
            Optional<Integer> mavenMajor, int runtimeMajor, String generationId, List<Diagnostic> diagnostics,
            HeapProbe probe, AstCompaction compaction) {
        // T043: parse the full java-parse settings block once; malformed-key WARNs flow to the run.
        JavaParseSettings settings = JavaParseSettings.from(profile, diagnostics::add);
        // FR-015: reject an unsupported backend value once, then fall back to javaparser. The settings
        // reader already validated the value's TYPE; here we validate that it names a SUPPORTED backend.
        String backendValue = settings.backend();
        if (!JavaParserBackend.ID.equals(backendValue)) {
            diagnostics.add(new Diagnostic(JavaParseDiagnosticCodes.UNSUPPORTED_BACKEND,
                    DiagnosticSeverity.WARN,
                    "Unsupported Java parser backend '" + backendValue + "'. The only supported "
                            + "backend is 'javaparser'.",
                    List.of(), "retrieval-profile.yml", List.of(),
                    "Set java-parse.backend to 'javaparser' or remove the setting.",
                    generationId, JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("requested", backendValue, "supported", JavaParserBackend.ID)));
        }
        // FR-001: the PROFILE tier wins — an explicit java-parse.languageLevel overrides Maven/runtime.
        String profileLevel = settings.explicitLanguageLevel().orElse(null);
        JavaLanguageLevelResolver.Resolution resolution =
                new JavaLanguageLevelResolver().resolve(profileLevel, mavenMajor, runtimeMajor, generationId);
        diagnostics.addAll(resolution.diagnostics());
        ParseContext context = new ParseContext(resolution.level(), resolution.source(), runState,
                settings.parseCacheMaxEntries(), settings.parseUncacheMinBytes(),
                settings.parseMaxFileBytes(), settings.parseCacheHeapShare(), probe.maxHeapBytes(),
                probe.fullCollections() >= 0, compaction);
        diagnostics.add(parseCacheInfo(context, generationId));
        return context;
    }

    /**
     * Feature 484 (FR-009): the {@code java.parse.parse-cache} INFO carries the cache's CONFIGURATION
     * only ({@code contracts/parse-cache-info.md}). Run counts would be taken before most plugins
     * have run, so they are published by the release receipt instead (FR-009a). It carries the
     * budget CEILING, which depends only on the maximum heap and the share; the effective budget
     * depends on occupancy at run start and is in the receipt, so identical runs produce identical
     * manifests (research R12). This one record differs between runs under different maximum heaps
     * or collectors (RC-004).
     */
    private static Diagnostic parseCacheInfo(ParseContext context, String generationId) {
        int entryCap = context.parseCacheMaxEntries();
        boolean valve = context.pressureReleaseAvailable();
        boolean compacted = context.compaction().mode() == AstCompaction.Mode.NODES;
        String message = "Java parse cache admits parsed units first-fit without eviction until at most "
                + context.budgetCeilingSourceBytes() + " source bytes are resident ("
                + context.parseCacheHeapShare() + " of " + context.maxHeapBytes() + " max heap bytes ÷ "
                + context.retainedBytesPerSourceByte() + " retained bytes per source byte), less the share of heap"
                + " already occupied when the run starts, and nothing when more than half of it is occupied; "
                + (compacted ? "parsed trees share empty node lists; " : "parsed trees are not compacted; ")
                + (valve ? "a full garbage collection releases the cache" : "no full-collection signal under this collector")
                + (entryCap == 0 ? "; no entry cap." : "; entry cap " + entryCap + " units.");
        return new Diagnostic(JavaParseDiagnosticCodes.PARSE_CACHE, DiagnosticSeverity.INFO, message,
                List.of(), "retrieval-profile.yml", List.of(),
                "Raise java-parse.parseCacheHeapShare (at most " + JavaParseSettings.MAX_PARSE_CACHE_HEAP_SHARE
                        + ") to admit more units, or set java-parse.parseCacheMaxEntries to cap them "
                        + "(1 keeps a single unit).",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("policy", "first-fit-admission",
                        "budgetCeilingSourceBytes", context.budgetCeilingSourceBytes(),
                        "maxHeapBytes", context.maxHeapBytes(),
                        "heapShare", context.parseCacheHeapShare(),
                        "retainedBytesPerSourceByte", context.retainedBytesPerSourceByte(),
                        "parseCacheMaxEntries", entryCap,
                        "pressureRelease", valve ? "full-gc" : "unavailable",
                        "astCompaction", context.compaction().mode().wireName()));
    }

    /**
     * Parse {@code file} at the run's resolved language level, returning the cached {@link ParsedUnit}
     * for an identical {@code (absolute path, level)} when one is resident (FR-003).
     *
     * <p>Feature 484: the cache admits a successful unit first-fit while it fits the run's byte budget
     * and optional entry cap, and never evicts or clears it before the run-state release. A unit that
     * does not fit is returned and not retained, and the next caller re-parses it from disk. Files at
     * or above the comment-attribution threshold are parsed without comment attribution, exactly as
     * before, and that comment-less unit is what is cached and served (FR-003, FR-004). Failures are
     * never admitted.
     *
     * <p>Each request moves exactly one outcome counter, together with {@code requests}, at the
     * point its outcome is decided: hit, refusal marker, or backend parse. An {@link IOException}
     * from the size read therefore moves nothing. An unreadable file propagates {@link IOException}
     * exactly as {@code JavaParser.parse(Path)} did, so callers keep their existing read-failure path.
     */
    public ParsedUnit parse(Path file) throws IOException {
        LanguageLevel level = parseContext.resolvedLevel();
        String key = file.toAbsolutePath().normalize() + "@" + level.name();
        // FR-005b: checked before the lookup, so a full collection during a hit-only phase still
        // releases; a unit it removes is answered by the backend parse below.
        cache.checkPressure();
        ParsedUnit cached = cache.get(key);
        if (cached != null) {
            if (cached.skippedTooLarge()) {
                cache.countRefusalAnswer();
            } else {
                cache.countHit();
            }
            return cached;
        }
        // FR-025b: the size decision is taken from file METADATA. A cap that first buffers the
        // megabyte it is about to refuse bounds nothing.
        long size = Files.size(file);
        long cap = parseContext.parseMaxFileBytes();
        // FR-012: cap == 0 is the documented "never refuse" sentinel, NOT "refuse everything". A bare
        // `size >= cap` reading here would refuse every file the moment an operator disabled the cap.
        if (cap > 0 && size >= cap) {
            reportRefusalOnce(file, size, cap);
            ParsedUnit skipped = ParsedUnit.tooLarge(file);
            cache.recordRefusal(key, skipped);
            cache.countRefusalAnswer();
            return skipped;
        }
        // The comment-attribution threshold: `0` attributes comments on every file (FR-008). The
        // backend reads it; it no longer has any say over caching (feature 484, FR-002/FR-003).
        long commentThreshold = parseContext.parseUncacheMinBytes();
        backendParseInvocations++;
        cache.countBackendParse();
        ParsedUnit unit = backend instanceof JavaParserBackend javaParserBackend
                ? javaParserBackend.parse(file, level, commentThreshold)
                : backend.parse(file, level);
        cache.settle(key, unit, size);
        return unit;
    }

    /**
     * Emits {@link JavaParseDiagnosticCodes#FILE_TOO_LARGE} at most once per path per run (FR-011).
     * The refused-path set lives in its own transient slot rather than relying on the cache's
     * marker, so the once-per-run rule does not depend on cache policy (the marker was evictable
     * under 347's LRU; since feature 484 it is not, and the rule still stands on its own).
     *
     * <p><b>The path here is ABSOLUTE, where sibling diagnostics relativize against the project
     * root.</b> That inconsistency is known and deliberately left alone rather than fixed late: this
     * service has no project root — it is constructed per run from the profile and the parse
     * context, and nothing in its constructor chain carries one — so relativizing means plumbing a
     * new parameter through every caller. More to the point, the refused-path list is what this
     * feature's whole differential attributes lost artifacts against, and it normalises absolute
     * paths already; changing the emitted shape after the campaign was measured would either
     * invalidate the published attribution or force a third full re-measurement to re-establish it.
     * Worth doing, separately, with its own before/after.
     */
    private void reportRefusalOnce(Path file, long size, long cap) {
        String path = file.toAbsolutePath().normalize().toString();
        if (!refusedPaths.add(path)) {
            return;
        }
        diagnostics.add(new Diagnostic(JavaParseDiagnosticCodes.FILE_TOO_LARGE, DiagnosticSeverity.INFO,
                "Java source file exceeds the parse size cap and was not parsed (" + size + " bytes).",
                List.of(), file.toString(), List.of(),
                "Raise or disable the cap with java-parse.parseMaxFileBytes (0 = never refuse), or "
                        + "exclude the generated source.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("path", file.toString(), "bytes", size, "capBytes", cap)));
    }

    /** How many times this service instance invoked the parser backend (cache misses). */
    public int backendParseInvocations() {
        return backendParseInvocations;
    }

    /**
     * The run's parse-size cap ({@code 0} = never refuse), so a needled extractor can skip SCANNING a
     * file this service is going to refuse anyway (FR-025b). Without it the byte scan streams a file
     * whose only possible outcome is a refusal — once per consulting plugin.
     */
    public long parseMaxFileBytes() {
        return parseContext.parseMaxFileBytes();
    }

    /** The resolved language level for this run. */
    public LanguageLevel resolvedLevel() {
        return parseContext.resolvedLevel();
    }

    /** The signal the language level was resolved from. */
    public LanguageLevelSource languageLevelSource() {
        return parseContext.source();
    }

    /**
     * Accumulated parse + resolution diagnostics for the run (resolution diagnostics emitted once).
     *
     * <p>The per-file refusals are returned in PATH order, not in the order they happened. They
     * happen in descending file size, because that is the order the extractor parses in — and a
     * refusal list sorted by size is the same defect the extractor's own diagnostic buffering was
     * fixed for in round 5, in the one place that fix could not reach. These diagnostics are all new
     * in this feature, so there is no pre-347 order to restore; path order is chosen because it is
     * the order every other diagnostic in the manifest already uses, and because "which files did
     * this index decline to read" is a question an operator reads down a path-sorted list.
     *
     * <p>Run-level diagnostics (the once-per-run cache announcement, resolution decisions) keep
     * their emission order and stay ahead of the per-file ones — sorting the whole list would move
     * them behind refusals for no reason.
     */
    public List<Diagnostic> diagnostics() {
        List<Diagnostic> runLevel = new java.util.ArrayList<>();
        List<Diagnostic> perFile = new java.util.ArrayList<>();
        for (Diagnostic diagnostic : diagnostics) {
            if (JavaParseDiagnosticCodes.FILE_TOO_LARGE.equals(diagnostic.code())) {
                perFile.add(diagnostic);
            } else {
                runLevel.add(diagnostic);
            }
        }
        perFile.sort(java.util.Comparator.comparing(
                d -> d.sourceLocation() == null ? "" : d.sourceLocation()));
        runLevel.add(refusalSummary(perFile));
        runLevel.addAll(perFile);
        return List.copyOf(runLevel);
    }

    /**
     * Feature 379 (US4): the run's refusal receipt, derived from the per-file refusals rather than
     * kept as a second counter. It is computed when the list is read, never stored, so a second read
     * cannot mint a second aggregate, and its counts cannot drift from the per-file receipts it
     * summarises. It is present on every run, and {@code capEnabled} separates a disabled cap from an
     * enabled one that refused nothing.
     *
     * <p><b>Scope: the refusals THIS run's parse calls observed before the java-source drain.</b> A
     * full run parses every offered file, so there it is the whole cost of the cap. An incremental run
     * hands java-source only the changed files, so an unchanged oversized file is not re-observed and
     * the count can be lower than the number of files the index leaves out. The message says so, and
     * it never claims the cap "cost nothing". The per-file receipts have always had the same scope,
     * and the aggregate reconciles with them by construction.
     */
    private Diagnostic refusalSummary(List<Diagnostic> perFile) {
        long cap = parseContext.parseMaxFileBytes();
        long refusedBytes = 0;
        for (Diagnostic refusal : perFile) {
            refusedBytes += ((Number) refusal.details().get("bytes")).longValue();
        }
        long refusedCount = perFile.size();
        return new Diagnostic(JavaParseDiagnosticCodes.FILE_TOO_LARGE_SUMMARY, DiagnosticSeverity.INFO,
                cap > 0
                        ? "Parse size cap " + cap + " bytes: this run's parse calls refused " + refusedCount
                                + " Java source file(s), " + refusedBytes + " bytes in total. An incremental "
                                + "run counts only the files it re-parsed; a full re-index counts them all."
                        : "Parse size cap disabled (java-parse.parseMaxFileBytes: 0); no Java source file "
                                + "was refused for size.",
                List.of(), null, List.of(),
                refusedCount > 0
                        ? "Raise or disable the cap with java-parse.parseMaxFileBytes (0 = never refuse)."
                        : "No action for the files this run parsed; run a full re-index to count every file.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("capBytes", cap, "capEnabled", cap > 0, "refusedCount", refusedCount,
                        "refusedBytes", refusedBytes));
    }

    private static String generationId(ProjectProfile profile) {
        if (profile != null && profile.profileHash() != null && !profile.profileHash().isBlank()) {
            return profile.profileHash();
        }
        return "artifacts-1";
    }
}
