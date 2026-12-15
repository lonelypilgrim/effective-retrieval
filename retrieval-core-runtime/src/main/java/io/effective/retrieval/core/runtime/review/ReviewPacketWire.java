package io.effective.retrieval.core.runtime.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.review.CalleeRef;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.FollowUp;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.ImpactSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.SmellsSection;
import io.effective.retrieval.core.api.model.review.SpineRef;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.ArchitectureSection;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.runtime.coverage.TestReferencePayload;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 212 (RC1a, T021) + 216 (RC3): the ONE canonical agent-facing wire projection of a
 * {@link ReviewPacket} — the {@code assemble_review_context} envelope of {@code meta} + {@code deterministic},
 * plus the OPTIONAL {@code advisory} key. The advisory key is emitted ONLY when an enabled local-LLM executor
 * produced an advisory zone (feature 216); in the default packet-only path it is absent, preserving byte parity
 * with RC1a (FR-011).
 *
 * <p>Mirrors {@code ChangePacketWire}: {@link #serializedWireSize} measures the EXACT bytes emitted on the
 * wire (via {@link ResponseJson#compact} — the SAME compaction the MCP server + CLI apply before the payload
 * reaches the agent), and {@link #withStampedByteSize} runs the self-referential fixed point so
 * {@code meta.bounds.serializedByteSize} equals the measured wire bytes (measured == emitted).
 */
public final class ReviewPacketWire {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ReviewPacketWire() {
    }

    /**
     * The EXACT serialized byte length of the canonical wire form, sized against
     * {@code ResponseJson.compact(toWire(packet))} (the SAME compaction the served payload gets). An
     * unserializable packet yields 0 (the tool layer surfaces it).
     */
    public static int serializedWireSize(ReviewPacket packet) {
        try {
            if (!packet.testReferences().isEmpty()) return servedBytes(toWire(packet));
            return JSON.writeValueAsBytes(ResponseJson.compact(toWire(packet))).length;
        } catch (RuntimeException | JsonProcessingException ex) {
            return 0;
        }
    }

    /**
     * Stamp {@code meta.bounds.serializedByteSize} to the EXACT canonical-wire byte length of {@code packet}
     * INCLUDING that very field (the self-referential fixed point — as the stored integer gains a digit the
     * length grows by 1). Converges monotonically; mirrors {@code ChangePacketWire.withStampedByteSize}.
     */
    public static ReviewPacket withStampedByteSize(ReviewPacket p) {
        int size = serializedWireSize(withSize(p, 0));
        for (int i = 0; i < 12; i++) {
            ReviewPacket stamped = withSize(p, size);
            int real = serializedWireSize(stamped);
            if (real == size) {
                return stamped;
            }
            size = real;
        }
        return withSize(p, size);
    }

    private static ReviewPacket withSize(ReviewPacket p, int size) {
        ReviewMeta m = p.meta();
        ReviewBounds b = m.bounds();
        ReviewBounds stampedBounds = b == null
                ? new ReviewBounds(0, 0, 0, size)
                : new ReviewBounds(b.maxContextItems(), b.perSectionCap(), b.maxResponseSize(), size);
        ReviewMeta stampedMeta = new ReviewMeta(m.tool(), m.role(), m.generation(), m.freshness(),
                m.resolvedTargets(), m.unresolvedTargets(), stampedBounds, m.truncated(), m.cursor(),
                m.responseConfidence(), m.diagnostics());
        // I-1: preserve the advisory zone AND the feature-218 fragments section + feature-232 manifest through
        // byte-stamping so serializedByteSize counts the full payload.
        return new ReviewPacket(stampedMeta, p.deterministic(), p.advisory(), p.fragments(),
                p.fragmentManifest(),p.testReferences());
    }

    /** Map the packet to the canonical agent-facing wire payload (assemble_review_context.schema.json). */
    public static Map<String, Object> toWire(ReviewPacket packet) {
        return toWire(packet, null);
    }

    /**
     * Feature 339 — as above, plus the {@code completeness} block.
     *
     * <p>Placement is <strong>immediately before {@code deterministic}</strong>, not first and not inside
     * {@code meta}. Two reasons, both load-bearing. {@code deterministic} is this surface's row-list key:
     * {@code fragments}, {@code fragmentManifest} and {@code advisory} are all conditional — presence-of-key
     * means provenance (features 218/232/216) — so a packet-only response omits them entirely and an
     * adjacency rule anchored on {@code fragments} would be unsatisfiable there. And a top-level key avoids
     * {@code withSize}, which reconstructs {@code ReviewMeta} positionally across all eleven components
     * inside a self-referential byte-size fixed point; a new meta component not threaded through it would
     * be silently dropped during stamping.
     *
     * @param registry supplies the postures; null omits the posture key.
     */
    public static Map<String, Object> toWire(ReviewPacket packet,
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        if (registry != null && packet.meta().truncated() && !packet.testReferences().isEmpty()) {
            // A section can be clipped while other targets still have references. Refit in the
            // selector's subject order when registry posture adds bytes to the final projection.
            var targets = packet.deterministic().targets();
            var order = java.util.Comparator.<Integer,String>comparing(i -> targets.get(i).artifactId())
                    .thenComparingInt(Integer::intValue);
            var slots = new java.util.TreeMap<Integer,io.effective.retrieval.core.api.model.TestReferences>(order);
            slots.putAll(packet.testReferences());
            int limit = Math.min(262144,packet.meta().bounds().maxResponseSize());
            while (!slots.isEmpty()) {
                var candidate = new ReviewPacket(packet.meta(),packet.deterministic(),packet.advisory(),
                        packet.fragments(),packet.fragmentManifest(),slots);
                int size = 0;
                for (int i = 0; i < 12; i++) {
                    var payload = project(withSize(candidate,size),registry);
                    int actual = servedBytes(payload);
                    if (actual > limit) break;
                    if (size == actual) return payload;
                    size = actual;
                }
                var last = slots.lastEntry();
                int count = last.getValue().items().size();
                if (count == 0) slots.pollLastEntry();
                else slots.put(last.getKey(), last.getValue().prefix(count - 1));
            }
            packet = withStampedByteSize(new ReviewPacket(packet.meta(),packet.deterministic(),packet.advisory(),
                    packet.fragments(),packet.fragmentManifest()));
        }
        return project(packet,registry);
    }

    private static int servedBytes(Map<String,Object> payload) {
        return ResponseJson.toJson(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static Map<String,Object> project(ReviewPacket packet,
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("meta", metaPayload(packet.meta()));
        Map<String, Object> completeness = io.effective.retrieval.core.runtime.structure.CompletenessPayload
                .of(io.effective.retrieval.core.runtime.structure.CompletenessViewMapper.toView(
                        packet.deterministic() == null || packet.deterministic().targets().isEmpty(),
                        reviewBounds(packet),
                        registry == null ? null
                                : io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold
                                        .merge(registry, ReviewContextAssembler.WALKED_LINK_TYPES)));
        if (completeness != null) {
            payload.put("completeness", completeness);
        }
        payload.put("deterministic", deterministicPayload(packet.deterministic(),packet.testReferences()));
        // Feature 218: the fragments key (real auto-retrieved source bodies) is emitted ONLY on the advisory
        // path (presence-of-key = provenance, like advisory); packet-only responses omit it entirely →
        // byte-identical to the pre-feature deterministic path (US2/SC-002). Ordered before advisory.
        if (packet.fragments() != null) {
            payload.put("fragments", fragmentsPayload(packet.fragments()));
        }
        // Feature 232 (RC3.2): the slim manifest is emitted under a DISTINCT fragmentManifest key (never the
        // overloaded fragments key) ONLY when present (the final returned advisory packet). Like fragments, a
        // null manifest emits nothing → packet-only stays byte-identical (FR-001/FR-011).
        if (packet.fragmentManifest() != null) {
            payload.put("fragmentManifest", fragmentManifestPayload(packet.fragmentManifest()));
        }
        // Feature 216: the advisory key is emitted ONLY when an executor ran (presence-of-key = provenance);
        // packet-only responses omit it entirely → byte-identical to the deterministic path (FR-004/FR-011).
        if (packet.advisory() != null) {
            payload.put("advisory", advisoryPayload(packet.advisory()));
        }
        return payload;
    }

    private static Map<String, Object> fragmentsPayload(
            io.effective.retrieval.core.api.model.review.FragmentsSection f) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (io.effective.retrieval.core.api.model.review.ReviewFragment fr : f.fragments()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fragmentId", fr.fragmentId());
            m.put("type", fr.type());
            m.put("mapsTo", fr.mapsTo());
            m.put("path", fr.path());
            m.put("lines", fr.lines());
            m.put("language", fr.language());
            m.put("text", fr.text());
            items.add(m);
        }
        out.put("fragments", items);
        out.put("truncated", f.truncated());
        out.put("omittedCount", f.omittedCount());
        out.put("followupHandle", f.followupHandle());
        return out;
    }

    private static Map<String, Object> fragmentManifestPayload(
            io.effective.retrieval.core.api.model.review.FragmentManifest manifest) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (io.effective.retrieval.core.api.model.review.FragmentManifestEntry e : manifest.entries()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fragmentId", e.fragmentId());
            m.put("mapsTo", e.mapsTo());
            // path + language are the constant-field-hoist candidates (Feature 130 Rule 3 via
            // ArrayDefaultsHoister, applied automatically by ResponseJson.compact over this array of maps).
            m.put("path", e.path());
            m.put("lines", e.lines());
            m.put("language", e.language());
            m.put("byteCount", e.byteCount());
            items.add(m);
        }
        out.put("entries", items);
        out.put("total", manifest.total());
        out.put("truncated", manifest.truncated());
        out.put("omittedCount", manifest.omittedCount());
        out.put("followupHandle", manifest.followupHandle());
        return out;
    }

    private static Map<String, Object> advisoryPayload(
            io.effective.retrieval.core.api.model.review.AdvisoryZone a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provenance", a.provenance());
        out.put("producedBy", a.producedBy());
        List<Map<String, Object>> comments = new ArrayList<>();
        for (io.effective.retrieval.core.api.model.review.AdvisoryComment c : a.comments()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dimension", c.dimension());
            m.put("severity", c.severity());
            m.put("message", c.message());
            m.put("citedIds", c.citedIds());
            m.put("grounding", c.grounding().name());
            m.put("unresolvedIds", c.unresolvedIds());
            comments.add(m);
        }
        out.put("comments", comments);
        io.effective.retrieval.core.api.model.review.VerifierReport r = a.verifierReport();
        if (r != null) {
            Map<String, Object> vr = new LinkedHashMap<>();
            vr.put("totalComments", r.totalComments());
            vr.put("fullyGrounded", r.fullyGrounded());
            vr.put("withUnresolvedIds", r.withUnresolvedIds());
            vr.put("rejected", r.rejected());
            vr.put("policy", r.policy());
            out.put("verifierReport", vr);
        }
        out.put("disclaimer", a.disclaimer());
        out.put("truncated", a.truncated());
        out.put("omittedCount", a.omittedCount());
        return out;
    }

    // ===== meta =====

    /**
     * Feature 339 (FR-005b) — the bound that cut this packet. {@code meta.truncated} is set by the total
     * item budget, whose caller-facing control is {@code controls.maxContextItems}.
     *
     * <p>Note what is NOT reachable here: empty-and-capped on the packet row list. {@code enforceTotalBudget}
     * returns unchanged when the total fits, and an empty target set has a total of zero, so the truncation
     * sink is never flipped on an empty packet. Empty and capped are disjoint on this surface, which is why
     * no acceptance cell claims that state for it.
     */
    private static java.util.List<io.effective.retrieval.core.api.model.structure.CompletenessView.BoundRef>
            reviewBounds(ReviewPacket packet) {
        java.util.List<io.effective.retrieval.core.api.model.structure.CompletenessView.BoundRef> bounds =
                new java.util.ArrayList<>();
        if (packet.meta() != null && packet.meta().truncated()) {
            bounds.add(io.effective.retrieval.core.runtime.structure.CompletenessViewMapper
                    .bound("maxContextItems", null));
        }
        return bounds;
    }

    private static Map<String, Object> metaPayload(ReviewMeta meta) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tool", meta.tool());
        out.put("role", meta.role());
        out.put("generation", generationPayload(meta.generation()));
        out.put("freshness", meta.freshness().name());
        out.put("resolvedTargets", resolvedTargetsPayload(meta.resolvedTargets()));
        out.put("unresolvedTargets", resolvedTargetsPayload(meta.unresolvedTargets()));
        out.put("bounds", boundsPayload(meta.bounds()));
        out.put("truncated", meta.truncated());
        out.put("cursor", meta.cursor());
        out.put("responseConfidence", meta.responseConfidence().name());
        out.put("diagnostics", diagnosticsPayload(meta.diagnostics()));
        return out;
    }

    private static Map<String, Object> generationPayload(GenerationInfo gen) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (gen == null) {
            out.put("artifactGenerationId", null);
            out.put("graphGenerationId", null);
            return out;
        }
        out.put("artifactGenerationId", gen.artifactGenerationId());
        out.put("graphGenerationId", gen.graphGenerationId());
        return out;
    }

    private static Map<String, Object> boundsPayload(ReviewBounds bounds) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (bounds == null) {
            return out;
        }
        out.put("maxContextItems", bounds.maxContextItems());
        out.put("perSectionCap", bounds.perSectionCap());
        out.put("maxResponseSize", bounds.maxResponseSize());
        out.put("serializedByteSize", bounds.serializedByteSize());
        return out;
    }

    private static List<Map<String, Object>> resolvedTargetsPayload(List<ResolvedTarget> targets) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResolvedTarget t : targets) {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("ref", t.input().ref());
            input.put("kind", t.input().kind().token());
            m.put("input", input);
            m.put("artifactId", t.artifactId());
            m.put("resolution", t.resolution().name());
            m.put("candidates", candidatesPayload(t.candidates()));
            m.put("candidatesOmitted", t.candidatesOmitted());
            m.put("candidatesTotal", t.candidatesTotal());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> candidatesPayload(List<Candidate> candidates) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Candidate c : candidates) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", c.artifactId());
            m.put("kind", c.kind());
            m.put("qualifiedName", c.qualifiedName());
            m.put("sourcePath", c.sourcePath());
            m.put("line", c.line());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> diagnosticsPayload(List<ReviewDiagnostic> diagnostics) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReviewDiagnostic d : diagnostics) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("message", d.message());
            m.put("severity", d.severity());
            out.add(m);
        }
        return out;
    }

    // ===== deterministic zone =====

    private static Map<String, Object> deterministicPayload(DeterministicZone zone, Map<Integer,TestReferences> refs) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provenance", zone.provenance());
        out.put("producedBy", zone.producedBy());
        List<Map<String, Object>> targets = new ArrayList<>();
        for (TargetReview t : zone.targets()) {
            targets.add(targetReviewPayload(t,refs.get(targets.size())));
        }
        out.put("targets", targets);
        List<Map<String, Object>> followUp = new ArrayList<>();
        for (FollowUp f : zone.followUp()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", f.tool());
            m.put("args", f.args());
            m.put("reason", f.reason());
            followUp.add(m);
        }
        out.put("followUp", followUp);
        if (!zone.claimChecks().isEmpty()) {
            List<Map<String, Object>> claims = new ArrayList<>();
            for (io.effective.retrieval.core.api.model.review.ClaimCheck c : zone.claimChecks()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", c.type());
                m.put("subject", c.subject());
                m.put("value", c.value());
                m.put("verdict", c.verdict().name());
                m.put("evidence", c.evidence());
                m.put("reason", c.reason());
                claims.add(m);
            }
            out.put("claimChecks", claims);
        }
        return out;
    }

    private static Map<String, Object> targetReviewPayload(TargetReview t, TestReferences refs) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("artifactId", t.artifactId());
        if (t.structure() != null) {
            out.put("structure", structurePayload(t.structure()));
        }
        if (t.neighborhood() != null) {
            out.put("neighborhood", neighborhoodPayload(t.neighborhood()));
        }
        if (t.impact() != null) {
            out.put("impact", impactPayload(t.impact()));
        }
        if (t.coverage() != null) {
            var coverage = coveragePayload(t.coverage());
            if (refs != null) coverage.put("testReferences",TestReferencePayload.of(refs));
            out.put("coverage",coverage);
        }
        if (t.smells() != null) {
            out.put("smells", smellsPayload(t.smells()));
        }
        if (t.architecture() != null) {
            out.put("architecture", architecturePayload(t.architecture()));
        }
        return out;
    }

    private static Map<String, Object> architecturePayload(ArchitectureSection a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("module", a.module());
        if (a.instability() != null) {
            Map<String, Object> inst = new LinkedHashMap<>();
            inst.put("value", a.instability().value());
            inst.put("ce", a.instability().ce());
            inst.put("ca", a.instability().ca());
            out.put("instability", inst);
        } else {
            out.put("instability", null);
        }
        out.put("cyclic", a.cyclic());
        out.put("cyclePath", a.cyclePath());
        out.put("cyclePathTruncated", a.cyclePathTruncated());
        Map<String, Object> hub = new LinkedHashMap<>();
        hub.put("afferent", a.hub().afferent());
        hub.put("efferent", a.hub().efferent());
        hub.put("isHub", a.hub().isHub());
        out.put("hub", hub);
        out.put("role", a.role());
        return out;
    }

    private static Map<String, Object> structurePayload(StructureRef s) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("artifactId", s.artifactId());
        out.put("kind", s.kind());
        out.put("qualifiedName", s.qualifiedName());
        out.put("sourcePath", s.sourcePath());
        out.put("sourceLine", s.sourceLine());
        List<Map<String, Object>> members = new ArrayList<>();
        for (MemberRef m : s.members()) {
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("artifactId", m.artifactId());
            mm.put("name", m.name());
            mm.put("kind", m.kind());
            mm.put("sourceLine", m.sourceLine());
            members.add(mm);
        }
        out.put("members", members);
        out.put("truncated", s.truncated());
        out.put("omittedCount", s.omittedCount());
        return out;
    }

    private static Map<String, Object> neighborhoodPayload(NeighborhoodSection n) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("callers", neighborListPayload(n.callers()));
        out.put("callees", neighborListPayload(n.callees()));
        List<Map<String, Object>> spine = new ArrayList<>();
        for (SpineRef s : n.spine()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", s.artifactId());
            m.put("kind", s.kind());
            m.put("name", s.name());
            m.put("confidence", s.confidence().name());
            m.put("evidence", evidencePayload(s.evidence()));
            spine.add(m);
        }
        out.put("spine", spine);
        return out;
    }

    private static Map<String, Object> neighborListPayload(NeighborList list) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> neighbors = new ArrayList<>();
        for (Neighbor n : list.neighbors()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", n.artifactId());
            m.put("kind", n.kind());
            m.put("name", n.name());
            m.put("confidence", n.confidence().name());
            m.put("evidence", evidencePayload(n.evidence()));
            neighbors.add(m);
        }
        out.put("neighbors", neighbors);
        out.put("truncated", list.truncated());
        out.put("omittedCount", list.omittedCount());
        out.put("followupHandle", list.followupHandle());
        return out;
    }

    private static Map<String, Object> impactPayload(ImpactSection impact) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> refs = new ArrayList<>();
        for (ImpactRef r : impact.reverseImpact()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", r.artifactId());
            m.put("kind", r.kind());
            m.put("hops", r.hops());
            m.put("evidence", evidencePayload(r.evidence()));
            refs.add(m);
        }
        out.put("reverseImpact", refs);
        out.put("truncated", impact.truncated());
        out.put("omittedCount", impact.omittedCount());
        out.put("followupHandle", impact.followupHandle());
        return out;
    }

    private static Map<String, Object> coveragePayload(CoverageSection coverage) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", coverage.status());
        out.put("direction", coverage.direction());
        List<Map<String, Object>> tests = new ArrayList<>();
        for (CoverageRef r : coverage.coveringTests()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", r.artifactId());
            m.put("kind", r.kind());
            // 334: named evidenceKind, NOT evidence — that key is already this object's source-reference list.
            m.put("evidenceKind", r.evidenceKind());
            m.put("confidence", r.confidence().name());
            m.put("evidence", evidencePayload(r.evidence()));
            tests.add(m);
        }
        out.put("coveringTests", tests);
        out.put("callEvidenceCount", coverage.callEvidenceCount());
        out.put("namingOnlyCount", coverage.namingOnlyCount());
        List<Map<String, Object>> uncovered = new ArrayList<>();
        for (CalleeRef r : coverage.uncoveredCallees()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", r.artifactId());
            m.put("kind", r.kind());
            m.put("evidence", evidencePayload(r.evidence()));
            uncovered.add(m);
        }
        out.put("uncoveredCallees", uncovered);
        out.put("coverageGap", coverage.coverageGap());
        out.put("truncated", coverage.truncated());
        out.put("omittedCount", coverage.omittedCount());
        out.put("followupHandle", coverage.followupHandle());
        return out;
    }

    private static Map<String, Object> smellsPayload(SmellsSection smells) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("findings", smells.findings());
        out.put("detectorAvailable", smells.detectorAvailable());
        return out;
    }

    private static List<Map<String, Object>> evidencePayload(List<Evidence> evidence) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Evidence e : evidence) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("producer", e.producer());
            m.put("sourcePath", e.sourcePath());
            m.put("lineStart", e.lineStart());
            m.put("lineEnd", e.lineEnd());
            m.put("reason", e.reason());
            m.put("confidence", e.confidence() == null ? null : e.confidence().name());
            // Feature 338 (FR-009): unlike the neighbouring keys, precision is OMITTED rather than
            // written as null. This mapper writes nulls for the others by long-standing choice; a
            // null here would read as "the producer considered locality and had nothing to say",
            // which is a different statement from "this site never spoke".
            if (e.precision() != null) {
                m.put("precision", e.precision().name());
            }
            out.add(m);
        }
        return out;
    }

    /** Confidence rank (FR-021): EXACT == MANUAL highest > INFERRED > HEURISTIC. Lower = higher rank. */
    static int confidenceRank(Confidence c) {
        return switch (c == null ? Confidence.HEURISTIC : c) {
            case EXACT, MANUAL -> 0;
            case INFERRED -> 1;
            case HEURISTIC -> 2;
        };
    }
}
