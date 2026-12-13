package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 180 — the deterministic, LLM-free orchestration pipeline behind {@code assemble_related_context}.
 *
 * <p>intent → seed discovery (REUSE search) → bounded ≤2-hop expansion (REUSE graph adjacency) under
 * {@link RelatedExpansionPolicy} → {@link RelatedContextScorer} (structural seed-floor) → relationship-path
 * extraction → {@link EvidenceRefTable} (dedup) → {@link RelatedContextPacker} (omitted accounting) →
 * {@link RelatedContextHintPlanner} + {@link RelatedContextSummary}.
 *
 * <p>Collaborators are injected so the pipeline is unit-testable without an MCP server. The real wiring lives
 * in {@code RetrievalService.assembleRelatedContext}.
 */
public final class RelatedContextAssembler {

    /**
     * Search the typed/source phases for seed discovery (REUSE {@code RetrievalService.searchArtifacts}).
     *
     * <p><b>Feature 335 — the enforceability invariant: this port carries only narrowing the search can
     * actually enforce.</b> {@code allowedKinds} crosses it because the shared search path applies a kind
     * inclusion set as a non-scoring {@code FILTER} clause. The request's {@code excludedKinds} deliberately
     * does <b>not</b> cross it, because no kind-<i>exclusion</i> control exists on that path
     * ({@code QueryFilters}' only negative field, {@code prohibitedTokens}, gates analyzer-tokenized text,
     * not kinds); exclusion is applied by the caller during seed selection instead.
     *
     * <p>That asymmetry is encoded in the signature on purpose. If both sets crossed the port an
     * implementation could honour one and silently drop the other — which is the exact defect class this
     * feature removes: the previous signature declared {@code maxResults}, the caller computed it
     * deliberately, and the sole implementation dropped it on the floor.
     *
     * @param allowedKinds an artifact-kind INCLUSION set the implementation MUST apply to the search itself,
     *                     not to its result. Empty means no kind narrowing, and MUST be byte-identical to
     *                     the pre-335 behaviour at the same arity.
     */
    public interface SearchPort {
        SeedSearchHits search(String query, int maxResults, Set<String> allowedKinds);
    }

    /**
     * Feature 336 — what the seed search returns, once the shared BM25 suppression policy (features 133
     * and 296) runs on this path the way it already runs on every served agent surface.
     *
     * <p><b>Why the return side had to widen at all.</b> The packet must disclose that its anchors were
     * filtered (FR-014) and must not claim "no typed seed matched" when matches were dropped (FR-015).
     * Deciding the latter needs the <i>selectable</i> three-seed prefix on both sides of the policy —
     * and selectable means <i>resolves in this snapshot</i> and <i>is not an {@code excludedKinds}
     * kind</i>, two facts that live here in the assembler and nowhere in the seed-port implementation.
     * So the implementation cannot compute the predicate, and the assembler cannot either unless it is
     * handed the pre-policy order. Hence this record rather than a bare list.
     *
     * <p><b>The 335 enforceability invariant applies per field.</b> The port carries only facts the sole
     * production implementation actually delivers and a test actually asserts — a declared field the
     * implementation then drops is exactly the defect 335 removed, where {@code maxResults} was declared
     * and thrown away.
     *
     * @param postPolicyHits the rows the seed loop iterates: the policy's output, then windowed to
     *                       {@code maxResults}. Never longer than {@code maxResults}.
     * @param prePolicyHits  the same fetch windowed to {@code maxResults} <b>without</b> the policy —
     *                       byte-for-byte the list the pre-336 build served. It is the counterfactual for
     *                       the FR-016 comparison, never a second seed source. Windowed deliberately: the
     *                       candidate fetch is <b>not</b> bounded by {@code bm25MaxCandidates} (that caps
     *                       only the BM25 phase), and comparing against an unwindowed list would claim a
     *                       pre-policy seed the old build could never have anchored on.
     * @param droppedCount   how many rows feature 133 dropped. Zero on a pure 296 reorder.
     * @param roleDemotionReordered whether feature 296 <b>reordered</b> the list — not whether it ran.
     *                       A demotion that leaves the order alone moves no anchor, so it is not material
     *                       here, and the name says the predicate rather than the mechanism.
     */
    public record SeedSearchHits(
            List<RankedResult> postPolicyHits,
            List<RankedResult> prePolicyHits,
            int droppedCount,
            boolean roleDemotionReordered,
            /**
             * Feature 385: the query-shape bounds applied while building the seed query, or empty when
             * none fired. This is the channel that carries a bound from query construction to the
             * packet's completeness block on the one surface where the defect is live in production.
             */
            List<io.effective.retrieval.core.api.model.QueryBound> queryBounds) {

        public SeedSearchHits {
            postPolicyHits = List.copyOf(postPolicyHits == null ? List.of() : postPolicyHits);
            prePolicyHits = List.copyOf(prePolicyHits == null ? List.of() : prePolicyHits);
            queryBounds = List.copyOf(queryBounds == null ? List.of() : queryBounds);
            if (droppedCount < 0) {
                throw new IllegalArgumentException("droppedCount must be non-negative: " + droppedCount);
            }
        }

        /** Feature 385: prior arity, so no existing construction site moves. */
        public SeedSearchHits(List<RankedResult> postPolicyHits, List<RankedResult> prePolicyHits,
                int droppedCount, boolean roleDemotionReordered) {
            this(postPolicyHits, prePolicyHits, droppedCount, roleDemotionReordered, List.of());
        }

        /**
         * A result in which the policy changed nothing — the FR-004 no-op class. Used by test doubles that
         * are not exercising suppression, so those tests keep asserting what they always asserted.
         */
        public static SeedSearchHits passThrough(List<RankedResult> hits) {
            List<RankedResult> copy = List.copyOf(hits == null ? List.of() : hits);
            return new SeedSearchHits(copy, copy, 0, false);
        }
    }

