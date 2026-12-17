package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.runtime.index.GeneratedDirExcludes;
import io.effective.retrieval.core.runtime.index.MavenProjectRootDetector;
import io.effective.retrieval.core.runtime.index.ProjectProfileResolver;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.core.runtime.workflow.SourceExclusionRecovery;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Deterministic, bounded source-content search (feature 105) — the SINGLE shared service path behind the
 * {@code search_source} MCP tool and the {@code source-search} CLI command (constitution V: MCP/CLI share
 * one service layer).
 *
 * <p><strong>Subordinate by construction.</strong> This is a SEPARATE lexical fallback, NOT folded into
 * {@code search_artifacts} ranking. It produces no artifacts/links, shares no mutable state with the typed
 * index/graph, and its hits carry no score/confidence/id — so it has ZERO observable effect on typed search
 * and can never outrank deterministic facts.
 *
 * <p><strong>Mechanism (v1).</strong> An on-demand, always-fresh, in-process Java scan over the project's
 * SELECTED file set — the SAME file set the indexer extracts: it loads/resolves the profile exactly as
 * {@link io.effective.retrieval.core.runtime.index.IndexingCoordinator}, derives {@code effectiveExcludes}
 * via {@link GeneratedDirExcludes} (so the scan and the index cannot drift), and applies the
 * {@link FileSelector} plus the {@code ProjectProfileLoader::shouldExclude} secret-skip on the
 * project-root-relative path. It never reads {@code .effective-retrieval/}, {@code target/},
 * {@code node_modules/}, {@code .git/}, or secret content. No new dependency, no ripgrep binary, no second
 * index, no snapshot bloat. Literal substring match (regex deferred to v1.1).
 *
 * @since 105
 */
public final class SourceContentSearchService {

    private static final String GEN = "source-search";

    // --- feature 317: the closed ruleKind set (FR-004) ---------------------------------------
    // Wire tokens. Deliberately NOT an enum on the wire: these are serialized into a diagnostic
    // details map that crosses the MCP/CLI boundary, and a stable string is the contract.

    /** The built-in secret-shaped-path predicate rejected it. Carries no rule string. */
    static final String RULE_KIND_SECRET_SKIP = "secret_skip";
    /** An operator-declared profile {@code exclude} glob matched. Carries the glob. */
    static final String RULE_KIND_PROFILE_EXCLUDE = "profile_exclude";
    /** A shipped generated-dir default matched (defaults active). Carries the glob. */
    static final String RULE_KIND_GENERATED_DIR = "generated_dir_exclude";
    /** A non-empty {@code include} list did not admit it. Carries no rule string. */
    static final String RULE_KIND_INCLUDE_MISS = "include_miss";

    /**
     * Tie-break order when two rule kinds explain the same number of rejected files. It is ONLY a
     * tie-break — see {@link #winningRejection} for why kind precedence must not decide the winner
     * on its own.
     */
    private static final List<String> RULE_KIND_ORDER = List.of(
            RULE_KIND_SECRET_SKIP, RULE_KIND_PROFILE_EXCLUDE, RULE_KIND_GENERATED_DIR, RULE_KIND_INCLUDE_MISS);

    private final ProjectProfileLoader profileLoader = new ProjectProfileLoader();

    /** Runs the bounded, deterministic literal scan over the project's selected file set. Never throws. */
    public SourceSearchResult search(Path projectRoot, SourceSearchRequest request) {
        return searchWithin(projectRoot, request, Long.MAX_VALUE, null);
    }

    public SourceSearchResult searchWithin(Path projectRoot, SourceSearchRequest request, long remaining) {
        return searchWithin(projectRoot, request, remaining, null);
    }

