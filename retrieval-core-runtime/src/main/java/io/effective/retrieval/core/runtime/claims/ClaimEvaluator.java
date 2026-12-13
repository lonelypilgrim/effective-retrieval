package io.effective.retrieval.core.runtime.claims;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Feature 321 (T011): the deterministic, model-free claim engine — lifted from feature 215's
 * package-private {@code ...runtime.review.ClaimChecker} into its own core package so the new
 * {@code check_facts} surface does not depend on the review packet (research D2).
 *
 * <p><strong>NO MODEL touches a verdict, ever.</strong> That was 215's founding property and it is
 * the reason this surface is worth having: the external evidence is that a deterministic verifier
 * roughly halves hallucination while self-critique does nothing at all.
 *
 * <p><strong>Section discipline.</strong> The three INHERITED predicates below keep feature 215's
 * exact logic and are segregated in their own section. The review packet's byte-identity (FR-022)
 * rests on them, and this class accretes four more predicates in T024 plus behavior in T032/T036 —
 * so the inherited code stays visibly separate rather than being refactored together with the new.
 */
public final class ClaimEvaluator {

    static final String CALLS = "calls";
    // Feature 493 (FR-007-FR-011, research R12): type-reference links are read by the core-owned sites facet
    // (LinkFacetFields), never by a plugin link type; the supertype links they omit are read by type.
    static final String EXTENDS = "extends";
    static final String IMPLEMENTS = "implements";
    static final String DECLARES = "declares";


    private GraphSnapshot cachedFor;
    private ClaimSubjectResolver cachedResolver;

    /**
     * Evaluate one claim, resolving its references first. The resolver is memoized on the snapshot
     * instance so a 50-claim batch indexes 42,000 artifacts once rather than fifty times.
     */
    public ClaimResult evaluate(GraphSnapshot snapshot, EdgeTypeRegistry registry,
                                ModuleCycleOracle cycles, FactClaim claim) {
        return evaluate(resolverFor(snapshot), snapshot, registry, cycles, claim);
    }

    /** The per-snapshot resolver, built once: a 50-claim batch must not walk 42,000 artifacts fifty times. */
    private ClaimSubjectResolver resolverFor(GraphSnapshot snapshot) {
        if (cachedResolver == null || cachedFor != snapshot) {
            cachedFor = snapshot;
            cachedResolver = new ClaimSubjectResolver(snapshot);
        }
        return cachedResolver;
    }

    /** Batch entry point: the caller owns the resolver so it is built once per snapshot. */
    public ClaimResult evaluate(ClaimSubjectResolver resolver, GraphSnapshot snapshot,
                                EdgeTypeRegistry registry, ModuleCycleOracle cycles, FactClaim claim) {
        return withNearestCandidates(resolver, claim, evaluateClaim(resolver, snapshot, registry, cycles, claim));
    }

    /**
     * Feature 496 (FR-007, plan D4): the one place candidates are attached. A SUBJECT_NOT_FOUND names the nearest real
     * references for whichever reference failed: the subject when its echo is unresolved, else the object. Every other
     * field of the result is left exactly as the predicate built it (FR-003). {@link #evaluateInherited}, which the 215
     * legacy adapter calls directly, does not pass through here, so its output cannot change (FR-009).
     */
    private static ClaimResult withNearestCandidates(ClaimSubjectResolver resolver, FactClaim claim, ClaimResult r) {
        if (r.verdict() != ClaimVerdict.SUBJECT_NOT_FOUND) {
            return r;
        }
        ClaimReference failed = r.subject() == null || !r.subject().isResolved() ? claim.subject() : claim.object();
        if (failed == null) {
            return r; // defensive: no producer emits a not-found with both references resolved
        }
        return r.withCandidates(resolver.candidates().forRef(failed));
    }

    private ClaimResult evaluateClaim(ClaimSubjectResolver resolver, GraphSnapshot snapshot,
                                      EdgeTypeRegistry registry, ModuleCycleOracle cycles, FactClaim claim) {
        Optional<String> malformed = claim.validationError();
        if (malformed.isPresent()) {
            return notRepresentable(claim, claim.subject(), malformed.get());
        }
        ClaimSubjectResolver.Resolved subject = resolver.resolve(claim.subject());
        if (!subject.isResolved()) {
            if (claim.predicate() == ClaimPredicate.EXISTS) {
                return existsNotFound(resolver, claim, subject);
            }
            return absentEndpoint(claim, "subject", claim.subject(),
                    subject.echo(claim.subject(), null), null);
        }
        if (claim.predicate().isInherited()) {
            // 215's engine takes a single resolved id; ambiguity is disclosed on the echoed subject.
            ClaimResult r = evaluateInherited(snapshot, cycles, claim, subject.candidateIds().get(0));
            return new ClaimResult(r.claim(), r.verdict(), r.posture(), r.witnesses(), r.evidence(),
                    r.reason(), subject.echo(claim.subject(), subject.candidateIds().get(0)), null);
        }
        return switch (claim.predicate()) {
            case HAS_KIND -> hasKind(snapshot, claim, subject);
            case LINKS, LINKS_INBOUND -> linkPredicate(resolver, snapshot, registry, claim, subject);
            case REACHES -> reaches(resolver, snapshot, registry, claim, subject);
            case EXISTS -> exists(snapshot, claim, subject);
            default -> notRepresentable(claim, subject.echo(claim.subject(), null),
                    "unsupported predicate " + claim.predicate().token());
        };
    }

    // ===================================================================================
    // NEW PREDICATES (feature 321). Kept separate from the inherited section above.
    // ===================================================================================