    /**
     * Feature 396 (FR-004) — the diagnostic code for eligible method resources whose change surface
     * the rank-1 rule did not embed. A constant rather than a literal because the contract is about
     * <b>this code</b> being present exactly once, and a test that spells it out separately can drift.
     */
    public static final String CHANGE_SURFACE_OMITTED = "related.change_surface_omitted";

    /** Build the fix-context WIRE projection for a method subject (= {@code AssembleFixContextTool.toPayload}). */
    public interface FixContextPort {
        Object changeSurface(String subjectId);
    }

    private final SearchPort search;
    private final GraphSnapshot snapshot;
    private final FixContextPort fixContext;
    private final RelatedExpansionPolicy policy;
    private final RelatedContextScorer scorer;
    private final RelatedContextHintPlanner hintPlanner;
    private final RelatedContextPacker packer;
    private final String generationId;
    private final String snapshotId;
    private final String freshness;
    /** Feature 339 — nullable; when absent the completeness block simply omits its posture key. */
    private final io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry;

    public RelatedContextAssembler(SearchPort search, GraphSnapshot snapshot, FixContextPort fixContext,
                                   RelatedExpansionPolicy policy, String generationId, String snapshotId,
                                   String freshness) {
        this(search, snapshot, fixContext, policy, generationId, snapshotId, freshness, null);
    }

    public RelatedContextAssembler(SearchPort search, GraphSnapshot snapshot, FixContextPort fixContext,
                                   RelatedExpansionPolicy policy, String generationId, String snapshotId,
                                   String freshness,
                                   io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        this.edgeTypeRegistry = registry;
        this.search = search;
        this.snapshot = snapshot;
        this.fixContext = fixContext;
        this.policy = policy;
        this.scorer = new RelatedContextScorer();
        this.hintPlanner = new RelatedContextHintPlanner();
        this.packer = new RelatedContextPacker();
        this.generationId = generationId;
        this.snapshotId = snapshotId;
        this.freshness = freshness;
    }