    /** Refuse an oversized selected scan and record unreadable or partially scanned candidates. */
    public SourceSearchResult searchWithin(Path projectRoot, SourceSearchRequest request, long remaining,
                                           java.util.Set<String> incomplete) {
        if (request.isEmptyQuery()) {
            return empty(emptyQueryDiagnostic());
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        Selection selection = selectionFor(root);

        // Feature 317 (FR-004): rejections are collected during the SAME walk that collects
        // candidates — no second selection pass. The list stays empty on every path that returns
        // hits, so the cost on the success path is one allocation.
        List<ExclusionRuleRef> rejections = new ArrayList<>();
        List<String> candidates = collectCandidates(root, selection, request, rejections);
        if (request.hasNarrowing() && candidates.isEmpty()) {
            // FR-004 proof rule: an exclusion is claimed ONLY from an observed rejection of an
            // existing file that matched the caller's narrowing. A narrowing that matches an
            // exclude glob but selects nothing on disk stays the honest scope-empty — inferring
            // exclusion from the rule set alone is the inference-from-silence this feature removes.
            ExclusionRuleRef winner = winningRejection(rejections);
            return empty(winner == null ? scopeEmptyDiagnostic(request) : excludedByRuleDiagnostic(winner));
        }

        if (remaining != Long.MAX_VALUE || incomplete != null) {
            try {
                for (String relative : candidates) {
                    long size = Files.size(root.resolve(relative));
                    if (incomplete != null && size > SourceSearchRequest.PER_FILE_BYTE_CAP) incomplete.add(relative);
                    remaining -= Math.min(size, SourceSearchRequest.PER_FILE_BYTE_CAP);
                    if (remaining < 0) throw new IllegalArgumentException("profile scan exceeds byte ceiling");
                }
            } catch (IOException unavailable) {
                throw new IllegalArgumentException("profile scan unavailable",unavailable);
            }
        }
        List<SourceHit> all = new ArrayList<>();
        int total = 0;
        for (String relativePath : candidates) {
            total += scanFile(root.resolve(relativePath), relativePath, request, all, incomplete);
        }
        // Candidates are pre-sorted by path; hits within a file are produced in line order — so the full
        // list is already (path, line) ordered. Sort defensively to make the determinism guarantee explicit.
        all.sort(Comparator.comparing(SourceHit::path).thenComparingInt(SourceHit::line));
        // Feature 397: the query-shape front door. Advisory only -- it is computed from the request
        // alone and is attached at the single construction site below, so it cannot reach a hit.
        return bound(all, total, request, QueryShapeFrontDoor.hintFor(request));
    }

    // --- selection (reuses the coordinator's exact composition) ---

    /**
     * @param defaultsActive feature 317: whether {@code effectiveExcludes} came from
     *                       {@link GeneratedDirExcludes#DEFAULT_GENERATED_DIR_EXCLUDES} rather than
     *                       the operator's profile. Captured here because it is what distinguishes
     *                       {@code generated_dir_exclude} from {@code profile_exclude}, and it is
     *                       decided once at selection time — recomputing it per rejection could
     *                       drift from the list actually in force.
     */
    private record Selection(FileSelector fileSelector, Predicate<String> secretSkip, boolean defaultsActive) {
    }

    private Selection selectionFor(Path root) {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = profileLoader.loadProfile(root, sink);
        ProjectProfile configured = new ProjectProfile("default", root, loaded.includePatterns(),
                loaded.excludePatterns(), loaded.pluginSettings(), List.of(), loaded.sourceRoots(), GEN);
        ProjectProfile profile = new ProjectProfileResolver(new MavenProjectRootDetector())
                .resolve(root, configured).profile();
        boolean defaultsActive = GeneratedDirExcludes.defaultsActive(loaded);
        List<String> effectiveExcludes = defaultsActive
                ? GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES
                : profile.excludePatterns();
        FileSelector selector = FileSelector.of(profile.includePatterns(), effectiveExcludes);
        return new Selection(selector, profileLoader::shouldExclude, defaultsActive);
    }

    private List<String> collectCandidates(Path root, Selection selection, SourceSearchRequest request,
            List<ExclusionRuleRef> rejections) {
        FileSelector narrowingGlob = request.pathGlob() == null
                ? null
                : FileSelector.of(List.of(request.pathGlob()), List.of());
        List<String> accepted = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                String rel = relativize(root, file);
                if (rel.isEmpty()) {
                    return;
                }
                boolean secretSkipped = selection.secretSkip().test(rel);
                if (secretSkipped || !selection.fileSelector().accepts(rel)) {
                    // Feature 317 (FR-004): record WHY, but only for files the caller actually
                    // asked about. Evaluating matchesNarrowing here costs nothing on the success
                    // path (it is reached only for already-rejected files) and it is what makes the
                    // claim caller-scoped rather than a census of everything the profile hides.
                    if (request.hasNarrowing() && matchesNarrowing(rel, request, narrowingGlob)) {
                        ExclusionRuleRef ref = describeRejection(selection, rel, secretSkipped);
                        if (ref != null) {
                            rejections.add(ref);
                        }
                    }
                    return;
                }
                if (!matchesNarrowing(rel, request, narrowingGlob)) {
                    return;
                }
                accepted.add(rel);
            });
        } catch (IOException ex) {
            // Best-effort: an unreadable tree yields whatever was collected (never throws from search).
            return sorted(accepted);
        }
        return sorted(accepted);
    }

    /**
     * Feature 317 (FR-004): classify a single rejection into the closed {@code ruleKind} set,
     * mirroring production's own short-circuit — {@code secretSkip} is evaluated first in the
     * {@code ||}, so it wins whenever both it and a glob would reject the path.
     *
     * <p>{@code secret_skip} and {@code include_miss} carry no rule string, for different reasons:
     * the secret predicate ({@code ProjectProfileLoader.shouldExclude}) is a built-in name rule with no
     * glob to name, and an include-miss means NO
     * pattern admitted the path, so naming one would point at a pattern that decided nothing.
     */
    private static ExclusionRuleRef describeRejection(Selection selection, String rel, boolean secretSkipped) {
        if (secretSkipped) {
            return new ExclusionRuleRef(RULE_KIND_SECRET_SKIP, null, rel);
        }
        FileSelector.Rejection rejection = selection.fileSelector().inspectRejection(rel);
        if (rejection == null) {
            // accepts() said no but no glob explains it. Return null so the caller DROPS this
            // rejection rather than counting it: an earlier version returned include_miss here under
            // a comment saying "never fabricate a rule", which fabricated exactly that — and its
            // recovery would have told the operator to widen an include list that did not reject
            // anything. Unreachable for the FileSelector.of(...) selector this service builds (an
            // empty include list with no exclude match implies accepts == true), and dropping is the
            // honest behaviour if it ever becomes reachable.
            return null;
        }
        if (rejection.reason() == FileSelector.RejectionReason.INCLUDE_MISS) {
            return new ExclusionRuleRef(RULE_KIND_INCLUDE_MISS, null, rel);
        }
        // The two exclude kinds cannot collide: selectionFor binds effectiveExcludes to exactly one
        // of the default set or the profile's, so which kind applies is decided by which list is in
        // force, never by a tie-break.
        String kind = selection.defaultsActive() ? RULE_KIND_GENERATED_DIR : RULE_KIND_PROFILE_EXCLUDE;
        return new ExclusionRuleRef(kind, rejection.pattern(), rel);
    }

    /**
     * Feature 317: pick one rejection to report, deterministically and <b>representatively</b>.
     *
     * <p>The winner is the rule kind that explains the MOST rejected files, ties broken by
     * {@link #RULE_KIND_ORDER} and then by project-relative path. {@link Files#walk} makes no
     * ordering guarantee, so "the first rejection encountered" would vary between runs and
     * filesystems; counting is stable regardless of walk order.
     *
     * <p><b>Why not rule-kind precedence alone — a Critical found by the final review.</b> An
     * earlier version ranked {@code secret_skip} above everything, reasoning that it wins the
     * per-file {@code ||} short-circuit. That was a category error: the short-circuit decides how
     * <em>one</em> file is classified, not which of N different files' rejections best explains the
     * empty result. Its consequence was a positively false statement. With
     * {@code exclude: ["vendor/**"]} over sixty {@code .java} files plus one {@code vendor/certs/test.pem},
     * the single {@code secret_skip} outranked the sixty {@code profile_exclude} rejections and the
     * caller was told "withheld by a built-in content-safety rule, <b>not by project
     * configuration</b>" — when project configuration was exactly the cause, and the one actionable
     * fix (widen or remove {@code vendor/**}) was suppressed. {@code shouldExclude} matches
     * {@code .key}, {@code .pem}, {@code .env} and non-code file names containing {@code secret}
     * (feature 467), so a stray key or certificate anywhere under an excluded tree was enough to
     * trigger it.
     *
     * <p>Per-file classification in {@link #describeRejection} is unchanged and still puts
     * {@code secret_skip} first — that ordering IS correct for a single file, and it is what keeps a
     * secret-shaped path from being re-described as an ordinary glob hit.
     */
    private static ExclusionRuleRef winningRejection(List<ExclusionRuleRef> rejections) {
        if (rejections.isEmpty()) {
            return null;
        }
        Map<String, Long> countByKind = rejections.stream()
                .collect(java.util.stream.Collectors.groupingBy(ExclusionRuleRef::ruleKind,
                        java.util.stream.Collectors.counting()));
        return rejections.stream()
                .min(Comparator
                        .comparingLong((ExclusionRuleRef ref) -> -countByKind.get(ref.ruleKind()))
                        .thenComparingInt(ref -> RULE_KIND_ORDER.indexOf(ref.ruleKind()))
                        .thenComparing(ExclusionRuleRef::path))
                .orElse(null);
    }

    /**
     * A rejection and the rule responsible for it. {@code path} is used ONLY as the deterministic
     * tie-break above and is never emitted: FR-009 forbids echoing a filesystem path the caller did
     * not supply, and for {@code secret_skip} doing so would confirm that a secret-shaped file
     * exists on disk.
     */
    private record ExclusionRuleRef(String ruleKind, String rule, String path) {
    }

    private static boolean matchesNarrowing(String rel, SourceSearchRequest request, FileSelector glob) {
        if (request.pathPrefix() != null && !rel.startsWith(request.pathPrefix())) {
            return false;
        }
        if (request.extension() != null && !rel.toLowerCase().endsWith("." + request.extension())) {
            return false;
        }
        return glob == null || glob.accepts(rel);
    }

    // --- per-file scan ---

    private int scanFile(Path file, String relativePath, SourceSearchRequest request, List<SourceHit> sink, java.util.Set<String> incomplete) {
        // Feature 149 (D-4): delegate to the shared SourceSlicer primitive.
        SourceSlicer.ReadOutcome outcome = SourceSlicer.read(file, SourceSearchRequest.PER_FILE_BYTE_CAP);
        if (!(outcome instanceof SourceSlicer.ReadOutcome.Ok ok)) {
            if (incomplete != null) incomplete.add(relativePath);
            return 0; // MISSING (IOException) or BINARY: skip, no hit, no error
        }
        String text = new String(ok.bytes(), StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        String query = request.query();
        int matched = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = SourceSlicer.stripCr(lines[i]);
            int col = line.indexOf(query);
            if (col < 0) {
                continue;
            }
            matched++;
            // Candidates and physical lines are already sorted. Count the rest without retaining unservable snippets.
            if (sink.size() >= request.maxResults()) continue;
            // Feature 149 (C-1): sliceRange is UNBOUNDED — no maxResponseSize here.
            // The response byte budget stays in bound(), NOT in sliceRange().
            SourceSlicer.SliceResult slice = SourceSlicer.sliceRange(
                    lines, i + 1, i + 1, request.maxContextLines(), request.maxLineLength());
            sink.add(new SourceHit(relativePath, i + 1, col + 1, slice.content()));
        }
        return matched;
    }

    // --- bounding (max results AND max response size; total unchanged by the trim) ---

    private static SourceSearchResult bound(List<SourceHit> ordered, int total,
            SourceSearchRequest request, List<Diagnostic> advisories) {
        List<SourceHit> kept = new ArrayList<>();
        List<String> handles = new ArrayList<>();
        int size = 0;
        for (SourceHit hit : ordered) {
            if (kept.size() >= request.maxResults()) {
                break;
            }
            int hitCost = hit.path().length() + hit.snippet().length() + 32;
            if (!kept.isEmpty() && size + hitCost > request.maxResponseSize()) {
                break;
            }
            kept.add(hit);
            handles.add(hit.handle());
            size += hitCost;
        }
        int returned = kept.size();
        boolean hasMore = total > returned;
        // Feature 083: count-/byte-cap tool — omittedCount = total − returned (no offset skip);
        // pages via narrow-query follow-up handles, so cursor is null. CONCISE is a NO-OP for source.
        int byteEstimate = ResponseEstimator.sourceBytes(kept);
        PageInfo pageInfo = new PageInfo(total, returned, hasMore, total - returned, null,
                byteEstimate, ResponseEstimator.tokens(byteEstimate));
        // Feature 397: the advisory rides OUTSIDE the byte budget spent above, deliberately.
        // Reserving bytes for it would fix the budget by changing the hit set, and FR-004 forbids
        // that -- a front door hints, it never removes a lane. Its serialized size is a compile-time
        // constant -- 501 bytes as a served delta, because Rule 1 strips an empty diagnostics array
        // so the key's appearance is also charged the separating comma -- and the overflow it can
        // cause is therefore bounded and stated rather than variable in the caller's query.
        return new SourceSearchResult(kept, total, returned, hasMore, handles, advisories, pageInfo);
    }

    private static List<String> sorted(List<String> paths) {
        paths.sort(Comparator.naturalOrder());
        return paths;
    }

    private static String relativize(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static SourceSearchResult empty(Diagnostic diagnostic) {
        return new SourceSearchResult(List.of(), 0, 0, false, List.of(), List.of(diagnostic),
                new PageInfo(0, 0, false, 0, null, ResponseEstimator.sourceBytes(List.of()),
                        ResponseEstimator.tokens(ResponseEstimator.sourceBytes(List.of()))));
    }

    private static Diagnostic emptyQueryDiagnostic() {
        return new Diagnostic(SourceDiagnosticCodes.EMPTY_QUERY, DiagnosticSeverity.WARN,
                "Source-content search requires a non-empty query.", List.of(), null, List.of(),
                "Provide a non-empty literal substring to search for.", GEN, SourceDiagnosticCodes.PRODUCER,
                Map.of());
    }

    /**
     * Feature 317 (FR-004/FR-005/FR-007/FR-009): the caller's narrowing targeted at least one file
     * that EXISTS and that an indexing-scope rule removed. Names the rule kind, and the matched glob
     * where one exists — never the rejected path, and never a count of what else is hidden.
     *
     * <p>The recommended action branches on {@code ruleKind} because a single string would be wrong
     * for {@code secret_skip}: no profile key disables that predicate, so telling an operator to
     * "adjust include/exclude" would send them to a setting that cannot change the outcome.
     */
    private static Diagnostic excludedByRuleDiagnostic(ExclusionRuleRef ref) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("ruleKind", ref.ruleKind());
        if (ref.rule() != null) {
            details.put("rule", ref.rule());
        }
        return new Diagnostic(SourceDiagnosticCodes.EXCLUDED_BY_RULE, DiagnosticSeverity.WARN,
                excludedByRuleMessage(ref), List.of(), null, List.of(),
                SourceExclusionRecovery.recommendedAction(ref.ruleKind()),
                GEN, SourceDiagnosticCodes.PRODUCER, Map.copyOf(details));
    }

    private static String excludedByRuleMessage(ExclusionRuleRef ref) {
        return switch (ref.ruleKind()) {
            case RULE_KIND_SECRET_SKIP -> "The narrowed path exists but is withheld by a built-in "
                    + "content-safety rule, so it is not searchable.";
            case RULE_KIND_INCLUDE_MISS -> "The narrowed path exists but the profile's include list "
                    + "does not admit it, so it was never selected for search.";
            case RULE_KIND_GENERATED_DIR -> "The narrowed path exists but a default generated-directory "
                    + "exclude (" + ref.rule() + ") removed it from the selected file set.";
            default -> "The narrowed path exists but the profile exclude rule " + ref.rule()
                    + " removed it from the selected file set.";
        };
    }

    private static Diagnostic scopeEmptyDiagnostic(SourceSearchRequest request) {
        return new Diagnostic(SourceDiagnosticCodes.SCOPE_EMPTY, DiagnosticSeverity.INFO,
                "The supplied narrowing matched no files in the selected file set.", List.of(), null, List.of(),
                "Relax the pathPrefix/pathGlob/extension narrowing or verify it matches the project layout.",
                GEN, SourceDiagnosticCodes.PRODUCER,
                Map.of("pathPrefix", String.valueOf(request.pathPrefix()),
                        "pathGlob", String.valueOf(request.pathGlob()),
                        "extension", String.valueOf(request.extension())));
    }
}
