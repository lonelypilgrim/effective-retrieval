package io.effective.retrieval.core.runtime.unreferenced;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Feature 191 — the PURE negative-search read model: one bounded, deterministic page of artifacts with
 * NO test evidence ({@code no_test}), NO incoming links ({@code no_incoming}, optionally per link
 * type), or NO links at all ({@code orphan}) over ONE pinned {@link GraphSnapshot}.
 *
 * <p><b>Bounded read path (FR-012):</b> iterates {@link GraphSnapshot#artifacts()} once per page and
 * uses ONLY per-artifact {@link GraphSnapshot#linksTo}/{@link GraphSnapshot#linksFrom} plus the
 * 152/118 coverage oracle ({@link TestCoverageReadModel#coverage} — itself bounded);
 * {@code linksUnboundedScan} is NEVER called (fixture-audited by a throwing decorator).
 *
 * <p><b>Determinism (FR-010/D9):</b> matches are sorted ascending lexicographic artifact id BEFORE
 * truncation ({@code artifacts()} is builder-insertion order, not id order); {@code totalMatched} is
 * RECOMPUTED on every page by the full scope scan (D4/IMP-2 — the generation pin guarantees a
 * byte-identical recount); response assembly uses insertion-ordered/sorted structures only.
 *
 * <p><b>Honesty (FR-014..FR-017):</b> every response carries the mandatory caveat and per-mode
 * provenance (registry owners of the evidence types ∩ the manifest's active plugins). The
 * clean-negative signal (FR-016 as amended by plan-critique I-1) keys on the mode's TRIGGER types —
 * for {@code no_test} only the TEST-specific {@code tests}/{@code same_method_as} (a java-source-only
 * corpus must fire it; {@code calls} stays displayed but non-triggering). Result framing is "no
 * extracted inbound edges [of type X]" / "no extracted test evidence" — never "dead code"/"unused".
 *
 * <p><b>Cursor (FR-011/ADJ-1):</b> generation-pinned {@link UnreferencedCursorCodec}; stale and
 * malformed cursors HARD-REJECT with distinct stable codes and NO partial results (deliberate,
 * recorded deviation from the TracePager degrade convention).
 */
public final class FindUnreferencedReadModel {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    public static final String MODE_NO_TEST = "no_test";
    public static final String MODE_NO_INCOMING = "no_incoming";
    public static final String MODE_ORPHAN = "orphan";

    // ===== stable diagnostic codes (contract §diagnostics) =====
    public static final String INVALID_MODE = "find_unreferenced.invalid_mode";
    public static final String INVALID_LINK_TYPE = "find_unreferenced.invalid_link_type";
    public static final String LINK_TYPE_WRONG_MODE = "find_unreferenced.link_type_wrong_mode";
    public static final String INVALID_GLOB = "find_unreferenced.invalid_glob";
    public static final String INVALID_LIMIT = "find_unreferenced.invalid_limit";
    public static final String INVALID_CURSOR = "find_unreferenced.invalid_cursor";
    public static final String STALE_CURSOR = "find_unreferenced.stale_cursor";
    public static final String KIND_NOT_COVERABLE = "find_unreferenced.kind_not_coverable";
    public static final String NO_EVIDENCE_PRODUCERS = "find_unreferenced.no_evidence_producers";
    public static final String NOT_INDEXED = "find_unreferenced.not_indexed";

    // ===== Feature 255: framework-awareness caveat (no_incoming high-zero-incoming-fraction) =====
    /** FR-004; the eligible zero-incoming fraction at/above which the caveat fires (inclusive >=, FR-009). */
    public static final double HIGH_ZERO_INCOMING_FRACTION_THRESHOLD = 0.5;
    /** FR-010; the minimum eligible population required to fire (pop <=3 never fires; also guards 0/0). */
    public static final int MIN_ELIGIBLE_POPULATION = 4;
    /** FR-006; the stable namespaced code for the high-zero-incoming-fraction caveat. */
    public static final String HIGH_ZERO_INCOMING_FRACTION = "find_unreferenced.high_zero_incoming_fraction";

    /** FR-006; the pinned actionable recommendation carried on the caveat diagnostic. */
    private static final String HIGH_ZERO_INCOMING_ACTION =
            "Verify a sample of these artifacts are truly unreferenced (callers may be in "
            + "unindexed/config-wired sources) before treating them as dead code.";
    /** FR-014; the <kindLabel> used when no kind filter narrows the population (aggregate over all kinds). */
    private static final String IN_SCOPE_LABEL = "in-scope";

    /** The mandatory FR-014 honesty caveat. Frames absence-of-extraction, never absence-in-reality. */
    public static final String CAVEAT =
            "Absence here means only that the deterministic extractors captured no such evidence: "
            + "reflection/runtime-wired references and non-extracted test frameworks are invisible. "
            + "This lists artifacts with no extracted inbound edges / no extracted test evidence - it is "
            + "NOT a verdict that code is unreachable or untested. Confidence is at most HEURISTIC.";

    /** Appended to the caveat when the clean-negative guard fires (FR-016: the result is vacuous). */
    public static final String VACUOUS_CAVEAT_SUFFIX =
            " VACUOUS RESULT: no active plugin produces the evidence link types this mode depends on, "
            + "so absence is expected by construction and is not a finding.";

    // Coverage-oracle vocabulary (FR-003; registered namespaced STRINGS, no plugin import).
    private static final String KIND_JAVA_METHOD = "java.method";
    private static final String KIND_JAVA_CLASS = "java.class";
    private static final List<String> NO_TEST_DISPLAYED_TYPES = List.of("calls", "same_method_as", "tests");
    /** Plan-critique I-1: the clean-negative TRIGGER set is the TEST-specific subset only. */
    private static final List<String> NO_TEST_TRIGGER_TYPES = List.of("same_method_as", "tests");
    private static final String ANY_TYPE = "any";
    private static final String PRODUCER = "find-unreferenced";

    // M-2: ONE oracle instance reused across the per-page subject loop (it is stateless but per-call
    // construction in a 38K-subject loop is pointless garbage — SC-004 cost path).
    private final TestCoverageReadModel coverageOracle = new TestCoverageReadModel();

    /**
     * Evaluate one page. {@code snapshot} is the SINGLE pinned snapshot for the whole page (182
     * lesson — resolved exactly once by the service); {@code registry} the 178 edge-type registry;
     * {@code activePlugins} the current generation's manifest active-plugin ids; {@code freshness}
     * the service's freshness verdict. Never throws on degenerate input.
     */
    public FindUnreferencedResult find(GraphSnapshot snapshot, FindUnreferencedRequest request,
                                       EdgeTypeRegistry registry, List<String> activePlugins,
                                       String freshness, EntrypointKindRegistry entrypointKindRegistry) {
        // Feature 255: null registry ⇒ empty() (mirrors the activeOwners null-registry guard);
        // an empty registry makes isEntrypointKind always false, so exclusion falls back to role.entry.
        EntrypointKindRegistry entrypointKinds = entrypointKindRegistry == null
                ? EntrypointKindRegistry.empty() : entrypointKindRegistry;
        FindUnreferencedRequest safe = request == null
                ? new FindUnreferencedRequest(null, null, null, null, null, null, null, null)
                : request;
        // Close-out adjudication of post-impl critique I-A (production-reachability rule, 171/175/178):
        // indexing an empty directory SUCCEEDS in production (generation-stamped manifest with
        // artifactCount=0 + readable snapshot — empirically verified via the distribution CLI), so a
        // loaded-but-empty snapshot is NOT "not indexed"; it flows through the normal path and yields
        // the spec Edge Case's honest empty SUCCESS (totalMatched=0 + caveat + provenance). Only a
        // missing/unreadable snapshot (the service passes null) is the not_indexed envelope.
        if (snapshot == null) {
            return notIndexed(safe);
        }

        // ===== fixed-order validation (deterministic error precedence; plan §1 step 1) =====
        String mode = safe.mode() == null ? "" : safe.mode().trim();
        if (!MODE_NO_TEST.equals(mode) && !MODE_NO_INCOMING.equals(mode) && !MODE_ORPHAN.equals(mode)) {
            return invalid(safe, "", snapshot, freshness, INVALID_MODE,
                    "mode is required and must be one of no_test|no_incoming|orphan; got '"
                            + (safe.mode() == null ? "" : safe.mode()) + "'.",
                    "Retry with a supported mode.");
        }
        String linkType = blankToNull(safe.linkType());
        if (linkType != null && !MODE_NO_INCOMING.equals(mode)) {
            return invalid(safe, mode, snapshot, freshness, LINK_TYPE_WRONG_MODE,
                    "linkType applies only to mode=no_incoming.",
                    "Drop linkType or switch to mode=no_incoming.");
        }
        if (linkType != null && registry != null && !registry.isKnownType(linkType)) {
            return invalid(safe, mode, snapshot, freshness, INVALID_LINK_TYPE,
                    "linkType '" + linkType + "' is not a registry-known link type (manual.* allowed).",
                    "Use a declared edge type or a manual.* override type.");
        }
        AntPathMatcher moduleMatcher;
        AntPathMatcher pathMatcher;
        try {
            moduleMatcher = matcher(safe.moduleGlob());
            pathMatcher = matcher(safe.pathGlob());
        } catch (RuntimeException ex) {
            return invalid(safe, mode, snapshot, freshness, INVALID_GLOB,
                    "module/path glob failed to compile: " + ex.getMessage(),
                    "Fix the glob pattern.");
        }
        Integer effectiveLimit = parseLimit(safe.limit());
        if (effectiveLimit == null) {
            return invalid(safe, mode, snapshot, freshness, INVALID_LIMIT,
                    "limit must be a positive integer (got '" + safe.limit() + "'); values above "
                            + MAX_LIMIT + " are clamped.",
                    "Pass limit between 1 and " + MAX_LIMIT + ".");
        }
        String generationKey = snapshot.artifactGenerationId() + ":" + snapshot.graphGenerationId();
        UnreferencedCursorCodec.DecodeResult cursor =
                UnreferencedCursorCodec.decode(safe.cursor(), generationKey);
        if (cursor.invalid()) {
            return invalid(safe, mode, snapshot, freshness, INVALID_CURSOR,
                    "The cursor is malformed; restart the enumeration without a cursor.",
                    "Re-issue the call without a cursor (ADJ-1: no partial results).");
        }
        if (cursor.stale()) {
            return invalid(safe, mode, snapshot, freshness, STALE_CURSOR,
                    "The cursor was minted under a different index generation; restart the enumeration.",
                    "Re-issue the call without a cursor (ADJ-1: no partial results).");
        }

        String kind = blankToNull(safe.kind());
        List<Diagnostic> diagnostics = new ArrayList<>();
        boolean noTestKindNotCoverable = MODE_NO_TEST.equals(mode) && kind != null
                && !KIND_JAVA_METHOD.equals(kind) && !KIND_JAVA_CLASS.equals(kind);
        if (noTestKindNotCoverable) {
            diagnostics.add(diagnostic(KIND_NOT_COVERABLE, DiagnosticSeverity.WARN,
                    "kind '" + kind + "' is not coverable; no_test candidates are java.method and "
                            + "java.class only.",
                    "Drop or replace the kind filter.", snapshot.artifactGenerationId()));
        }

        // Feature 207 (I-2): for mode=no_test, exclude src/test/ source artifacts unless productionOnly=false
        // (null defaults to true). Applies ONLY to no_test; other modes are unaffected.
        boolean excludeTestSource = MODE_NO_TEST.equals(mode)
                && (safe.productionOnly() == null || safe.productionOnly());

        // ===== full deterministic scope scan (totalMatched recomputed per page, D4) =====
        List<String> matchedIds = new ArrayList<>();
        if (!noTestKindNotCoverable) {
            for (Artifact artifact : snapshot.artifacts()) {
                if (!inScope(artifact, mode, kind, moduleMatcher, pathMatcher)) {
                    continue;
                }
                if (excludeTestSource && isTestSource(artifact)) {
                    continue; // FR-009: a src/test/ artifact is not a production test-coverage gap.
                }
                if (matches(snapshot, artifact, mode, linkType)) {
                    matchedIds.add(artifact.id());
                }
            }
            matchedIds.sort(null); // ascending lexicographic artifact id (FR-010)
        }
        int totalMatched = matchedIds.size();

        // ===== page slice strictly after the cursor position (FR-011) =====
        int start = 0;
        if (cursor.lastEmittedArtifactId() != null) {
            while (start < totalMatched
                    && matchedIds.get(start).compareTo(cursor.lastEmittedArtifactId()) <= 0) {
                start++;
            }
        }
        int end = Math.min(start + effectiveLimit, totalMatched);
        List<FindUnreferencedResult.Entry> entries = new ArrayList<>(end - start);
        for (int i = start; i < end; i++) {
            Artifact artifact = snapshot.artifact(matchedIds.get(i)).orElse(null);
            if (artifact != null) {
                entries.add(new FindUnreferencedResult.Entry(artifact.id(), artifact.kind(),
                        artifact.name(), artifact.qualifiedName(), artifact.module()));
            }
        }
        int omitted = totalMatched - end;
        String nextCursor = omitted > 0 && !entries.isEmpty()
                ? UnreferencedCursorCodec.encode(generationKey, entries.get(entries.size() - 1).artifactId())
                : null;

        // ===== provenance + clean-negative (FR-015/FR-016, I-1 trigger split) =====
        List<String> displayedTypes = displayedTypes(mode, linkType);
        List<String> triggerTypes = MODE_NO_TEST.equals(mode) ? NO_TEST_TRIGGER_TYPES : displayedTypes;
        List<String> provenancePlugins = activeOwners(displayedTypes, registry, activePlugins);
        boolean cleanNegative = activeOwners(triggerTypes, registry, activePlugins).isEmpty();
        if (cleanNegative) {
            diagnostics.add(diagnostic(NO_EVIDENCE_PRODUCERS, DiagnosticSeverity.WARN,
                    "No active plugin produces the evidence link types mode=" + mode
                            + " depends on; the result is vacuous, not a finding.",
                    "Index with a plugin that produces the evidence link types, then retry.",
                    snapshot.artifactGenerationId()));
        }
        String caveat = cleanNegative ? CAVEAT + VACUOUS_CAVEAT_SUFFIX : CAVEAT;

        // ===== Feature 255: framework-awareness caveat (no_incoming ONLY, FR-013) =====
        // Appends to the SAME diagnostics list when the trigger predicate holds (additive — FR-007):
        // it ONLY adds the high-zero-incoming WARN; every non-diagnostics field is left byte-identical.
        appendHighZeroIncomingDiagnostic(snapshot, mode, kind, linkType, moduleMatcher, pathMatcher,
                entrypointKinds, diagnostics);

        return new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK, mode,
                snapshot.artifactGenerationId(), snapshot.graphGenerationId(), freshness,
                scopeEcho(safe, effectiveLimit), totalMatched, entries, omitted, nextCursor,
                caveat, new FindUnreferencedResult.Provenance(displayedTypes, provenancePlugins),
                cleanNegative, diagnostics);
    }

    // ===== scope filters (conjunctive, BEFORE absence evaluation and counting — FR-007) =====

    private static boolean inScope(Artifact artifact, String mode, String kind,
                                   AntPathMatcher moduleMatcher, AntPathMatcher pathMatcher) {
        if (MODE_NO_TEST.equals(mode)
                && !KIND_JAVA_METHOD.equals(artifact.kind()) && !KIND_JAVA_CLASS.equals(artifact.kind())) {
            return false;
        }
        if (kind != null && !kind.equals(artifact.kind())) {
            return false;
        }
        if (moduleMatcher != null && !moduleMatcher.matches(artifact.module())) {
            return false;
        }
        if (pathMatcher != null) {
            String location = artifact.sourceLocation();
            // Absence of a path is NOT a wildcard match (spec Edge Cases).
            if (location == null || location.isBlank() || !pathMatcher.matches(location)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Feature 207 (I-2 / FR-009) — is {@code artifact}'s project-root-relative source path under
     * {@code src/test/}? Mirrors the {@code FeatureLocCounter.isTest} convention (forward-slash-normalized,
     * case-sensitive segment match on {@code src/test/} or {@code tests/}). A missing/blank path is treated as
     * production-side (NOT test), so the default filter never silently drops a path-less artifact (spec edge case).
     */
    private static boolean isTestSource(Artifact artifact) {
        String location = artifact.sourceLocation();
        if (location == null || location.isBlank()) {
            return false; // production-side by default.
        }
        String normalized = "/" + location.replace('\\', '/');
        return normalized.contains("/src/test/") || normalized.contains("/tests/");
    }

    // ===== absence evaluation (bounded primitives ONLY — FR-012) =====

    private boolean matches(GraphSnapshot snapshot, Artifact artifact, String mode, String linkType) {
        return switch (mode) {
            case MODE_NO_INCOMING -> {
                if (linkType == null) {
                    yield noCountedLink(snapshot.linksTo(artifact.id()));
                }
                for (Link link : snapshot.linksTo(artifact.id())) {
                    if (linkType.equals(link.type())) {
                        yield false; // an inbound link of the filtered type (self-loops count — C7).
                    }
                }
                yield true;
            }
            case MODE_ORPHAN -> noCountedLink(snapshot.linksTo(artifact.id()))
                    && noCountedLink(snapshot.linksFrom(artifact.id()));
            case MODE_NO_TEST -> {
                // M-3: the predicate is entries-empty on an OK view — oracle parity with 152/118
                // (naming-only coverage is a NON-empty view → excluded; a defensive non-OK view for an
                // id sourced from artifacts() is treated as non-match, never a false "untested").
                TestCoverageView view = coverageOracle.coverage(snapshot, artifact.id());
                yield TestCoverageView.STATUS_OK.equals(view.status()) && view.entries().isEmpty();
            }
            default -> false;
        };
    }

    /**
     * Feature 490 (L1, L2): no link that counts as a reference. A default-excluded link (an unused import) does
     * not keep an artifact referenced; an explicit {@code linkType} filter still counts every link of its type.
     */
    private static boolean noCountedLink(Iterable<Link> links) {
        for (Link link : links) {
            if (DefaultWalkPolicy.counts(link, false)) {
                return false;
            }
        }
        return true;
    }

    // ===== Feature 255: high-zero-incoming-fraction caveat (no_incoming ONLY — FR-013) =====

    /**
     * Feature 255 (no_incoming ONLY — FR-013): a single bounded pass over {@code snapshot.artifacts()}
     * reusing the SAME {@code inScope} the result scan uses (kind/module/path ONLY for no_incoming —
     * FR-002 parity) and the SAME {@code matches(..., MODE_NO_INCOMING, linkType)} the result list uses
     * (FR-003 numerator parity), excluding entrypoint/root artifacts from BOTH numerator and denominator
     * (FR-005, the {@code continue} precedes both increments), and appending the WARN caveat when
     * {@code eligiblePopulation >= MIN_ELIGIBLE_POPULATION} (FR-010 — also guards {@code 0/0}) AND the
     * eligible zero-incoming fraction {@code >= HIGH_ZERO_INCOMING_FRACTION_THRESHOLD} (FR-004/FR-009,
     * inclusive). Computed over the FULL in-scope population, independent of paging (FR-007a).
     */
    private void appendHighZeroIncomingDiagnostic(GraphSnapshot snapshot, String mode, String kind,
                                                  String linkType, AntPathMatcher moduleMatcher,
                                                  AntPathMatcher pathMatcher,
                                                  EntrypointKindRegistry entrypointKinds,
                                                  List<Diagnostic> diagnostics) {
        if (!MODE_NO_INCOMING.equals(mode)) {
            return; // FR-013: no_test / orphan never fire.
        }
        int eligiblePopulation = 0;
        int eligibleZeroIncoming = 0;
        for (Artifact artifact : snapshot.artifacts()) {
            if (!inScope(artifact, mode, kind, moduleMatcher, pathMatcher)) {
                continue; // FR-002 scope parity: the SAME inScope the result scan applies (no more).
            }
            if (isEntrypointOrRoot(artifact, entrypointKinds)) {
                continue; // FR-005: exclude from BOTH numerator and denominator.
            }
            eligiblePopulation++;
            if (matches(snapshot, artifact, MODE_NO_INCOMING, linkType)) {
                eligibleZeroIncoming++; // FR-003: same emptiness definition the result list uses.
            }
        }
        if (eligiblePopulation >= MIN_ELIGIBLE_POPULATION
                && (double) eligibleZeroIncoming / eligiblePopulation
                        >= HIGH_ZERO_INCOMING_FRACTION_THRESHOLD) {
            diagnostics.add(highZeroIncomingDiagnostic(snapshot, kind, eligibleZeroIncoming,
                    eligiblePopulation));
        }
    }

    /**
     * FR-005 (inclusive OR): entrypoint-kind (plugin-contributed) OR role.entry (plugin-classified).
     *
     * <p>Feature 268 (FR-012): raised to {@code public} so the {@code artifact.orphan} detector reuses the
     * SAME framework-agnostic exclusion predicate (registered entrypoint kind OR {@code role.entry}) rather
     * than re-inventing a hardcoded framework list (Principle I). A DSL-wired/entrypoint node is supposed to
     * have no inbound code calls and MUST NOT be flagged as an orphan.
     */
    public static boolean isEntrypointOrRoot(Artifact artifact, EntrypointKindRegistry registry) {
        return (registry != null && registry.isEntrypointKind(artifact.kind()))
                || ArchitecturalRole.ENTRY.equals(artifact.fields().get(ArchitecturalRole.FIELD));
    }

    /**
     * Build the WARN caveat through the EXISTING {@code diagnostic(...)} helper (applies the non-blank
     * generationId fallback the canonical Diagnostic constructor requires). The {@code <kindLabel>} is
     * the queried {@code kind} when present, else the literal {@code in-scope} (FR-014 aggregate);
     * {@code <PCT>} is the single canonical {@code %.1f} form with {@link Locale#ROOT} (TQ-003).
     */
    private static Diagnostic highZeroIncomingDiagnostic(GraphSnapshot snapshot, String kind,
                                                         int eligibleZeroIncoming, int eligiblePopulation) {
        String kindLabel = kind == null ? IN_SCOPE_LABEL : kind;
        double fraction = (double) eligibleZeroIncoming / eligiblePopulation;
        String pct = String.format(Locale.ROOT, "%.1f", fraction * 100);
        String message = eligibleZeroIncoming + " of " + eligiblePopulation + " eligible " + kindLabel
                + " artifacts (" + pct + "%) have zero incoming edges; callers may live in unindexed "
                + "sources or unmodeled config/DSL; verify before treating as dead.";
        return diagnostic(HIGH_ZERO_INCOMING_FRACTION, DiagnosticSeverity.WARN, message,
                HIGH_ZERO_INCOMING_ACTION, snapshot.artifactGenerationId());
    }

    // ===== provenance assembly (FR-015/FR-016) =====

    private static List<String> displayedTypes(String mode, String linkType) {
        if (MODE_NO_TEST.equals(mode)) {
            return NO_TEST_DISPLAYED_TYPES;
        }
        if (MODE_NO_INCOMING.equals(mode) && linkType != null) {
            return List.of(linkType);
        }
        return List.of(ANY_TYPE);
    }

    /**
     * The plugins that are BOTH declared owners of {@code evidenceTypes} (178 registry) AND active for
     * the current index generation (manifest activePlugins) — adjudication IMP-3. {@code any} expands
     * to every declared type's owners. The synthetic {@code core} owner ({@code manual.*} types) is
     * always considered active — manual links are project-supplied, not plugin-produced. Sorted.
     */
    private static List<String> activeOwners(List<String> evidenceTypes, EdgeTypeRegistry registry,
                                             List<String> activePlugins) {
        if (registry == null) {
            return List.of();
        }
        TreeSet<String> owners = new TreeSet<>();
        for (String type : evidenceTypes) {
            if (ANY_TYPE.equals(type)) {
                for (EdgeTypeDescriptor descriptor : registry.all()) {
                    owners.addAll(descriptor.owningPlugins());
                }
            } else if (type.startsWith(EdgeTypeRegistry.MANUAL_PREFIX)) {
                owners.add("core");
            } else {
                registry.lookup(type).ifPresent(descriptor -> owners.addAll(descriptor.owningPlugins()));
            }
        }
        List<String> active = activePlugins == null ? List.of() : activePlugins;
        List<String> result = new ArrayList<>();
        for (String owner : owners) {
            if ("core".equals(owner) || active.contains(owner)) {
                result.add(owner);
            }
        }
        return result;
    }

    // ===== envelopes =====

    private FindUnreferencedResult notIndexed(FindUnreferencedRequest request) {
        Diagnostic diagnostic = diagnostic(NOT_INDEXED, DiagnosticSeverity.WARN,
                "The project has no readable graph snapshot; nothing is indexed.",
                "Index the project (index_project / er index), then retry.", "not-indexed");
        return new FindUnreferencedResult(FindUnreferencedResult.STATUS_NOT_INDEXED,
                request.mode() == null ? "" : request.mode().trim(), null, null, "NOT_INDEXED",
                scopeEcho(request, DEFAULT_LIMIT), 0, List.of(), 0, null, CAVEAT,
                new FindUnreferencedResult.Provenance(List.of(), List.of()), false, List.of(diagnostic));
    }

    private FindUnreferencedResult invalid(FindUnreferencedRequest request, String mode,
                                           GraphSnapshot snapshot, String freshness, String code,
                                           String message, String action) {
        Diagnostic diagnostic = diagnostic(code, DiagnosticSeverity.WARN, message, action,
                snapshot.artifactGenerationId());
        return new FindUnreferencedResult(FindUnreferencedResult.STATUS_INVALID, mode,
                snapshot.artifactGenerationId(), snapshot.graphGenerationId(), freshness,
                scopeEcho(request, DEFAULT_LIMIT), 0, List.of(), 0, null, CAVEAT,
                new FindUnreferencedResult.Provenance(List.of(), List.of()), false,
                List.of(diagnostic));
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
                                         String action, String generationId) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(), action,
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, PRODUCER);
    }

    private static Map<String, Object> scopeEcho(FindUnreferencedRequest request, int effectiveLimit) {
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("linkType", blankToNull(request.linkType()));
        echo.put("kind", blankToNull(request.kind()));
        echo.put("module", blankToNull(request.moduleGlob()));
        echo.put("path", blankToNull(request.pathGlob()));
        echo.put("effectiveLimit", effectiveLimit);
        return echo;
    }

    // ===== input helpers =====

    private static AntPathMatcher matcher(String glob) {
        String value = blankToNull(glob);
        return value == null ? null : new AntPathMatcher(value);
    }

    /** null/blank → default; non-numeric or ≤ 0 → null (the INVALID_LIMIT signal); > cap → clamp. */
    private static Integer parseLimit(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIMIT;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
        if (parsed <= 0) {
            return null;
        }
        return Math.min(parsed, MAX_LIMIT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