    public RelatedContextResponse assemble(RelatedContextRequest request) {
        List<DiagnosticNote> diagnostics = new ArrayList<>();
        List<UncertaintyNote> uncertainty = new ArrayList<>();

        // 1. Intent (caller override wins; FR-011).
        RelatedIntent intent = request.intent() != null ? request.intent()
                : RelatedIntent.interpret(request.prompt());
        String intentConfidence = request.intent() != null ? "high" : "medium";
        List<String> intentEvidence = new ArrayList<>();
        if (request.intent() != null) {
            intentEvidence.add("caller-override:" + intent.wire());
        } else {
            List<String> matched = RelatedIntent.matchedTokens(request.prompt());
            if (matched.isEmpty()) {
                intentEvidence.add("default:understand");
                intentConfidence = "low";
            } else {
                intentEvidence.addAll(matched);
            }
        }

        Set<String> promptTokens = tokenize(request.prompt());

        // 2. Seed discovery (REUSE search). Supplied seeds resolved by exact id; unresolved → diagnostic+drop.
        List<Artifact> seeds = new ArrayList<>();
        boolean sourceOnly = false;
        if (!request.seedArtifactIds().isEmpty()) {
            for (String id : request.seedArtifactIds()) {
                Optional<Artifact> a = lookup(id);
                if (a.isPresent()) {
                    seeds.add(a.get());
                } else {
                    diagnostics.add(DiagnosticNote.warn("related.unknown_seed",
                            "Seed artifact id not found in the index: " + id));
                }
            }
        }
        boolean seedSearchRan = false;
        Set<String> includeKinds = normalizeKinds(request.allowedKinds());
        Set<String> excludeKinds = normalizeKinds(request.excludedKinds());
        // Declared out here rather than inside the branch because the FR-014 disclosure and the FR-016
        // predicate below both read it, and on the paths where the search never ran (supplied seeds,
        // whitespace-thin prompt, absent port) the empty no-op value is the honest answer for both.
        SeedSearchHits searchHits = SeedSearchHits.passThrough(List.of());
        if (seeds.isEmpty() && !isWhitespaceThin(request.prompt())) {
            // Feature 335: the INCLUSION set crosses the port because the search can enforce it; the
            // EXCLUSION set does not, because no kind-exclusion control exists there (see SearchPort's
            // enforceability invariant). Exclusion is therefore applied below, during seed selection.
            // Feature 336: the port now returns the pre- and post-policy views (see SeedSearchHits). The
            // seed loop iterates postPolicyHits and nothing else; prePolicyHits exists solely for the
            // FR-016 comparison below and is never a second seed source.
            if (search != null) {
                searchHits = search.search(request.prompt(), Math.max(5, request.maxArtifacts()),
                        includeKinds);
            }
            List<RankedResult> hits = searchHits.postPolicyHits();
            seedSearchRan = search != null;
            boolean anyTyped = false;
            for (RankedResult hit : hits) {
                Optional<Artifact> a = lookup(hit.artifactId());
                if (a.isEmpty()) {
                    continue;
                }
                // `anyTyped` records RESOLUTION and is deliberately set BEFORE the exclusion test: a window
                // whose rows all resolved but were all excluded is NOT source-only, and reporting it as such
                // would be a false statement that typed artifacts did not match.
                anyTyped = true;
                if (excludeKinds.contains(a.get().kind())) {
                    continue; // skip and keep scanning — never truncate first and strip afterwards
                }
                seeds.add(a.get());
                if (seeds.size() >= 3) {
                    break; // a small bounded seed set
                }
            }
            if (!hits.isEmpty() && !anyTyped) {
                sourceOnly = true;
            }
        }

        boolean kindNarrowed = seedSearchRan && (!includeKinds.isEmpty() || !excludeKinds.isEmpty());
        if (kindNarrowed) {
            diagnostics.add(DiagnosticNote.info("related.seed_kind_narrowed",
                    narrowingMessage(includeKinds, excludeKinds)));
        }

        // Feature 336 (FR-014): disclose that the seed search was filtered, when it MATERIALLY was.
        // "Materially" means membership or order changed — the two things that can move an anchor. A
        // confidence recap changes neither (selection reads artifactId in rank order, never confidence),
        // and a policy that returned its input unchanged is the FR-004 no-op class; both must stay silent,
        // or the diagnostic becomes a constant and the no-op packets stop being byte-identical.
        boolean listChanged = searchHits.droppedCount() > 0 || searchHits.roleDemotionReordered();
        if (seedSearchRan && listChanged) {
            diagnostics.add(DiagnosticNote.info("related.seed_suppressed",
                    suppressionMessage(searchHits)));
        }

        // Feature 336 (FR-016): did the policy displace something the seed loop would have ACCEPTED?
        // This is a strictly narrower question than FR-014's, and the two must not be collapsed: a drop
        // below the selectable prefix changes the list without costing the packet an anchor. Selectability
        // is decided here and only here, because it needs the snapshot and the request's excludedKinds.
        boolean suppressed = seedSearchRan && !selectablePrefix(searchHits.prePolicyHits(), excludeKinds)
                .equals(selectablePrefix(searchHits.postPolicyHits(), excludeKinds));

        if (seeds.isEmpty()) {
            // Feature 335 (FR-009): under a kind narrowing the honest claim is weaker — typed artifacts may
            // well have matched and been narrowed away, and under EXCLUSION the searched window is itself a
            // bound on the claim. The unconstrained strings are byte-identical to the pre-335 build, which
            // FR-005(a) depends on.
            // "eligible kinds", not "requested kinds": under an exclusion-only constraint the caller
            // requested no kinds at all, so "of the requested kinds" would describe a narrowing that did
            // not happen. "Eligible" is true of inclusion, exclusion, and both.
            // Feature 336 (FR-015): two independent causes, so four cases — enumerated, never ranked. A
            // precedence rule would suppress a cause that genuinely applied, which is the same class of
            // false statement this block exists to remove. The two unsuppressed strings are byte-identical
            // to the pre-336 build, which FR-004 depends on.
            //
            // The suppressed wording says "at least one was removed ... no eligible seed remained" rather
            // than "none survived retrieval suppression", because rows CAN survive the policy and then be
            // discarded for a different reason (an excluded kind, an unresolvable id). "None survived"
            // would be false in exactly that mixed case.
            uncertainty.add(new UncertaintyNote("low_signal",
                    lowSignalUncertainty(kindNarrowed, suppressed), null));
            diagnostics.add(DiagnosticNote.info("related.low_signal",
                    lowSignalDiagnostic(kindNarrowed, suppressed)));
        }
        if (sourceOnly) {
            uncertainty.add(new UncertaintyNote("source_only",
                    "Only raw source matched; packet confidence is lower than a typed anchor.", null));
        }

        // 3. Bounded ≤2-hop expansion under the intent policy.
        Map<String, RelatedContextCandidate> byId = new LinkedHashMap<>();
        for (Artifact seed : seeds) {
            byId.put(seed.id(), new RelatedContextCandidate(seed, true, 0));
        }
        var graph = new RelatedContextGraph(snapshot, policy, scorer, intent);
        graph.expand(byId);

        // kind post-filters (FR-007).
        applyKindFilters(byId, request);

        // match prompt tokens to candidates for lexical scoring + whyRelated.
        for (RelatedContextCandidate c : byId.values()) {
            for (String token : promptTokens) {
                if (matchesToken(c.artifact(), token)) {
                    c.addMatchedToken(token);
                }
            }
        }

        // 4. Score + rank (structural seed-floor).
        List<RelatedContextCandidate> ranked = scorer.rank(new ArrayList<>(byId.values()), intent,
                promptTokens.size());
        if (ranked.size() > request.maxArtifacts()) {
            ranked = ranked.subList(0, request.maxArtifacts());
        }

        // 5. Evidence ref-table (dedup) + ranked resources.
        EvidenceRefTable evidence = new EvidenceRefTable(request.includeSourceSnippets());
        List<RankedResource> resources = new ArrayList<>();
        int rank = 1;
        for (RelatedContextCandidate c : ranked) {
            List<String> refs = new ArrayList<>();
            int evCap = request.maxEvidencePerArtifact();
            int used = 0;
            for (Evidence ev : c.artifact().evidence()) {
                if (used >= evCap) {
                    break;
                }
                String id = evidence.intern(c.artifact().id(), ev);
                if (id != null) {
                    refs.add(id);
                    used++;
                }
            }
            Object changeSurface = maybeChangeSurface(intent, c, resources.isEmpty());
            resources.add(toResource(rank++, c, refs, request.includeRankExplanation(), changeSurface,
                    intent, diagnostics));
        }
        // 6. Relationship-path extraction (REUSE adjacency, cycle-free, bounded).
        List<RelationshipPath> paths = graph.extractRelationships(resources, request, evidence);

        // 7. Follow-up hints + summary.
        Artifact seedArtifact = seeds.isEmpty() ? null : seeds.get(0);
        boolean pathsTruncated = graph.pathsTruncated();
        List<FollowUpHint> hints = hintPlanner.plan(intent, seedArtifact, resources, sourceOnly,
                pathsTruncated, normalize(request.prompt()), id -> lookup(id).orElse(null),
                id -> null, request.followUpHintLimit());
        Summary summary = RelatedContextSummary.build(intent.wire(), resources, paths, evidence.records());

        RelatedContextResponse full = new RelatedContextResponse(
                request.prompt(), intent.wire(), intentConfidence, intentEvidence, generationId, snapshotId,
                freshness, summary, null, resources, paths, evidence.records(), uncertainty, hints,
                OmittedAccount.none(), diagnostics);

        // Feature 501: the posture is folded over every type the walk follows, declared types included.
        var posture = edgeTypeRegistry == null ? null
                : io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold
                        .merge(edgeTypeRegistry, policy.followedTypes(intent));
        var finalizePacket = new RelatedPacketFinalizer(intent == RelatedIntent.MODIFY && fixContext != null,
                posture, searchHits.queryBounds(), graph.bounds(request.maxLinks()));
        return packer.pack(full, request.maxResponseSize(), finalizePacket);
    }

