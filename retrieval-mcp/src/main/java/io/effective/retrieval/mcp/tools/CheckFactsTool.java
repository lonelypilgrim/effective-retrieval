package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import io.effective.retrieval.core.runtime.claims.CheckFactsService;
import io.effective.retrieval.core.runtime.claims.NotIndexedException;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 321: the {@code check_facts} MCP tool — a deterministic, model-free verification phase.
 *
 * <p><strong>Core tier, registered unconditionally.</strong> An Advanced registration would make the
 * tool invisible to a default session and realize this feature's own top risk by construction: a
 * verification surface nobody calls is worth nothing. The cost is one more Core tool against feature
 * 177's trimming goal, accepted because the lean {@code tools/list} projection serves only property
 * names and defaults for it.
 *
 * <p>Thin renderer over the SHARED {@code RetrievalService.checkFacts} path — the CLI
 * {@code check-facts} command uses the same service and the same {@link #toPayload} mapping
 * (Principle V).
 */
public class CheckFactsTool {

    /**
     * Fixed MCP transport ceiling. Complete claim prefixes and explicit delivery refusals preserve
     * evaluated verdict counts. This tool does not participate in MADD deferral.
     */
    public static final int MAX_RESPONSE_SIZE = 65_536;

    /**
     * The SERVED (tools/list) description. Single sentence, under 220 chars, and it must still carry
     * the posture — that is the discriminator against every other tool here, and the thing an agent
     * needs before it reads a negative. {@code DescriptionQualityGateTest} enforces all three.
     */
    private static final String DESCRIPTION =
            "Fact-check structured claims against the indexed graph, returning per claim a verdict, evidence "
                    + "and a posture on every absence, plus the hop path of a confirmed reaches and the nearest "
                    + "real names for a miss.";


    public static final String MANUAL =
            "Deterministic, model-free verification of STRUCTURAL claims against the indexed graph - "
            + "the check you run on an answer before you give it. Submit up to 500 claims, 50 are "
            + "evaluated per call with an exact omittedCount; each returns a verdict, up to 3 evidence "
            + "items and a reason, plus a batch rollup so you can act without reading every row. NO "
            + "MODEL touches a verdict.\n\n"
            + "EIGHT PREDICATES (closed, versioned vocabulary - an unknown one is rejected naming the "
            + "set): has-kind (C is/is not a db.table), links (A writes to B - exactly one edgeType), "
            + "links-inbound (something tests M), reaches (X connects to Y - edgeTypes is a SET and "
            + "maxHops defaults to 5, ceiling 10), exists (is X in the index at all - subject only; a "
            + "signature form Owner#name(params) checks that overload), plus the three inherited from "
            + "feature 215: depends-only-on, no-cycle, lives-in-layer.\n\n"
            + "WITNESS PATH. A confirmed reaches carries witnessPath: the hops subject to object in order, "
            + "each with from, to, type and one evidence item, so you can cite the chain rather than only "
            + "its endpoint. A self-reach confirms at depth 0 with no hops.\n\n"
            + "NEAREST REAL NAMES. Every subject-not-found carries up to 3 candidates (id, qualifiedName, "
            + "kind, distance) for the reference that failed: real artifacts within edit distance 2 of the "
            + "written name, a member miss on a resolved owner listing only that owner's members. "
            + "Absent when nothing is that close. exists never refutes: a member missing from a resolved "
            + "owner may be inherited, generated or unindexed.\n\n"
            + "DEPENDS-ONLY-ON reads calls targets, supertypes, imports and the in-repo types the subject's "
            + "source names (type-reference links, those carrying the sites facet; a member reads its declaring type's "
            + "links that list it). A "
            + "single-type import the index proves unused is not a dependency. Its last evidence entry names "
            + "the sources with the added and removed counts, or says type-reference links are not present "
            + "in the index.\n\n"
            + "SIX VERDICTS, and the distinctions are the point. CONFIRMED: a witness satisfies the "
            + "claim. REFUTED: a POSITIVE witness contradicts it - absence never refutes. "
            + "NOT_IN_GRAPH: the closed set was enumerated and your fact is not in it; ALWAYS carries "
            + "a posture. SUBJECT_NOT_FOUND: what you named is not in this index at all - the single "
            + "most common non-confirmation on real agent output, and highly actionable. "
            + "NOT_REPRESENTABLE: everything resolved but the graph cannot decide the property. "
            + "BUDGET_PARTIAL: a bounded search stopped early, so the answer is UNKNOWN, never "
            + "negative.\n\n"
            + "READING A NEGATIVE. posture=closed means the producer enumerates that relation "
            + "completely, so absence means absence. posture=open means absence licenses NOTHING - no "
            + "such link was extracted, which is not the same as it not happening. On today's corpora "
            + "most negatives are open, so treat them as 'no link found', never as a fact about the "
            + "program.\n\n"
            + "AMBIGUITY. A reference matching several artifacts is evaluated existentially: any "
            + "candidate can confirm, but a negative requires ALL of them to disagree. Every result "
            + "echoes resolution, candidatesTotal and the resolvedId that witnessed a positive - pass "
            + "subject.kind to narrow.\n\n"
            + "NOT INDEXED vs EMPTY INDEX are different events: no snapshot is the "
            + "check_facts.not_indexed ERROR; a loaded-but-empty index evaluates normally and carries "
            + "check_facts.empty_index on the success envelope, so a wall of honest not-founds is not "
            + "mistaken for a verdict on your claims.\n\n"
            + "BOUNDED MCP DELIVERY. Over 65,536 UTF-8 bytes, results retain a complete ordered prefix. "
            + "rollup still counts ALL evaluated claims, including withheld refutations; omittedCount "
            + "still counts UNEVALUATED claims beyond the 50-claim cap. truncation.droppedResults counts "
            + "byte-withheld rows, evaluatedClaims counts the evaluated batch and returnedClaims counts "
            + "delivered rows. Resubmit the unchanged original claims suffix starting at "
            + "truncation.nextClaimIndex (zero-based relative to THIS request). Fitting replies have no "
            + "delivery metadata; use the returned results length when omittedCount is positive. Do not "
            + "sum overlapping rollups across retries; aggregate once-delivered verdicts. Combine only "
            + "matching nonempty generation IDs. Missing IDs make consistency unverifiable; restart if "
            + "the generation changes. This is reevaluation, not a snapshot-bound cursor or MADD handle.\n\n"
            + "DELIVERY REFUSAL. If no complete prefix fits, status=check_facts.delivery_refused gives "
            + "the reason and, for a validated batch, evaluatedRollup with the known verdict counts. "
            + "It is not a successful empty check. Save the remaining original input suffix to a JSON "
            + "file and run er check-facts --claims <file> --format json for full evaluated rows without "
            + "the MCP byte ceiling; the 50-claim evaluation cap still applies. Oversized validation "
            + "errors keep status=error and their code with bounded parameter-correction advice.\n\n"
            + "OUT OF SCOPE: correctness, thread-safety, readiness to ship, and anything requiring "
            + "prose interpretation. Claims arrive STRUCTURED; this tool never parses free text.";

    private final McpRetrievalFacade facade;

    public CheckFactsTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public static List<String> documentationRefs() {
        return List.of("check-facts", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("check_facts", DESCRIPTION,
                "mcp/tools/check_facts.schema.json", "mcp/tools/check_facts.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        List<FactClaim> claims;
        try {
            claims = parseClaims(values.get("claims"));
        } catch (IllegalArgumentException e) {
            return error("check_facts.malformed_claim", e.getMessage());
        }
        try {
            return toPayload(facade.checkFacts(claims));
        } catch (NotIndexedException e) {
            // A null snapshot. NEVER a batch of negative verdicts, and never confused with an
            // empty-but-loaded index, which is a success carrying check_facts.empty_index.
            return error(NotIndexedException.CODE, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error("check_facts.malformed_claim", e.getMessage());
        }
    }

    /** Shared by the CLI so both surfaces serialize identically (Principle V; RC-005.7 pins it). */
    public static Map<String, Object> toPayload(ClaimBatchResult batch) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("vocabularyVersion", batch.vocabularyVersion());
        out.put("freshness", batch.freshness());
        out.put("generationId", batch.generationId());
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (String code : batch.diagnostics()) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("code", code);
            d.put("severity", "warning");
            d.put("message", CheckFactsService.EMPTY_INDEX_CODE.equals(code)
                    ? "The index is loaded but empty, so every reference is genuinely absent. These "
                    + "results describe the index, not your claims."
                    : code);
            diagnostics.add(d);
        }
        out.put("diagnostics", diagnostics);
        List<Map<String, Object>> results = new ArrayList<>();
        for (ClaimResult r : batch.results()) {
            results.add(resultPayload(r));
        }
        out.put("results", results);
        Map<String, Object> rollup = new LinkedHashMap<>();
        for (ClaimVerdict v : ClaimVerdict.values()) {
            rollup.put(v.token(), batch.rollup().getOrDefault(v, 0));
        }
        out.put("rollup", rollup);
        out.put("omittedCount", batch.omittedCount());
        out.put("caveat", batch.caveat());
        return out;
    }

    private static Map<String, Object> resultPayload(ClaimResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("predicate", r.claim().predicate().token());
        m.put("verdict", r.verdict().token());
        if (r.posture() != null) {
            m.put("posture", r.posture().token());
        }
        m.put("witnesses", r.witnesses());
        List<Map<String, Object>> evidence = new ArrayList<>();
        for (ClaimEvidence e : r.evidence()) {
            evidence.add(evidencePayload(e));
        }
        m.put("evidence", evidence);
        m.put("reason", r.reason());
        m.put("subject", referencePayload(r.subject()));
        if (r.object() != null) {
            m.put("object", referencePayload(r.object()));
        }
        // Feature 496 (contracts/check-facts-v2.md): appended after every existing key, in this order.
        if (r.witnessPath() != null) {
            List<Map<String, Object>> hops = new ArrayList<>();
            for (WitnessHop hop : r.witnessPath()) {
                Map<String, Object> hm = new LinkedHashMap<>();
                hm.put("from", hop.from());
                hm.put("to", hop.to());
                hm.put("type", hop.type());
                hm.put("evidence", evidencePayload(hop.evidence()));
                hops.add(hm);
            }
            m.put("witnessPath", hops);
        }
        if (!r.candidates().isEmpty()) {
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (ClaimCandidate c : r.candidates()) {
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("id", c.id());
                cm.put("qualifiedName", c.qualifiedName());
                cm.put("kind", c.kind());
                cm.put("distance", c.distance());
                candidates.add(cm);
            }
            m.put("candidates", candidates);
        }
        return m;
    }

    /** One evidence item in either shape; shared by result evidence and witness-path hops. */
    private static Map<String, Object> evidencePayload(ClaimEvidence e) {
        Map<String, Object> em = new LinkedHashMap<>();
        em.put("structural", e.structural());
        if (e.structural()) {
            em.put("detail", e.detail());
        } else {
            em.put("producer", e.producer());
            em.put("sourcePath", e.sourcePath());
            em.put("lineStart", e.lineStart());
            em.put("lineEnd", e.lineEnd());
        }
        return em;
    }

    private static Map<String, Object> referencePayload(ClaimReference ref) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", ref.ref());
        m.put("kind", ref.kind());
        m.put("resolution", ref.resolution() == null ? null : ref.resolution().name());
        m.put("candidatesTotal", ref.candidatesTotal());
        m.put("resolvedId", ref.resolvedId());
        return m;
    }

    /** Parse the closed claim grammar. Every rejection names the accepted values (RC-003). */
    public static List<FactClaim> parseClaims(Object raw) {
        List<FactClaim> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("'claims' must be an array of claim objects");
        }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("each claim must be an object");
            }
            String token = str(m.get("predicate"));
            ClaimPredicate predicate = ClaimPredicate.fromToken(token).orElseThrow(
                    () -> new IllegalArgumentException("unknown predicate '" + token
                            + "'; accepted: " + ClaimPredicate.acceptedTokens()));
            ClaimReference subject = reference(m.get("subject"), "subject");
            ClaimReference object = m.get("object") == null ? null : reference(m.get("object"), "object");
            List<String> edgeTypes = new ArrayList<>();
            if (m.get("edgeTypes") instanceof List<?> types) {
                for (Object t : types) {
                    edgeTypes.add(str(t));
                }
            }
            // A present-but-opaque maxHops is MALFORMED, never silently defaulted. FR-008 bans the
            // silent clamp for the same reason: answering a 5-hop question when the caller wrote
            // something else, and reporting the answer as if it were theirs. There is no JSON-Schema
            // validator on the MCP dispatch path, so this is the only place that check happens.
            Integer maxHops = null;
            Object rawHops = m.get("maxHops");
            if (rawHops != null) {
                if (!(rawHops instanceof Number n) || n.doubleValue() != Math.floor(n.doubleValue())) {
                    throw new IllegalArgumentException("'maxHops' must be an integer between 1 and "
                            + FactClaim.MAX_HOPS_CEILING + " (was '" + rawHops + "'); it is never "
                            + "silently defaulted");
                }
                maxHops = n.intValue();
            }
            out.add(new FactClaim(predicate, subject, object, str(m.get("edgeType")), edgeTypes,
                    str(m.get("kind")), str(m.get("value")), maxHops));
        }
        return out;
    }

    private static ClaimReference reference(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> m) || str(m.get("ref")) == null) {
            throw new IllegalArgumentException("'" + field + "' must be an object with a 'ref'");
        }
        return ClaimReference.of(str(m.get("ref")), str(m.get("kind")));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "error");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", code);
        d.put("severity", "error");
        d.put("message", message);
        out.put("diagnostics", List.of(d));
        return out;
    }
}
