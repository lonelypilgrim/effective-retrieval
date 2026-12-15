package io.effective.retrieval.core.runtime.explain;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.context.EvidenceRefTable;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Feature 182 — the PURE FORMATTER over reused 176 {@code traverse} target-mode output. NO new BFS /
 * path-finding / graph-walk logic: it calls {@link RetrievalService#traverseWithSnapshot} to get BOTH the
 * {@code TraverseResult} AND the ONE generation-pinned {@link GraphSnapshot} the BFS walked, then
 * re-derives each hop's merged {@link Link} from THAT pinned snapshot (R1 must-fix #1), attaches the 178
 * {@link EdgeTypeRegistry} annotation, builds the deduped {@code ev-<n>} evidence packet, and maps honest
 * why-not codes (contracts/why-not-codes.md). See data-model.md mapping rules 1-10.
 */
public final class ExplainRelatedFormatter {

    /** Stable join delimiter for the deterministic path tiebreak (not user-visible). */
    private static final String SEP = "\u0001";

    /** 180 canonical confidence-mix key order. */
    private static final List<String> MIX_ORDER = List.of("EXACT", "INFERRED", "HEURISTIC", "MANUAL");

    private final RetrievalService service;
    private final EdgeTypeRegistry edgeTypeRegistry;

    public ExplainRelatedFormatter(RetrievalService service, EdgeTypeRegistry edgeTypeRegistry) {
        this.service = Objects.requireNonNull(service, "service");
        this.edgeTypeRegistry = edgeTypeRegistry; // nullable: absent registry -> registryMiss unless manual.
    }

    /**
     * Sentinel thrown for blank {@code from}/{@code to} so the caller surfaces an invalid-parameters
     * ERROR (NOT a why-not), mapping the real {@code traverse.invalid_artifact_id} (FR-011).
     */
    public static final class InvalidInputException extends RuntimeException {
        public InvalidInputException(String message) {
            super(message);
        }
    }

    /** Format the any-to-any (target-mode) proof trace for {@code from->to} (data-model.md rules 1-10). */
    public ProofTrace formatTargetMode(ExplainRelatedRequest request) {
        return service.readVerified(() -> formatVerified(request));
    }

    private ProofTrace formatVerified(ExplainRelatedRequest request) {
        Objects.requireNonNull(request, "request");
        String from = request.from();
        String to = request.to();
        if (from == null || from.isBlank()) {
            throw new InvalidInputException("from is required");
        }
        if (to == null || to.isBlank()) {
            throw new InvalidInputException("to is required for the target-mode proof trace");
        }
        // Rule 2: self-reference short-circuit BEFORE the traverse call (no snapshot needed).
        if (from.equals(to)) {
            WhyNot whyNot = new WhyNot(WhyNot.SELF_REFERENCE,
                    "from and to are the same artifact; no relation to prove.", from, to,
                    request.maxDepth(), null);
            return new ProofTrace(from, to, null, "SELF", request.style(),
                    List.of(), whyNot, List.of(), false, List.of(), request.allowedLinkTypes());
        }

        // Rule 3: ONE snapshot load + the SAME target-mode BFS as the public traverse().
        RetrievalService.TraverseQuery query = new RetrievalService.TraverseQuery(
                from, to, request.maxDepth(), request.maxPaths(), request.allowedLinkTypes(),
                directionOf(request.direction()));
        RetrievalService.TraverseWithSnapshot withSnapshot = service.traverseWithSnapshot(query);
        RetrievalService.TraverseResult result = withSnapshot.result();
        GraphSnapshot snapshot = withSnapshot.snapshot();
        List<String> diagnostics = result.diagnostics();
        String freshness = result.freshness();
        String generationId = snapshot == null ? null : snapshot.graphGenerationId();

        // Rule 4: freshness short-circuits FIRST (no snapshot loaded -> no exists check).
        if (diagnostics.contains("retrieval.not_indexed")) {
            return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                    new WhyNot(WhyNot.NOT_INDEXED,
                            "The project is not indexed; re-index before explaining relations.",
                            from, to, request.maxDepth(), null));
        }
        // Feature 345 (final review round 3, I3): the demoter guard is what makes it SAFE for traverse to
        // carry retrieval.stale_generation onto a WALKED result. A generation can be both stale and
        // coverage-violating, and FR-035 requires the losing demoter to keep its diagnostic; but this
        // short-circuit fires BEFORE the path list is even looked at, so an unguarded staleness code
        // would convert a completed walk into a freshness why-not and would rank staleness ABOVE the
        // coverage verdict that outranks it in FR-035's total order. Both would be F1 masking under a
        // second name. A generation whose ONLY demoter is staleness is untouched.
        if (diagnostics.contains("retrieval.stale_generation")
                && !StructuralPlausibilityRegistry.demotesToInvalidByCode(diagnostics)) {
            return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                    new WhyNot(WhyNot.STALE_GENERATION,
                            "The index is stale; re-index to refresh the graph before explaining relations.",
                            from, to, request.maxDepth(), null));
        }

        // Rule 5: missing-endpoint existence checks against the PINNED snapshot. Feature 254 (FR-005):
        // when a failing endpoint is a bare overloaded id (≥2 prefix candidates), append the SAME ordered
        // candidate list as traverse (shared CandidateEnumerator); 1 or 0 candidates leave it unchanged.
        // Checked independently per endpoint (from first, then to).
        if (snapshot != null) {
            if (!snapshot.exists(from)) {
                return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                        new WhyNot(WhyNot.MISSING_ENDPOINT,
                                enrichMissingEndpoint("from", from, snapshot),
                                from, to, request.maxDepth(), null));
            }
            if (!snapshot.exists(to)) {
                return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                        new WhyNot(WhyNot.MISSING_ENDPOINT,
                                enrichMissingEndpoint("to", to, snapshot),
                                from, to, request.maxDepth(), null));
            }
        }

        // Rule 6: empty paths -> search_budget_exhausted (real diag) else INFER no_path_within_bounds.
        if (result.paths().isEmpty()) {
            if (diagnostics.contains("trace.search_budget_exhausted")) {
                return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                        new WhyNot(WhyNot.SEARCH_BUDGET_EXHAUSTED,
                                "The search budget was exhausted before a path was found; lower maxDepth or "
                                        + "filter link types and retry.",
                                from, to, request.maxDepth(), Boolean.TRUE));
            }
            // Feature 337 (FR-003): NO_PATH_WITHIN_BOUNDS asserts something about the GRAPH — that no
            // path exists within these bounds. On an implausible generation the edges may simply be
            // gone, so that assertion is unfounded and is replaced by one about the INDEX. The traverse
            // read model already carries the code through on the walked result (D7), so no extra
            // plumbing is needed here.
            // Feature 345 (F1a): this is the List<String> shape — it tests a list of CODES and never
            // calls the List<Diagnostic> predicate, so a Diagnostic-only widen would leave this surface
            // behind while every other one passed. The reason code stays the same; only the sentence
            // changes, because the two causes are different facts about the generation.
            // Feature 345 (final review round 3, C1): the message is BUILT FROM the diagnostics actually
            // present, never chosen by a code. index.coverage_violation carries two different facts
            // (FR-014 "an extractor's run failed" and FR-015 "the generation published nothing"), and the
            // sentence that used to sit here was written for FR-015 and emitted verbatim for FR-014 — the
            // only kind that reproduces in the wild. It also carried no census figure, which FR-033
            // requires of exactly this message. Both are fixed by reading the Diagnostic instead of the
            // code: it states its own kind and its own numerator/denominator at construction time.
            if (StructuralPlausibilityRegistry.absenceUnreliableByCode(diagnostics)) {
                return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                        new WhyNot(WhyNot.ABSENCE_NOT_TRUSTWORTHY,
                                absenceUnreliableMessage(), from, to, request.maxDepth(), null));
            }
            return whyNotTrace(request, from, to, generationId, freshness, diagnostics,
                    new WhyNot(WhyNot.NO_PATH_WITHIN_BOUNDS,
                            request.allowedLinkTypes().isEmpty()
                                    ? "No path connects from and to within the searched depth bound; widen maxDepth "
                                    + "or check the ids." + directionalHint(request.direction())
                                    : "No path within allowedLinkTypes and the searched depth. Check the scope, "
                                    + "depth and ids." + directionalHint(request.direction()),
                            from, to, request.maxDepth(), null));
        }

        // Rules 7-9: build proof paths from the pinned snapshot, dedup evidence, sort deterministically.
        EvidenceRefTable table = new EvidenceRefTable(false);
        List<ProofPath> paths = new ArrayList<>();
        for (RetrievalService.TraversePath tp : result.paths()) {
            paths.add(buildPath(tp, snapshot, table));
        }
        paths.sort(PATH_ORDER);
        List<EvidenceRecord> packet = table.records();
        return new ProofTrace(from, to, generationId, freshness, request.style(),
                paths, null, packet, result.truncated(), diagnostics, request.allowedLinkTypes());
    }

    /**
     * Feature 345 (final review round 3, C1) — the ABSENCE_NOT_TRUSTWORTHY sentence for THIS generation.
     *
     * <p>The arm above is selected by the result's CODE list (the shape this surface has); the wording
     * comes from the served status, which is where the {@link io.effective.retrieval.core.api.model.Diagnostic}
     * objects — and therefore the violation kind and the census figure — actually live.
     *
     * <p>The fallback is not decoration. The arm and the message read the generation at two different
     * instants, so a re-index landing between them can leave the codes saying "unreliable" while the
     * status no longer carries the diagnostic. Inventing a kind there is how the defect this replaces was
     * born, so the fallback states only what is still known to be true and names no kind at all.
     */
    private String absenceUnreliableMessage() {
        String message = StructuralPlausibilityRegistry.absenceUnreliableMessage(
                service.status().diagnostics(),
                "An empty result therefore cannot be read as 'no path exists'.");
        return message != null ? message
                : "This generation carries a verdict that makes an absence claim untrustworthy, so an "
                        + "empty result cannot be read as 'no path exists'. Re-index before concluding "
                        + "anything is absent.";
    }

    private ProofPath buildPath(RetrievalService.TraversePath tp, GraphSnapshot snapshot,
                                EvidenceRefTable table) {
        List<String> ids = tp.artifactIds();
        List<String> types = tp.linkTypes();
        List<ProofHop> hops = new ArrayList<>();
        List<String> bands = new ArrayList<>();
        Map<String, Integer> mix = newMix();
        // Feature 529: the projection of the walker the explained service traverses with (the factory's one).
        LinkFieldProjection projection = service.linkFieldProjection();
        // Feature 530 (D2): the links the walk crossed, parallel to linkTypes. Empty only on a path built by a
        // back-compat constructor (tests), which keeps the forward re-derivation below byte for byte.
        List<Link> crossed = tp.crossedLinks();
        if (!crossed.isEmpty() && crossed.size() != types.size()) {
            throw new IllegalStateException("TraversePath.crossedLinks has " + crossed.size()
                    + " links for " + types.size() + " link types; the walk must carry one link per hop");
        }
        for (int i = 0; i < types.size(); i++) {
            String sourceId = ids.get(i);
            String targetId = ids.get(i + 1);
            String linkType = types.get(i);
            Link link = !crossed.isEmpty() ? crossed.get(i)
                    : snapshot == null ? null : uniqueHopLink(snapshot, sourceId, linkType, targetId);
            if (!crossed.isEmpty() && !joins(link, sourceId, linkType, targetId)) {
                throw new IllegalStateException("TraversePath.crossedLinks[" + i + "] is not a " + linkType
                        + " link between the hop's two artifacts; the walk must carry the link it crossed");
            }
            // Feature 530 (FR-002): the hop was crossed against its link's stored direction.
            boolean reversed = link != null && !link.sourceId().equals(sourceId);
            String band;
            List<String> refs = new ArrayList<>();
            // Feature 343 (FR-008): echoed, never filtered. Null on a non-`calls` hop, on an unlabelled
            // `calls` hop, and on the defensive link==null branch below.
            String invocationForm = null;
            String targetResolution = null;
            List<String> linkSites = null;
            Map<String, Object> linkFields = null;
            if (link != null) {
                band = link.confidence().name();
                invocationForm = hopField(link, FIELD_INVOCATION_FORM);
                targetResolution = hopField(link, FIELD_TARGET_RESOLUTION);
                linkSites = DefaultWalkPolicy.sitesOf(link); // Feature 490 (R6)
                linkFields = projection.project(link); // Feature 529: the hop link's served fields
                for (Evidence ev : link.evidence()) {
                    // Feature 530 (FR-005): attributed to the link's source, as the forward proof attributes it.
                    String ref = table.intern(link.sourceId(), ev);
                    if (ref != null) {
                        refs.add(ref);
                    }
                }
            } else {
                // Defensive (R1 edge note): a hop Link absent on the PINNED snapshot - should be
                // impossible at a fixed generation. Honest absence: empty refs, no fabricated record.
                band = "HEURISTIC";
            }
            bands.add(band);
            mix.merge(band, 1, Integer::sum);
            EdgeAnnotation annotation = annotate(linkType);
            hops.add(new ProofHop(sourceId, linkType, targetId, band,
                    annotation.description(), annotation.confidenceClass(), annotation.registryMiss(), refs,
                    invocationForm, targetResolution, linkSites, linkFields, reversed));
        }
        String aggregateBand = ConfidenceBands.weakest(bands);
        return new ProofPath(hops, tp.hopCount(), aggregateBand, mix, tp.totalConfidence());
    }

    private record EdgeAnnotation(String description, String confidenceClass, boolean registryMiss) {}

    private EdgeAnnotation annotate(String linkType) {
        Optional<EdgeTypeDescriptor> descriptor = edgeTypeRegistry == null
                ? Optional.empty()
                : edgeTypeRegistry.lookup(linkType);
        if (descriptor.isPresent()) {
            EdgeTypeDescriptor d = descriptor.get();
            return new EdgeAnnotation(d.description(), d.confidenceClass(), false);
        }
        boolean manual = linkType != null && linkType.startsWith(EdgeTypeRegistry.MANUAL_PREFIX);
        // FR-009: manual.* is registry-known by contract -> not a registry miss; raw type kept either way.
        return new EdgeAnnotation(null, null, !manual);
    }

    /**
     * Feature 254 (FR-005): the honest {@code MISSING_ENDPOINT} message, enriched with the ordered
     * candidate-id list (shared {@link CandidateEnumerator}, FR-004 order + {@code ", "} delim) ONLY when
     * the endpoint is a bare overloaded id with ≥2 prefix candidates. Exactly 1 or 0 candidates leave the
     * message unchanged (the honest missing-endpoint message stands). Reuses the existing reason —
     * no parallel classifier (RC-001).
     */
    private static String enrichMissingEndpoint(String endpoint, String id, GraphSnapshot snapshot) {
        String base = endpoint + " artifact '" + id + "' does not exist in the index; fix the id or re-index.";
        List<String> candidates = CandidateEnumerator.candidates(snapshot, id);
        if (candidates.size() >= 2) {
            return base + " Candidate ids: " + String.join(", ", candidates);
        }
        return base;
    }

    /**
     * Feature 254 (FR-006/FR-007): the advisory {@code direction:both} retry hint, appended to the
     * {@code NO_PATH_WITHIN_BOUNDS} message ONLY when the search was directional (FORWARD or REVERSE).
     * Never when BOTH (the both-retry was already performed). Advisory — deliberately not gated on
     * confirming an alternate-direction path exists (accepted false-positive). Default stays FORWARD.
     */
    private static String directionalHint(String direction) {
        RetrievalService.TraverseDirection dir = directionOf(direction);
        if (dir == RetrievalService.TraverseDirection.BOTH) {
            return "";
        }
        return " Searched " + dir.name() + " only — an alternate-direction edge MAY exist; "
                + "retry with direction:both.";
    }

    private ProofTrace whyNotTrace(ExplainRelatedRequest request, String from, String to,
                                   String generationId, String freshness, List<String> diagnostics,
                                   WhyNot whyNot) {
        return new ProofTrace(from, to, generationId, freshness, request.style(),
                List.of(), whyNot, List.of(), false, diagnostics, request.allowedLinkTypes());
    }

    /** Feature 343: the plugin-owned {@code Link.fields} key carrying the invocation form. */
    static final String FIELD_INVOCATION_FORM = "invocationForm";
    /** Feature 343: the plugin-owned {@code Link.fields} key carrying the must/may band. */
    static final String FIELD_TARGET_RESOLUTION = "targetResolution";

    /** Feature 343: a hop's facet label verbatim, or null when the key is absent or blank. */
    private static String hopField(Link link, String key) {
        Object value = link.fields() == null ? null : link.fields().get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        return String.valueOf(value).trim();
    }

    /**
     * The FORWARD-ONLY fallback (feature 530): re-derive the unique merged {@link Link} for a hop from the
     * PINNED snapshot: {@code linksFrom(sourceId)} filtered by {@code type==linkType && targetId==targetId}.
     * The {@code sourceId|type|targetId} dedup key guarantees AT MOST one merged Link (R1). Returns
     * {@code null} when no such link exists on the snapshot (defensive honest-absence). It cannot see a link
     * crossed against its direction, nor tell antiparallel twins apart, so {@code buildPath} uses it only for
     * a path that carries no {@code crossedLinks} (one built by a back-compat constructor).
     */
    /** Feature 530: the carried link has the hop's type and joins its two artifacts, in either direction. */
    private static boolean joins(Link link, String a, String linkType, String b) {
        return link.type().equals(linkType) && (link.sourceId().equals(a) && link.targetId().equals(b)
                || link.sourceId().equals(b) && link.targetId().equals(a));
    }

    public static Link uniqueHopLink(GraphSnapshot snapshot, String sourceId, String linkType, String targetId) {
        for (Link link : snapshot.linksFrom(sourceId)) {
            if (link.type().equals(linkType) && link.targetId().equals(targetId)) {
                return link;
            }
        }
        return null;
    }

    private static Map<String, Integer> newMix() {
        Map<String, Integer> mix = new LinkedHashMap<>();
        for (String band : MIX_ORDER) {
            mix.put(band, 0);
        }
        return mix;
    }

    private static RetrievalService.TraverseDirection directionOf(String direction) {
        if (direction == null) {
            return RetrievalService.TraverseDirection.FORWARD;
        }
        return switch (direction.toLowerCase(java.util.Locale.ROOT)) {
            case "reverse" -> RetrievalService.TraverseDirection.REVERSE;
            case "both" -> RetrievalService.TraverseDirection.BOTH;
            default -> RetrievalService.TraverseDirection.FORWARD;
        };
    }

    /**
     * Deterministic path ordering (R6): shortest hop count first, then a canonical stable tiebreak on the
     * joined edge-type sequence, then the joined target-id sequence.
     */
    private static final Comparator<ProofPath> PATH_ORDER = Comparator
            .comparingInt(ProofPath::pathLength)
            .thenComparing(ExplainRelatedFormatter::joinEdgeTypes)
            .thenComparing(ExplainRelatedFormatter::joinTargetIds);

    private static String joinEdgeTypes(ProofPath p) {
        StringBuilder sb = new StringBuilder();
        for (ProofHop hop : p.hops()) {
            sb.append(hop.linkType()).append(SEP);
        }
        return sb.toString();
    }

    private static String joinTargetIds(ProofPath p) {
        StringBuilder sb = new StringBuilder();
        for (ProofHop hop : p.hops()) {
            sb.append(hop.targetId()).append(SEP);
        }
        return sb.toString();
    }
}