    private void applyKindFilters(Map<String, RelatedContextCandidate> byId, RelatedContextRequest request) {
        if (request.allowedKinds().isEmpty() && request.excludedKinds().isEmpty()) {
            return;
        }
        byId.values().removeIf(c -> {
            if (c.isSeed()) {
                return false; // never drop a seed
            }
            String kind = c.artifact().kind();
            if (!request.allowedKinds().isEmpty() && !request.allowedKinds().contains(kind)) {
                return true;
            }
            return request.excludedKinds().contains(kind);
        });
    }

    private RankedResource toResource(int rank, RelatedContextCandidate c, List<String> refs,
                                      boolean includeRankExplanation, Object changeSurface,
                                      RelatedIntent intent, List<DiagnosticNote> diagnostics) {
        Artifact a = c.artifact();
        List<String> whyRelated = new ArrayList<>();
        if (c.isSeed()) {
            whyRelated.add("Discovered seed matching the prompt.");
        }
        if (!c.matchedPromptTokens().isEmpty()) {
            whyRelated.add("Matches prompt tokens: " + String.join(", ", c.matchedPromptTokens()));
        }
        whyRelated.addAll(c.relationshipReasons());
        if (whyRelated.isEmpty()) {
            whyRelated.add("Reachable within " + c.minHop() + " hop(s) of a seed.");
        }
        List<RankFeature> rankEvidence = null;
        if (includeRankExplanation) {
            rankEvidence = new ArrayList<>();
            for (Map.Entry<String, Long> e : c.scoreFeaturesBp().entrySet()) {
                rankEvidence.add(new RankFeature(e.getKey(), e.getValue()));
            }
        }
        return new RankedResource(rank, a.id(), a.kind(), a.name(), a.qualifiedName(), a.module(),
                a.producer(), c.score(), c.scoreBand(), c.role(), whyRelated, rankEvidence, refs,
                List.of(), changeSurface);
    }