    private ClaimResult hasKind(GraphSnapshot snapshot, FactClaim claim,
                                ClaimSubjectResolver.Resolved subject) {
        // Existential: any candidate of the asserted kind confirms. The artifact set is CLOSED for a
        // snapshot, so this predicate has no posture and never takes the not-in-graph branch.
        Set<String> kinds = new LinkedHashSet<>();
        for (String id : subject.candidateIds()) {
            Artifact a = snapshot.artifact(id).orElse(null);
            if (a == null) {
                continue;
            }
            if (claim.kind().equals(a.kind())) {
                return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(a.kind()),
                        evidenceOf(a, "artifact has no evidence records"),
                        id + " has kind " + claim.kind(),
                        subject.echo(claim.subject(), id), null);
            }
            kinds.add(a.kind());
        }
        return new ClaimResult(claim, ClaimVerdict.REFUTED, null, List.copyOf(kinds),
                List.of(ClaimEvidence.structural("kind is artifact metadata; no single source line")),
                "resolves to kind(s) " + kinds + ", not " + claim.kind(),
                subject.echo(claim.subject(), subject.candidateIds().get(0)), null);
    }

    private ClaimResult linkPredicate(ClaimSubjectResolver resolver, GraphSnapshot snapshot,
                                      EdgeTypeRegistry registry, FactClaim claim,
                                      ClaimSubjectResolver.Resolved subject) {
        String type = claim.edgeType();
        if (registry != null && registry.lookup(type).isEmpty()) {
            // Asking about a relation this schema does not have is a different event from that
            // relation not holding here, and an agent must be able to tell them apart.
            return notRepresentable(claim, subject.echo(claim.subject(), null),
                    undeclaredEdgeType(type, registry));
        }
        boolean inbound = claim.predicate() == ClaimPredicate.LINKS_INBOUND;
        Set<String> objects = new LinkedHashSet<>();
        ClaimSubjectResolver.Resolved object = null;
        if (!inbound) {
            object = resolver.resolve(claim.object());
            if (!object.isResolved()) {
                return absentEndpoint(claim, "object", claim.object(),
                        subject.echo(claim.subject(), null), object.echo(claim.object(), null));
            }
            objects.addAll(object.candidateIds());
        }
        // Existential across the candidate cross-product; a negative needs every pair to disagree.
        for (String sid : subject.candidateIds()) {
            for (Link l : inbound ? snapshot.linksTo(sid) : snapshot.linksFrom(sid)) {
                if (!type.equals(l.type())) {
                    continue;
                }
                if (inbound || objects.contains(l.targetId())) {
                    String witness = inbound ? l.sourceId() : l.targetId();
                    return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(witness),
                            evidenceOfLink(l), l.sourceId() + " -" + type + "-> " + l.targetId()
                            + " (" + l.confidence() + ")",
                            subject.echo(claim.subject(), sid),
                            object == null ? null : object.echo(claim.object(), l.targetId()));
                }
            }
        }
        NegativeClaimPosture posture = postureOf(registry, type);
        return new ClaimResult(claim, ClaimVerdict.NOT_IN_GRAPH, posture, List.of(),
                List.of(ClaimEvidence.structural("no matching link; an absence has no witness")),
                negativeReason("no '" + type + "' link found", posture),
                subject.echo(claim.subject(), null),
                object == null ? null : object.echo(claim.object(), null));
    }

    private ClaimResult reaches(ClaimSubjectResolver resolver, GraphSnapshot snapshot,
                                EdgeTypeRegistry registry, FactClaim claim,
                                ClaimSubjectResolver.Resolved subject) {
        for (String t : claim.edgeTypes()) {
            if (registry != null && registry.lookup(t).isEmpty()) {
                return notRepresentable(claim, subject.echo(claim.subject(), null),
                        undeclaredEdgeType(t, registry));
            }
        }
        ClaimSubjectResolver.Resolved object = resolver.resolve(claim.object());
        if (!object.isResolved()) {
            return absentEndpoint(claim, "object", claim.object(),
                    subject.echo(claim.subject(), null), object.echo(claim.object(), null));
        }
        Set<String> targets = new LinkedHashSet<>(object.candidateIds());
        for (String sid : subject.candidateIds()) {
            if (targets.contains(sid)) {
                return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(sid),
                        evidenceOf(snapshot.artifact(sid).orElse(null), "self-reach"),
                        "subject and object are the same artifact: reached at depth 0",
                        subject.echo(claim.subject(), sid), object.echo(claim.object(), sid))
                        .withWitnessPath(List.of()); // Feature 496 (FR-001): depth 0, no hops
            }
        }
        int maxHops = claim.effectiveMaxHops();
        Set<String> types = new LinkedHashSet<>(claim.edgeTypes());
        Set<String> seen = new LinkedHashSet<>(subject.candidateIds());
        Deque<String> frontier = new ArrayDeque<>(subject.candidateIds());
        // Feature 496 (plan D3): the link that FIRST discovered each node. BFS visits in shortest-path order, so the
        // parent chain of the first hit is a shortest path at exactly the reported depth. Subject candidates are
        // never keys, which is where the walk-back stops. Bounded by `seen`.
        Map<String, Link> via = new HashMap<>();
        int visited = 0;
        for (int depth = 1; depth <= maxHops && !frontier.isEmpty(); depth++) {
            Deque<String> next = new ArrayDeque<>();
            while (!frontier.isEmpty()) {
                String node = frontier.poll();
                if (++visited > FactClaim.REACHES_NODE_BUDGET) {
                    return new ClaimResult(claim, ClaimVerdict.BUDGET_PARTIAL, null, List.of(),
                            List.of(ClaimEvidence.structural("search stopped before closure")),
                            "node budget " + FactClaim.REACHES_NODE_BUDGET + " exhausted at depth "
                                    + depth + "; the answer is UNKNOWN, not negative",
                            subject.echo(claim.subject(), null), object.echo(claim.object(), null));
                }
                for (Link l : snapshot.linksFrom(node)) {
                    if (!types.isEmpty() && !types.contains(l.type())) {
                        continue;
                    }
                    // Feature 490 (W4): with no edgeTypes, a default-excluded link proves no reachability.
                    if (types.isEmpty() && !DefaultWalkPolicy.counts(l, false)) {
                        continue;
                    }
                    String t = l.targetId();
                    if (targets.contains(t)) {
                        return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(t),
                                evidenceOfLink(l), "reached at depth " + depth + " via " + l.type(),
                                subject.echo(claim.subject(), null), object.echo(claim.object(), t))
                                .withWitnessPath(witnessPath(via, l));
                    }
                    if (seen.add(t)) {
                        via.put(t, l);
                        next.add(t);
                    }
                }
            }
            frontier = next;
        }
        // A path crosses many relations, so the weakest link governs: never a closed-world claim.
        return new ClaimResult(claim, ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN, List.of(),
                List.of(ClaimEvidence.structural("no path found; an absence has no witness")),
                negativeReason("no path within " + maxHops + " hop(s) after visiting " + visited
                        + " node(s)", NegativeClaimPosture.OPEN),
                subject.echo(claim.subject(), null), object.echo(claim.object(), null));
    }

    /** Feature 496 (FR-001): walk the first-discovery links back from the confirming link {@code last}. */
    private static List<WitnessHop> witnessPath(Map<String, Link> via, Link last) {
        Deque<WitnessHop> hops = new ArrayDeque<>();
        Link l = last;
        while (l != null) {
            hops.addFirst(new WitnessHop(l.sourceId(), l.targetId(), l.type(), evidenceOfLink(l).getFirst()));
            l = via.get(l.sourceId());
        }
        return List.copyOf(hops);
    }

    /**
     * Feature 496 (FR-004): the subject resolved, so it exists. Existential like every 321 predicate: witnesses are all
     * resolved ids (sorted by the resolver), evidence is the first one's, and the echo discloses any ambiguity.
     */
    private static ClaimResult exists(GraphSnapshot snapshot, FactClaim claim, ClaimSubjectResolver.Resolved subject) {
        List<String> ids = subject.candidateIds();
        String first = ids.getFirst();
        return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, ids,
                evidenceOf(snapshot.artifact(first).orElse(null), "artifact has no evidence records"),
                "resolves to " + ids.size() + " artifact(s)", subject.echo(claim.subject(), first), null);
    }

    /**
     * Feature 496 (FR-006): an unresolved {@code exists} subject. The verdict and shape are {@link #absentEndpoint}'s;
     * when the subject is a member form whose owner declares indexed members, the reason says so, because only
     * declared members are indexed for an owner (inherited, generated and unindexed ones are not checked). Never
     * NOT_IN_GRAPH: that verdict means the subject exists and a relation is missing. Candidates are attached by
     * {@link #withNearestCandidates}, like every other not-found.
     */
    private static ClaimResult existsNotFound(ClaimSubjectResolver resolver, FactClaim claim,
                                              ClaimSubjectResolver.Resolved subject) {
        String absent = "subject '" + claim.subject().ref() + "' is absent from the index";
        String reason = resolver.candidates().declaringOwner(claim.subject())
                .map(owner -> absent + "; owner '" + owner + "' resolved, but only members declared on it are "
                        + "indexed, so inherited, generated or unindexed members are not checked")
                .orElse(absent);
        return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural(reason)), reason, subject.echo(claim.subject(), null), null);
    }

    // ===== shared construction for the new predicates =====

    private static NegativeClaimPosture postureOf(EdgeTypeRegistry registry, String type) {
        if (registry == null) {
            return NegativeClaimPosture.defaultPosture();
        }
        return registry.lookup(type)
                .map(d -> d.negativeClaimPosture())
                .orElse(NegativeClaimPosture.defaultPosture());
    }

    /** An OPEN negative must SAY it licenses nothing rather than leaving the reader to infer it. */
    private static String negativeReason(String what, NegativeClaimPosture posture) {
        return posture == NegativeClaimPosture.CLOSED
                ? what + "; this relation is declared complete, so absence means absence"
                : what + "; this relation does not claim completeness, so absence licenses nothing";
    }

    private static List<ClaimEvidence> evidenceOf(Artifact a, String whyNone) {
        if (a != null && a.evidence() != null) {
            for (io.effective.retrieval.core.api.model.Evidence e : a.evidence()) {
                if (e.sourcePath() != null && e.lineStart() != null && e.lineEnd() != null) {
                    return List.of(ClaimEvidence.source(e.producer(), e.sourcePath(),
                            e.lineStart(), e.lineEnd()));
                }
            }
        }
        return List.of(ClaimEvidence.structural("no single source line: " + whyNone));
    }

    private static List<ClaimEvidence> evidenceOfLink(Link l) {
        if (l.evidence() != null) {
            for (io.effective.retrieval.core.api.model.Evidence e : l.evidence()) {
                if (e.sourcePath() != null && e.lineStart() != null && e.lineEnd() != null) {
                    return List.of(ClaimEvidence.source(e.producer(), e.sourcePath(),
                            e.lineStart(), e.lineEnd()));
                }
            }
        }
        return List.of(ClaimEvidence.structural("link carries no source location"));
    }

    /**
     * Feature 321 (T032 / FR-014): an endpoint that resolved to nothing, named <strong>by role</strong>.
     *
     * <p>{@code links} and {@code reaches} carry two references and either can fail. "'X' is absent
     * from the index" leaves the caller to work out which half of their claim to fix — and when both
     * endpoints are spelled the same (a self-link assertion) the string is genuinely ambiguous rather
     * than merely terse. The structured echo already discloses which reference is
     * {@code UNRESOLVED}; this makes the human-readable reason say the same thing, because the reason
     * is what a caller reads first and often all they read.
     */
    private static ClaimResult absentEndpoint(FactClaim claim, String role, ClaimReference failed,
                                              ClaimReference subjectEcho, ClaimReference objectEcho) {
        String reason = role + " '" + failed.ref() + "' is absent from the index";
        return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural(reason)), reason, subjectEcho, objectEcho);
    }

    /** How many accepted edge types an unknown-type diagnostic lists before it starts counting. */
    static final int ACCEPTED_EDGE_TYPE_SAMPLE = 12;

    /**
     * Feature 321 (RC-003): an unknown link type must produce an ACTIONABLE diagnostic that names the
     * accepted values — a caller who typed {@code writes_to} needs to see {@code writes}, not be told
     * their spelling is unrepresentable and left to guess. Bounded with an exact remainder count, the
     * same discipline every other list on this surface uses: the vocabulary is a registry and can be
     * large, and an unbounded dump is its own kind of unhelpful.
     */
    private static String undeclaredEdgeType(String type, EdgeTypeRegistry registry) {
        java.util.TreeSet<String> accepted = new java.util.TreeSet<>(registry.knownTypes());
        List<String> sample = accepted.stream().limit(ACCEPTED_EDGE_TYPE_SAMPLE).toList();
        int remainder = accepted.size() - sample.size();
        return "edge type '" + type + "' is not declared in the registry; accepted: "
                + String.join(", ", sample) + (remainder > 0 ? " (+" + remainder + " more)" : "");
    }

    private static ClaimResult notRepresentable(FactClaim claim, ClaimReference subject, String reason) {
        return new ClaimResult(claim, ClaimVerdict.NOT_REPRESENTABLE, null, List.of(),
                List.of(ClaimEvidence.structural(reason)), reason, subject, null);
    }

    // ===================================================================================
    // INHERITED FROM FEATURE 215 — logic unchanged. FR-022 byte-identity rests on this.
    // Do not merge with the new predicates; do not "simplify" across the boundary.
    // ===================================================================================

    /**
     * Evaluate one inherited claim. {@code resolvedSubjectId} is null when the subject did not
     * resolve — feature 215's guard, preserved exactly, and the reason a dangling id could never
     * reach the vacuous-confirm path in the packet.
     */
    public ClaimResult evaluateInherited(GraphSnapshot snapshot, ModuleCycleOracle cycles,
                                         FactClaim claim, String resolvedSubjectId) {
        ClaimReference subject = claim.subject();
        if (resolvedSubjectId == null) {
            return unresolved(claim, subject);
        }
        // Feature 321 (FR-026 hazard pinned by T001): a NON-NULL id that is absent from the snapshot
        // used to collect zero dependency tokens and vacuously CONFIRM. It is not reachable from the
        // packet, which passes null — but this engine is now called directly, so it defends here.
        if (snapshot == null || snapshot.artifact(resolvedSubjectId).isEmpty()) {
            return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                    List.of(ClaimEvidence.structural(
                            "subject id '" + resolvedSubjectId + "' is not present in the snapshot")),
                    "claim subject did not resolve to a graph artifact",
                    subject.resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null), null);
        }
        return switch (claim.predicate()) {
            case DEPENDS_ONLY_ON -> dependsOnlyOn(snapshot, claim, resolvedSubjectId);
            case NO_CYCLE -> noCycle(snapshot, cycles, claim, resolvedSubjectId);
            case LIVES_IN_LAYER -> livesInLayer(snapshot, claim, resolvedSubjectId);
            default -> throw new IllegalArgumentException(
                    "not an inherited predicate: " + claim.predicate().token());
        };
    }

    private ClaimResult dependsOnlyOn(GraphSnapshot snapshot, FactClaim claim, String subjectId) {
        String allowed = claim.value();
        TreeSet<String> deps = new TreeSet<>();
        int added = 0;
        int removed = 0;
        // (a) calls-edge target qualified names
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (CALLS.equals(link.type())) {
                deps.add(snapshot.artifact(link.targetId())
                        .map(Artifact::qualifiedName).filter(s -> !s.isBlank()).orElse(link.targetId()));
            }
        }
        // (b) type/import dependency FIELDS (imports/superclass/interfaces are fields, not edges)
        Artifact subject = snapshot.artifact(subjectId).orElse(null);
        if (subject != null && subject.fields() != null) {
            Map<String, Object> f = subject.fields();
            addIfType(deps, f.get("superclass"));
            addAll(deps, f.get("interfaces"));
            Object imports = f.get("imports");
            if (imports instanceof Map<?, ?> im) {
                // Feature 493 (FR-008): a single-type import the extractor proved unused is not a dependency.
                Set<String> unused = provablyUnusedImports(snapshot, subject);
                for (Map.Entry<?, ?> entry : im.entrySet()) {
                    if (!unused.isEmpty() && "normal".equals(entry.getKey())) {
                        TreeSet<String> normal = new TreeSet<>();
                        addAll(normal, entry.getValue());
                        for (String token : normal) {
                            if (unused.contains(token)) {
                                removed++;
                            } else {
                                deps.add(token);
                            }
                        }
                    } else {
                        addAll(deps, entry.getValue());
                    }
                }
            } else {
                addAll(deps, imports);
            }
        }
        // Feature 493 (FR-007, FR-009): the types the subject's source names, from its type-reference links.
        for (String target : referencedTypes(snapshot, subjectId)) {
            if (deps.add(target)) {
                added++;
            }
        }
        ClaimEvidence sources = ClaimEvidence.structural(
                dependencySourcesText(snapshot.holdsLinkField(LinkFacetFields.SITES), added, removed));
        // Feature 321 (FR-021): the scan runs to completion rather than short-circuiting. 215 returned
        // on the first offending token in sorted order, which is now wrong: an UNDECIDABLE token
        // sorting earlier would mask a token that is definitely outside, and a definite refutation is
        // the stronger, evidence-backed answer.
        String outsideWitness = null;
        String undecidableToken = null;
        for (String dep : deps) { // TreeSet → sorted; the first of each class is deterministic
            DependencyDecision decision = decideDependency(snapshot, dep, allowed);
            if (decision.kind() == DependencyKind.OUTSIDE && outsideWitness == null) {
                outsideWitness = decision.witness();
            } else if (decision.kind() == DependencyKind.UNDECIDABLE && undecidableToken == null) {
                undecidableToken = decision.witness();
            }
        }
        if (outsideWitness != null) {
            return inherited(claim, subjectId, ClaimVerdict.REFUTED, List.of(outsideWitness),
                    "depends on '" + outsideWitness + "' which is outside the allowed '" + allowed + "'", sources);
        }
        if (undecidableToken != null) {
            return inherited(claim, subjectId, ClaimVerdict.NOT_REPRESENTABLE, List.of(undecidableToken),
                    "dependency token '" + undecidableToken + "' does not resolve to a project artifact, "
                            + "so its package cannot be determined", sources);
        }
        return inherited(claim, subjectId, ClaimVerdict.CONFIRMED, List.copyOf(deps),
                "all " + deps.size() + " dependencies are within '" + allowed + "'", sources);
    }

    /** Feature 493 (FR-011): the one evidence entry naming the dependency sources and the two counts. */
    static String dependencySourcesText(boolean typeReferencesHeld, int added, int removed) {
        return typeReferencesHeld
                ? "dependency sources: calls, supertypes, imports, type references (+" + added + " added, -" + removed
                        + " unused imports removed)"
                : "dependency sources: calls, supertypes, imports (type-reference links not present in index)";
    }

    /**
     * Feature 493 (FR-007, FR-009, R5): qualified names of the targets of the subject's own type-reference links
     * that are not import-only (a non-empty {@code sites} facet, not {@code defaultWalk: exclude}; a type subject), and of its declaring type's links whose {@code members}
     * lists it (a member subject: the first {@code declares} source by id). Only types are link sources and no
     * {@code declares} link reaches a type, so each subject reads exactly one of the two.
     */
    private static Set<String> referencedTypes(GraphSnapshot snapshot, String subjectId) {
        Set<String> targets = new TreeSet<>();
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (isUsedReference(link)) {
                targets.add(qualifiedNameOf(snapshot, link.targetId()));
            }
        }
        String declaring = null;
        for (Link link : snapshot.linksTo(subjectId)) {
            if (DECLARES.equals(link.type()) && (declaring == null || link.sourceId().compareTo(declaring) < 0)) {
                declaring = link.sourceId();
            }
        }
        if (declaring != null) {
            for (Link link : snapshot.linksFrom(declaring)) {
                if (isUsedReference(link) && link.fields() != null
                        && link.fields().get(LinkFacetFields.MEMBERS) instanceof List<?> members
                        && members.contains(subjectId)) {
                    targets.add(qualifiedNameOf(snapshot, link.targetId()));
                }
            }
        }
        return targets;
    }

    /**
     * Feature 493 (FR-008, R6): the subject's single-type imports that are provably unused. All three clauses:
     * (a) the subject has an import-only type-reference link ({@code sites} facet with
     * {@code defaultWalk: exclude}) to a type whose qualified name is the
     * token; (b) no {@code extends}/{@code implements} link into that type comes from the subject's file, and no
     * supertype link of the subject's own targets a type nested in it (supertype clauses are not sites, so a
     * supertype-only import also looks unused); (c) the subject is top-level. A
     * missing path on either side never matches, and a subject without one removes nothing.
     */
    private static Set<String> provablyUnusedImports(GraphSnapshot snapshot, Artifact subject) {
        String file = pathOf(subject.sourceLocation());
        if (file.isEmpty() || isNestedType(snapshot, subject)) {
            return Set.of();
        }
        Set<String> unused = new TreeSet<>();
        for (Link link : snapshot.linksFrom(subject.id())) {
            if (!DefaultWalkPolicy.hasSites(link) || !isExcluded(link)) {
                continue;
            }
            String qualifiedName = snapshot.artifact(link.targetId()).map(Artifact::qualifiedName).orElse("");
            if (!qualifiedName.isBlank() && !supertypeClauseInFile(snapshot, link.targetId(), file)
                    && !supertypeQualifiedThrough(snapshot, subject.id(), qualifiedName)) {
                unused.add(qualifiedName);
            }
        }
        return unused;
    }

    /**
     * Feature 493 (diff gate r1): clause (b) for a supertype written through the import, {@code import b.Holder;}
     * with {@code extends Holder.Base}: the subject's own supertype link targets a type nested in the imported
     * one. The same clause on a NESTED type of the subject's file is a recorded residual (R6): no bounded read
     * enumerates a file's nested types, and the extractor does not count a qualifier as an import use.
     */
    private static boolean supertypeQualifiedThrough(GraphSnapshot snapshot, String subjectId, String imported) {
        for (Link link : snapshot.linksFrom(subjectId)) {
            if ((EXTENDS.equals(link.type()) || IMPLEMENTS.equals(link.type()))
                    && snapshot.artifact(link.targetId()).map(Artifact::qualifiedName)
                            .filter(q -> q.startsWith(imported + ".")).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean supertypeClauseInFile(GraphSnapshot snapshot, String typeId, String file) {
        for (Link link : snapshot.linksTo(typeId)) {
            if ((EXTENDS.equals(link.type()) || IMPLEMENTS.equals(link.type()))
                    && file.equals(snapshot.artifact(link.sourceId()).map(a -> pathOf(a.sourceLocation()))
                            .orElse(""))) {
                return true;
            }
        }
        return false;
    }

    /** Research R12: a type-reference link (non-empty {@code sites} facet) that is not import-only. */
    private static boolean isUsedReference(Link link) {
        return DefaultWalkPolicy.hasSites(link) && !isExcluded(link);
    }

    /**
     * The import-only marking, read as a fact for FR-008 (a) rather than as a walk decision, so it is not a
     * {@code DefaultWalkPolicy.counts} call site.
     */
    private static boolean isExcluded(Link link) {
        return link.fields() != null
                && LinkFacetFields.DEFAULT_WALK_EXCLUDE.equals(link.fields().get(LinkFacetFields.DEFAULT_WALK));
    }

    private static String qualifiedNameOf(GraphSnapshot snapshot, String id) {
        return snapshot.artifact(id).map(Artifact::qualifiedName).filter(s -> !s.isBlank()).orElse(id);
    }

    /** The path part of a {@code sourceLocation} (before any {@code :line} suffix), blank when absent. */
    private static String pathOf(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isBlank()) {
            return "";
        }
        int colon = sourceLocation.indexOf(':');
        return (colon < 0 ? sourceLocation : sourceLocation.substring(0, colon)).trim();
    }

    /** How one dependency token relates to the allowed prefix. */
    private enum DependencyKind { ALLOWED, OUTSIDE, UNDECIDABLE }

    /** The decision plus the token or FQN that should be reported as the witness. */
    private record DependencyDecision(DependencyKind kind, String witness) {
    }

    /**
     * Feature 321 (FR-021) — <strong>the blocking precondition the measured gate found.</strong>
     *
     * <p>Feature 215 compared each dependency token AS WRITTEN against the allowed prefix. Java source
     * writes supertypes and interfaces by SIMPLE name whenever they are in scope, so
     * {@code HibernateVisitDAO implements VisitDAO} produced the token {@code "VisitDAO"}, which does
     * not start with {@code "org.openmrs"} — and the engine refuted a true claim. A verifier that
     * over-refutes is worse than none, because its false negatives are the ones a caller acts on.
     *
     * <p>The rule is keyed on the TOKEN, not on the graph, and that split is the whole design:
     * <ul>
     *   <li>A <strong>qualified</strong> token is its own answer. {@code java.util.List} is outside
     *       {@code org.openmrs} and no lookup can change that. Resolving it would find nothing and
     *       turn a correct refutation into {@code NOT_REPRESENTABLE}, which would make this predicate
     *       useless on real code where most dependencies are JDK types. So a PACKAGE-qualified token
     *       (lower-case first segment) is never resolved and stays byte-identical to 215 (FR-022);
     *       a NESTED-type-shaped token ({@code Outer.Inner}) is resolved, which IS a change from 215
     *       and is declared in evidence.md.</li>
     *   <li>A <strong>simple-name</strong> token carries no package, so the graph is asked. This
     *       mirrors {@code TypeResolver}'s rule in the java-source plugin: a qualified name that
     *       misses is genuinely external; a simple name gets looked up.</li>
     *   <li>A simple name resolving to nothing, or to candidates that DISAGREE about the prefix, is
     *       {@code UNDECIDABLE} — never a refutation. Refuting on an unknown package is the same
     *       defect in a new costume. Ambiguity only blocks a verdict when it would CHANGE the verdict:
     *       candidates that all agree decide it.</li>
     * </ul>
     */
    private DependencyDecision decideDependency(GraphSnapshot snapshot, String dep, String allowed) {
        // Tokens come from `normalizeType(ClassOrInterfaceType.asString())`, which preserves generic
        // arguments verbatim: `VisitDAO<org.openmrs.Visit>` reached here whole and was refuted on the
        // raw string. Erase them before ANY comparison -- a type argument is not the dependency.
        String token = eraseGenerics(dep);
        if (matchesAllowed(token, allowed)) {
            return new DependencyDecision(DependencyKind.ALLOWED, dep);
        }
        // 215 semantics preserved exactly: a blank allow-list admits nothing, and asking the graph
        // about it could not change that.
        if (allowed.isBlank()) {
            return new DependencyDecision(DependencyKind.OUTSIDE, dep);
        }
        if (token.indexOf('.') >= 0) {
            // A dotted token is USUALLY a package-qualified name and is its own answer. The same source
            // syntax also writes a NESTED type as `Outer.Inner`, which is not qualified at all, and
            // refusing to look THAT up refuted true claims (`VisitDAO.Callback` inside the allowed
            // package). The two are told apart by Java's own convention: a package-qualified name
            // starts with a lower-case segment, a nested type name starts with the outer TYPE.
            //
            // Restored after the fold re-review, which caught the earlier "resolve every dotted token"
            // rule silencing TRUE refutations. Branch (a) feeds this the qualifiedName of each `calls`
            // TARGET -- a METHOD QN like `org.hibernate.Session#save(Object)` -- and branch (b) feeds
            // static member imports like `org.openmrs.util.OpenmrsConstants.PERSON_TYPE`. Both resolve
            // to non-type artifacts, both were rejected by the type narrowing, and both then answered
            // NOT_REPRESENTABLE instead of REFUTED. For a METHOD subject that was total: calls edges
            // are its only dependency source, so depends-only-on could essentially never refute.
            if (!startsWithTypeSegment(token)) {
                return new DependencyDecision(DependencyKind.OUTSIDE, dep);
            }
            ClaimSubjectResolver resolver = resolverFor(snapshot);
            ClaimSubjectResolver.Resolved dotted = resolver.resolve(ClaimReference.of(token));
            if (!dotted.isResolved()) {
                // The nested type is a SUFFIX of the real FQN rather than the whole of it.
                List<String> nested = resolver.resolveDottedTypeSuffix(token);
                if (nested.isEmpty()) {
                    // UNDECIDABLE, not OUTSIDE. A package-qualified token carries its package and so
                    // answers itself; `Outer.Inner` carries NONE -- it says nothing about which package
                    // Outer lives in. Calling it OUTSIDE would assert a package we never learned, which
                    // is FR-021's own principle violated in the shape this rule was written for.
                    return new DependencyDecision(DependencyKind.UNDECIDABLE, dep);
                }
                dotted = new ClaimSubjectResolver.Resolved(nested,
                        ClaimReference.Resolution.INFERRED);
            }
            // Candidates that are all non-types leave the token's package unlearned, so the honest
            // answer is UNDECIDABLE -- same reasoning as the unresolvable case just above.
            return decideFromCandidates(snapshot, dep, allowed, dotted);
        }
        ClaimSubjectResolver.Resolved resolved = resolverFor(snapshot).resolve(ClaimReference.of(token));
        if (!resolved.isResolved()) {
            return new DependencyDecision(DependencyKind.UNDECIDABLE, dep);
        }
        return decideFromCandidates(snapshot, dep, allowed, resolved);
    }

    /**
     * Erase generic arguments from a TYPE name: a type argument is not the dependency being asserted
     * about. A member qualified name is left alone — its generics live inside the parameter list, and
     * cutting at the first {@code '<'} mangled `Session#save(java.util.List<Visit>)` into a fragment
     * that is neither a type nor a valid identifier.
     */
    private static String eraseGenerics(String token) {
        if (token.indexOf('#') >= 0) {
            return token;
        }
        int open = token.indexOf('<');
        return open < 0 ? token : token.substring(0, open).trim();
    }

    /**
     * True iff the token's FIRST segment names a type rather than a package — Java's own convention,
     * and the line between {@code Outer.Inner} (look it up) and {@code org.hibernate.Session} (its own
     * answer).
     */
    private static boolean startsWithTypeSegment(String token) {
        int dot = token.indexOf('.');
        String head = dot < 0 ? token : token.substring(0, dot);
        return !head.isEmpty() && Character.isUpperCase(head.charAt(0));
    }

    /**
     * Decide a dependency token from its resolved candidates. Candidates are narrowed to TYPE-shaped
     * artifacts first: {@link ClaimSubjectResolver} indexes EVERY kind by name, so the token
     * {@code Logger} (the absent {@code org.slf4j.Logger}) matched a FIELD named {@code logger} and
     * produced a FALSE CONFIRMED — a dependency on a third-party type reported as inside the allowed
     * package. A dependency token names a TYPE; nothing else can answer for it.
     */
    private DependencyDecision decideFromCandidates(GraphSnapshot snapshot, String dep, String allowed,
                                                    ClaimSubjectResolver.Resolved resolved) {
        Boolean agreed = null;
        String firstOutsideFqn = null;
        boolean sawType = false;
        for (String id : resolved.candidateIds()) { // sorted by the resolver → deterministic witness
            Artifact candidate = snapshot.artifact(id).orElse(null);
            if (candidate == null || !isTypeKind(candidate.kind())) {
                continue;
            }
            String fqn = candidate.qualifiedName();
            if (fqn == null || fqn.isBlank()) {
                return new DependencyDecision(DependencyKind.UNDECIDABLE, dep);
            }
            sawType = true;
            boolean inside = matchesAllowed(fqn, allowed);
            if (agreed == null) {
                agreed = inside;
                firstOutsideFqn = inside ? null : fqn;
            } else if (agreed != inside) {
                return new DependencyDecision(DependencyKind.UNDECIDABLE, dep);
            }
        }
        if (!sawType) {
            return new DependencyDecision(DependencyKind.UNDECIDABLE, dep);
        }
        return agreed
                ? new DependencyDecision(DependencyKind.ALLOWED, dep)
                // The RESOLVED FQN is what is actually outside; the simple name alone would leave the
                // caller to look it up again.
                : new DependencyDecision(DependencyKind.OUTSIDE, firstOutsideFqn);
    }

    /**
     * A type nested in another: its qualified name's parent is itself a type artifact. Indexes record nesting only
     * this way (a type artifact carries no {@code containingType} field; that field is a member's), so five bounded
     * id lookups decide it.
     */
    private static boolean isNestedType(GraphSnapshot snapshot, Artifact subject) {
        String qualifiedName = subject.qualifiedName();
        int dot = qualifiedName == null ? -1 : qualifiedName.lastIndexOf('.');
        if (dot <= 0) {
            return false;
        }
        String parent = qualifiedName.substring(0, dot);
        for (String kind : List.of("java.class", "java.interface", "java.enum", "java.record", "java.annotation")) {
            if (snapshot.artifact(kind + ":" + parent).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** The artifact kinds a dependency token can legitimately name. */
    private static boolean isTypeKind(String kind) {
        return "java.class".equals(kind) || "java.interface".equals(kind) || "java.enum".equals(kind)
                || "java.record".equals(kind) || "java.annotation".equals(kind);
    }

    private ClaimResult noCycle(GraphSnapshot snapshot, ModuleCycleOracle cycles, FactClaim claim,
                                String subjectId) {
        String module = snapshot.artifact(subjectId).map(Artifact::module).orElse("");
        if (cycles == null || !cycles.knowsModule(module)) {
            return inherited(claim, subjectId, ClaimVerdict.NOT_REPRESENTABLE, List.of(),
                    "no module node for '" + module + "' — cannot determine cycle membership");
        }
        List<String> path = cycles.cyclePath(module);
        if (path != null && !path.isEmpty()) {
            return inherited(claim, subjectId, ClaimVerdict.REFUTED, path,
                    "module '" + module + "' is in a dependency cycle");
        }
        return inherited(claim, subjectId, ClaimVerdict.CONFIRMED, List.of(module),
                "module '" + module + "' is not in a dependency cycle");
    }

    private ClaimResult livesInLayer(GraphSnapshot snapshot, FactClaim claim, String subjectId) {
        String layer = claim.value();
        Artifact subject = snapshot.artifact(subjectId).orElse(null);
        String module = subject == null ? "" : subject.module();
        String role = "";
        if (subject != null && subject.fields() != null) {
            Object r = subject.fields().get("architecturalRole");
            role = r == null ? "" : String.valueOf(r);
        }
        boolean moduleRep = !module.isBlank() && !"root".equals(module);
        boolean roleRep = !role.isBlank();
        if (!moduleRep && !roleRep) {
            return inherited(claim, subjectId, ClaimVerdict.NOT_REPRESENTABLE, List.of(),
                    "no representable module or architectural-role signal for the subject");
        }
        if (moduleRep && module.equals(layer)) {
            return inherited(claim, subjectId, ClaimVerdict.CONFIRMED, List.of(module),
                    "matched module '" + module + "'");
        }
        if (roleRep && matchesRole(role, layer)) {
            return inherited(claim, subjectId, ClaimVerdict.CONFIRMED, List.of(role),
                    "matched architectural role '" + role + "'");
        }
        // Feature 321 (T040): the PACKAGE rung — FR-021's defect, found again here by the corpus
        // replay. `HibernateVisitDAO lives in the dao layer (org.openmrs.api.db.hibernate)` came back
        // REFUTED, and the class really IS in that package: the value was compared against module and
        // architectural role only, so a package-shaped layer matched nothing and the engine asserted
        // the claim was FALSE. An unmatched value of a DIFFERENT SHAPE is not evidence of falsity.
        //
        // Ordered last, so the module and role rungs still decide first.
        //
        // BUT NOTE, corrected by the final review: this rung is reachable ONLY after those two rungs
        // and the representability guard have all fallen through -- which is precisely where feature
        // 215 returned REFUTED. Its entire effect on the review packet is therefore
        // REFUTED -> CONFIRMED, and an earlier comment here claiming "215's outputs are unchanged
        // wherever they already decided" was FALSE. The change is intended (the class really IS in
        // that package) and is declared in evidence.md's changed-verdict table and pinned by
        // ClaimChecksPreLiftGoldenTest.thePackageRungChangesAPacketVerdictAndTheChangeIsDeclaredNotHidden
        // -- the FR-022 golden itself cannot see it, because none of its rows reaches this line.
        //
        // Representability is deliberately NOT widened: an artifact with no module and no role stays NOT_REPRESENTABLE, because a package
        // alone says where a type is written, not which layer the project considers it to be in.
        String packageName = packageOf(subject);
        if (!packageName.isEmpty() && (packageName.equals(layer) || packageName.startsWith(layer + "."))) {
            return inherited(claim, subjectId, ClaimVerdict.CONFIRMED, List.of(packageName),
                    "matched package '" + packageName + "'");
        }
        List<String> witnesses = new ArrayList<>();
        if (moduleRep) {
            witnesses.add(module);
        }
        if (roleRep) {
            witnesses.add(role);
        }
        return inherited(claim, subjectId, ClaimVerdict.REFUTED, List.copyOf(witnesses),
                "subject is in module='" + module + "' role='" + role + "', not layer '" + layer + "'");
    }

    // ===== shared helpers (215 semantics, including the blank-token filter) =====

    private static boolean matchesAllowed(String dep, String allowed) {
        if (allowed.isBlank()) {
            return false;
        }
        return dep.equals(allowed) || dep.startsWith(allowed + ".");
    }

    /** The declaring package of an artifact's qualified name; empty when it has none. */
    private static String packageOf(Artifact subject) {
        if (subject == null || subject.qualifiedName() == null) {
            return "";
        }
        String qualifiedName = subject.qualifiedName();
        int hash = qualifiedName.indexOf('#'); // a member QN carries its owner before the '#'
        String typeName = hash < 0 ? qualifiedName : qualifiedName.substring(0, hash);
        int lastDot = typeName.lastIndexOf('.');
        return lastDot < 0 ? "" : typeName.substring(0, lastDot);
    }

    private static boolean matchesRole(String role, String layer) {
        String lower = role.toLowerCase(Locale.ROOT);
        String want = layer.toLowerCase(Locale.ROOT);
        return lower.equals(want)
                || lower.equals("role." + want)
                || (lower.startsWith("role.") && lower.substring(5).equals(want));
    }

    private static void addIfType(TreeSet<String> deps, Object value) {
        if (value instanceof String s && !s.isBlank()) {
            deps.add(s);
        }
    }

    private static void addAll(TreeSet<String> deps, Object value) {
        if (value instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof String s && !s.isBlank()) {
                    deps.add(s);
                }
            }
        } else if (value instanceof String s && !s.isBlank()) {
            deps.add(s);
        }
    }

    // ===== result construction =====

    private ClaimResult unresolved(FactClaim claim, ClaimReference subject) {
        return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural(
                        "'" + subject.ref() + "' is absent from the index")),
                "claim subject did not resolve to a graph artifact",
                subject.resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null), null);
    }

    /** Feature 493: {@link #inherited(FactClaim, String, ClaimVerdict, List, String)} plus one appended entry. */
    private ClaimResult inherited(FactClaim claim, String subjectId, ClaimVerdict verdict,
                                  List<String> witnesses, String reason, ClaimEvidence appended) {
        ClaimResult base = inherited(claim, subjectId, verdict, witnesses, reason);
        List<ClaimEvidence> evidence = new ArrayList<>(base.evidence());
        evidence.add(appended);
        return new ClaimResult(base.claim(), base.verdict(), base.posture(), base.witnesses(), List.copyOf(evidence),
                base.reason(), base.subject(), base.object());
    }

    /**
     * An inherited-predicate result. Its evidence is a structural marker by construction: 215's
     * verdicts are derived from dependency tokens, module names and cycle paths, none of which has a
     * single source line. The tokens themselves ride on {@code witnesses}, which is what the legacy
     * adapter maps onto {@code ClaimCheck.evidence} to preserve byte-identity.
     */
    private ClaimResult inherited(FactClaim claim, String subjectId, ClaimVerdict verdict,
                                  List<String> witnesses, String reason) {
        return new ClaimResult(claim, verdict, null, witnesses,
                List.of(ClaimEvidence.structural(
                        "architecture claim over module/type metadata; no single source line")),
                reason,
                claim.subject().resolvedAs(ClaimReference.Resolution.EXACT, 1, subjectId), null);
    }
}