    /**
     * Whether the PRE-396 rule would have embedded a change surface on this candidate: the population
     * feature 396's omission count is taken over. It asks nothing of the port, so counting is free.
     */
    private boolean isEligibleForChangeSurface(RelatedIntent intent, RelatedContextCandidate c) {
        return intent == RelatedIntent.MODIFY && fixContext != null
                && RelatedContextHintPlanner.isMethod(c.artifact());
    }

    /**
     * Feature 396 (ROADMAP #301, FR-001/FR-002) — the change surface is embedded on the RANK-1
     * resource only, and only when rank 1 is itself eligible.
     *
     * <p>{@code isTop} was already computed and passed at the call site when feature 180 shipped, and
     * this method never read it. Feature 180's own {@code research.md} D3 says the fix-context port is
     * called <b>ONCE</b>; the shipped code called it once per method resource — 368 times over the
     * 1,044-row reference run, 304 of them (82.6 %) on resources that were never seeds — and those 44
     * packets spent 86.0 % of that run's query time. Reading the parameter is the whole fix.
     *
     * <p>Narrower than "every method seed" in 2 packets of 1,044, deliberately: {@code seedArtifactIds}
     * is caller-supplied, so a seed-keyed rule cannot bound the port at all, and FR-002 could not be
     * stated. What is not embedded is disclosed by {@code related.change_surface_omitted}, which names
     * {@code assemble_fix_context} and the count.
     */
    private Object maybeChangeSurface(RelatedIntent intent, RelatedContextCandidate c, boolean isTop) {
        if (!isTop || !isEligibleForChangeSurface(intent, c)) {
            return null;
        }
        // embed the fix-context WIRE projection verbatim (FR-043).
        return fixContext.changeSurface(c.artifact().id());
    }

    private Optional<Artifact> lookup(String id) {
        if (snapshot != null) {
            Optional<Artifact> a = snapshot.artifact(id);
            if (a.isPresent()) {
                return a;
            }
        }
        return Optional.empty();
    }

    private boolean matchesToken(Artifact a, String token) {
        // Feature 054 FR-004: graph-derived artifacts carry EMPTY searchableText; lexical matching uses
        // the structural name/qualifiedName only (NOT searchableText). The Lucene seed-discovery phase
        // already does full-text matching upstream.
        return containsIgnoreCase(a.name(), token) || containsIgnoreCase(a.qualifiedName(), token);
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle);
    }

    /**
     * Feature 335: normalize a caller-supplied kind list exactly the way {@code QueryFilters}' compact
     * constructor does — nulls and blanks dropped, values trimmed, duplicates removed, insertion order kept.
     *
     * <p>Mirroring that normalization is what makes default-inertness (FR-005(a)) structural rather than
     * guarded: an empty result is value-equal to {@code QueryFilters.empty()}, which is what
     * {@code RetrievalControls.defaults()} already carries, so no conditional branch is needed at the wiring
     * site and none can rot.
     */
    private static Set<String> normalizeKinds(List<String> kinds) {
        if (kinds == null || kinds.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String kind : kinds) {
            if (kind != null && !kind.isBlank()) {
                cleaned.add(kind.trim());
            }
        }
        return cleaned;
    }

    /**
     * Feature 335 (FR-008): attribute each kind to the stage that actually enforced it.
     *
     * <p>The exclusion sentence appears ONLY when {@code excludedKinds} is in force — telling a caller who
     * supplied only {@code allowedKinds} about an exclusion stage that never ran would be a false statement
     * about the run. Kinds are rendered sorted so the message is deterministic regardless of the order the
     * caller listed them.
     */
    private static String narrowingMessage(Set<String> includeKinds, Set<String> excludeKinds) {
        StringBuilder message = new StringBuilder();
        if (!includeKinds.isEmpty()) {
            message.append("Seed discovery was narrowed inside the search to kinds: ")
                    .append(joinSorted(includeKinds)).append('.');
        } else {
            message.append("Seed discovery ran unnarrowed;");
        }
        if (!excludeKinds.isEmpty()) {
            message.append(includeKinds.isEmpty() ? " kinds " : " Kinds ")
                    .append(joinSorted(excludeKinds))
                    .append(" were then excluded from the discovered seeds")
                    .append(includeKinds.isEmpty() ? "." : " after the search.")
                    .append(" The search offers no kind-exclusion control, so a window in which every row is"
                            + " an excluded kind yields no seed even when an eligible artifact ranks below"
                            + " it.");
        }
        return message.toString();
    }

    /**
     * Feature 336 (FR-016): the artifact ids the seed loop would accept from {@code rows} — the first ≤3
     * that resolve in this snapshot and are not an excluded kind. Computed on the pre- and post-policy
     * views of the SAME fetch, at the same window width, so the comparison answers exactly one question:
     * did applying the policy displace something that would otherwise have anchored the packet?
     *
     * <p>Deliberately not a second run of the assembler. It is the seed loop's selection rule and nothing
     * else — no expansion, no scoring, no packing.
     */
    private List<String> selectablePrefix(List<RankedResult> rows, Set<String> excludeKinds) {
        List<String> selectable = new ArrayList<>();
        for (RankedResult row : rows) {
            Optional<Artifact> artifact = lookup(row.artifactId());
            if (artifact.isEmpty() || excludeKinds.contains(artifact.get().kind())) {
                continue;
            }
            selectable.add(row.artifactId());
            if (selectable.size() >= 3) {
                break;
            }
        }
        return selectable;
    }

    /**
     * Feature 336 (FR-014): what the suppression actually did, in terms a test can assert exactly. Both
     * quantities always appear — a message that reported only the arm that fired would be unable to
     * distinguish "133 dropped rows" from "296 reordered them", which is the distinction the predicate
     * exists to preserve. No plural branch: determinism beats grammar in an asserted string.
     */
    private static String suppressionMessage(SeedSearchHits hits) {
        return "Seed discovery applied retrieval suppression: 133 dropped " + hits.droppedCount()
                + " rows; 296 role demotion "
                + (hits.roleDemotionReordered() ? "reordered the list" : "did not reorder the list") + ".";
    }

    /** Feature 336 (FR-015): the empty-packet uncertainty note for each of the four cause combinations. */
    private static String lowSignalUncertainty(boolean kindNarrowed, boolean suppressed) {
        if (suppressed && kindNarrowed) {
            return "Typed artifacts matched and at least one of the eligible kinds was removed by retrieval"
                    + " suppression within the searched window; no eligible seed remained; packet is empty"
                    + " or near-empty.";
        }
        if (suppressed) {
            return "Typed artifacts matched the prompt and at least one was removed by retrieval"
                    + " suppression; no eligible seed remained; packet is empty or near-empty.";
        }
        if (kindNarrowed) {
            return "No typed seed of the eligible kinds matched the prompt within the searched window; "
                    + "packet is empty or near-empty.";
        }
        return "No typed seed matched the prompt; packet is empty or near-empty.";
    }

    /** Feature 336 (FR-015): the empty-packet diagnostic message for each of the four combinations. */
    private static String lowSignalDiagnostic(boolean kindNarrowed, boolean suppressed) {
        if (suppressed && kindNarrowed) {
            return "Typed artifacts matched and at least one of the eligible kinds was removed by retrieval"
                    + " suppression within the searched window; no eligible seed remained. Returning an"
                    + " honest empty packet. The narrowing is described in related.seed_kind_narrowed. The"
                    + " suppression is described in related.seed_suppressed.";
        }
        if (suppressed) {
            return "Typed artifacts matched the prompt and at least one was removed by retrieval"
                    + " suppression; no eligible seed remained. Returning an honest empty packet. The"
                    + " suppression is described in related.seed_suppressed.";
        }
        if (kindNarrowed) {
            return "No typed artifact matched under the kind narrowing in force; returning an honest "
                    + "empty packet. The narrowing is described in related.seed_kind_narrowed.";
        }
        return "No typed artifact matched; returning an honest empty packet.";
    }

    private static String joinSorted(Set<String> values) {
        return String.join(", ", new java.util.TreeSet<>(values));
    }

    private static Set<String> tokenize(String prompt) {
        Set<String> tokens = new LinkedHashSet<>();
        if (prompt == null) {
            return tokens;
        }
        for (String raw : prompt.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() >= 3) {
                tokens.add(raw);
            }
        }
        return tokens;
    }

    private static String normalize(String prompt) {
        return prompt == null ? "" : prompt.trim();
    }

    private static boolean isWhitespaceThin(String prompt) {
        return prompt == null || prompt.trim().length() < 2;
    }
}
