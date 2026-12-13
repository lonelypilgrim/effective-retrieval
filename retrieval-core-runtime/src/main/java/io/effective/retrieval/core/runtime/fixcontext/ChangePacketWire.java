package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyLink;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 168 (C1) — the ONE canonical agent-facing wire projection of an evolved {@link FixContextPacket}.
 *
 * <p>This is the SINGLE budget yardstick: the {@code assemble_fix_context} MCP tool emits EXACTLY this
 * map (via {@code AssembleFixContextTool.toPayload}) AND the {@link ChangePacketReadModel} packer sizes
 * the packet against EXACTLY these bytes ({@link #serializedWireSize}). So the {@code <= tokenBudget*4}
 * guarantee stamped into {@code serializedByteSize} is the guarantee delivered on the wire — measured ==
 * emitted, by construction (one code path).
 *
 * <p>It lives in core-runtime (not MCP) so the packer can reach it WITHOUT inverting the
 * core-runtime → MCP dependency. The CLI {@code fix-context} command renders the SAME composed packet as
 * human text (it does NOT re-pack against text bytes), so a given {@code tokenBudget} yields the same
 * omitted set on both surfaces (cross-surface packet identity).
 *
 * <p>Mapping logic is ported verbatim from the pre-168 MCP payload mappers (subject/neighbors/files/risk/
 * crossModule/packingEvidence shapes are unchanged; the legacy {@code coverage}/{@code coverageGap}
 * top-level keys are dropped on the evolved packet — the reconciled {@code testView} is the single test
 * authority).
 */
public final class ChangePacketWire {

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private ChangePacketWire() {
    }

    /**
     * The EXACT serialized byte length of the canonical agent-facing wire form — the budget guarantee unit
     * (bytes, not tokens; measured == emitted). Sized against {@code ResponseJson.compact(toWire(packet))} — the
     * SAME 130 compaction (Rule 3 array-defaults hoist + Rule 1 null/empty omission) that BOTH the MCP server
     * ({@code McpServerMain} via {@code ResponseJson.toJson}) AND the CLI ({@code CliJson} via {@code ResponseJson})
     * apply to the tool payload before it reaches the agent. So the measured bytes are EXACTLY the bytes emitted on
     * the wire (NOT the pre-compaction projection). Unserializable → 0 (within budget; the tool layer surfaces it).
     */
    public static int serializedWireSize(FixContextPacket packet) {
        try {
            return JSON.writeValueAsBytes(
                    io.effective.retrieval.core.runtime.output.ResponseJson.compact(toWire(packet))).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0;
        }
    }

    /**
     * Stamp {@code serializedByteSize} to the EXACT canonical-wire byte length of {@code packet} INCLUDING that
     * very field (the self-referential fixed point — as the stored integer gains a digit the length grows by 1).
     * The packer uses an equivalent private fixed point; this public entry exists so goldens/tools can stamp a
     * hand-built evolved packet against the SAME wire form (measured == emitted). Converges monotonically.
     */
    public static FixContextPacket withStampedByteSize(FixContextPacket p) {
        int size = serializedWireSize(withSize(p, 0));
        for (int i = 0; i < 12; i++) {
            FixContextPacket stamped = withSize(p, size);
            int real = serializedWireSize(stamped);
            if (real == size) {
                return stamped;
            }
            size = real;
        }
        return withSize(p, size);
    }

    private static FixContextPacket withSize(FixContextPacket p, Integer size) {
        return new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(), p.coverage(),
                p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock(), p.testView(), p.omitted(), p.nextSteps(), p.tierMembership(),
                p.budgetExceededByMandatory(), p.effectiveTokenBudget(), size, p.smellFindings());
    }

    /** Map the evolved packet to the canonical agent-facing wire payload (assemble_fix_context.schema.json). */
    public static Map<String, Object> toWire(FixContextPacket packet) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", packet.status());
        payload.put("recoveryHint", packet.recoveryHint());
        payload.put("subject", subjectPayload(packet.subject()));
        payload.put("callers", neighborListPayload(packet.callers()));
        payload.put("callees", neighborListPayload(packet.callees()));
        // Feature 168: the legacy coverage/coverageGap are SUPERSEDED by the reconciled testView (the single
        // test authority); the reconciled coverageGap lives inside testView.
        // Feature 172: the embedded testView is leaned upstream; the wire computes the per-tier embedded-omitted
        // accounting + the one-call follow-up (keyed to the subject id) at render time.
        Map<String, Object> testView = testViewPayload(packet.testView(),
                packet.subject() == null ? null : packet.subject().id());
        if (testView != null) {
            payload.put("testView", testView);
        }
        payload.put("likelyChangeFiles", fileListPayload(packet.likelyChangeFiles()));
        payload.put("doNotTouchFiles", fileListPayload(packet.doNotTouchFiles()));
        // Feature 167: the top-level uncertainty key carries the SHARED FULL block; ABSENT on a non-ok envelope.
        Map<String, Object> uncertainty = uncertaintyPayload(packet.uncertaintyBlock());
        if (uncertainty != null) {
            payload.put("uncertainty", uncertainty);
        }
        // Feature 153: the risk block (null on error envelopes — absent-on-error per the schema ruling).
        payload.put("risk", riskPayload(packet.risk()));
        // Feature 155: the standalone crossModule field, rendered identically by the CLI.
        payload.put("crossModule", crossModulePayload(packet.crossModule()));
        // Feature 156: the section-keyed packingEvidence map — emitted ONLY when >=1 section truncated.
        if (packet.packingEvidence() != null && !packet.packingEvidence().isEmpty()) {
            Map<String, Object> sections = new LinkedHashMap<>();
            packet.packingEvidence().forEach((section, ev) -> sections.put(section, packingEvidencePayload(ev)));
            payload.put("packingEvidence", sections);
        }
        // Feature 166: the negativeConstraints block — present on the ok packet, ABSENT on a non-ok status.
        Map<String, Object> negative = negativeConstraintsPayload(packet.negativeConstraints());
        if (negative != null) {
            payload.put("negativeConstraints", negative);
        }
        // Feature 268: the scope-filtered smellFindings section — present-when-populated, ABSENT when null
        // (empty / non-ok), matching the negativeConstraints/packingEvidence null-on-absent convention.
        if (packet.smellFindings() != null) {
            payload.put("smellFindings", smellFindingsPayload(packet.smellFindings()));
        }
        // Feature 168 — the ChangePacket superset fields.
        payload.put("omitted", omittedPayload(packet.omitted()));
        payload.put("nextSteps", nextStepsPayload(packet.nextSteps()));
        payload.put("tierMembership", packet.tierMembership());
        payload.put("budgetExceededByMandatory", packet.budgetExceededByMandatory());
        payload.put("effectiveTokenBudget", packet.effectiveTokenBudget());
        payload.put("serializedByteSize", packet.serializedByteSize());
        return payload;
    }

    // ===== Feature 268: smellFindings projection =====

    private static Map<String, Object> smellFindingsPayload(FixContextPacket.SmellFindingsBlock block) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        List<Map<String, Object>> findings = new java.util.ArrayList<>();
        for (FixContextPacket.SmellFindingView view : block.findings()) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("smellId", view.smellId());
            m.put("smellKind", view.smellKind());
            m.put("confidence", view.confidence());
            m.put("evidence", smellEvidencePayload(view.evidence()));
            findings.add(m);
        }
        out.put("findings", findings);
        out.put("truncated", block.truncated());
        out.put("omittedCount", block.omittedCount());
        return out;
    }

    private static List<Map<String, Object>> smellEvidencePayload(
            List<io.effective.retrieval.core.api.model.smell.SmellEvidence> evidence) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.smell.SmellEvidence ev : evidence) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("structural", ev.structural());
            if (ev.structural()) {
                m.put("detail", ev.detail());
            } else {
                m.put("path", ev.path());
                m.put("lineStart", ev.lineStart());
                m.put("lineEnd", ev.lineEnd());
            }
            out.add(m);
        }
        return out;
    }

    // ===== testView (168) =====

    private static Map<String, Object> testViewPayload(ChangePacketTestView view, String subjectId) {
        if (view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("directEvidenceTests", testsPayload(view.directEvidenceTests()));
        out.put("extendedTests", testsPayload(view.extendedTests()));
        out.put("coverageGaps", gapsPayload(view.coverageGaps()));
        out.put("coverageGap", view.coverageGap());
        out.put("caveat", view.caveat());
        out.put("countsByTier", view.countsByTier());
        out.put("omittedByTier", view.omittedByTier());
        // Feature 172 (FR-002/FR-012) — the per-tier EMBEDDED-omitted accounting, COMPUTED here from
        // countsByTier(t) minus the rendered-in-tier count (DISTINCT from the standalone 50-cap omittedByTier).
        // Emitted only when something was trimmed (Σ > 0); a sorted-key (TreeMap) order gives byte-identity.
        Map<String, Integer> embeddedOmitted = embeddedOmittedByTier(view);
        if (!embeddedOmitted.isEmpty()) {
            out.put("embeddedOmittedByTier", new LinkedHashMap<>(embeddedOmitted));
            // The one-call follow-up to the FULL standalone list (R5). Emitted only when a tier was trimmed.
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("artifactIds", List.of(subjectId));
            args.put("includeExtended", true);
            Map<String, Object> followup = new LinkedHashMap<>();
            followup.put("tool", "recommend_tests");
            followup.put("args", args);
            out.put("embeddedFollowup", followup);
        }
        out.put("artifactGenerationId", view.artifactGenerationId());
        out.put("graphGenerationId", view.graphGenerationId());
        return out;
    }

    /**
     * Feature 172 — per-tier {@code max(0, countsByTier(t) - renderedCount(t))}, where {@code renderedCount(t)}
     * counts the leaned entries (across BOTH directEvidenceTests and extendedTests) whose tier label is
     * {@code t}. Returns a sorted-key map (only the strictly-positive tiers) so the wire is byte-deterministic.
     */
    private static Map<String, Integer> embeddedOmittedByTier(ChangePacketTestView view) {
        Map<String, Integer> rendered = new java.util.TreeMap<>();
        for (RecommendedTest t : view.directEvidenceTests()) {
            if (t.tier() != null) {
                rendered.merge(t.tier().label(), 1, Integer::sum);
            }
        }
        for (RecommendedTest t : view.extendedTests()) {
            if (t.tier() != null) {
                rendered.merge(t.tier().label(), 1, Integer::sum);
            }
        }
        Map<String, Integer> omitted = new java.util.TreeMap<>();
        for (Map.Entry<String, Integer> e : view.countsByTier().entrySet()) {
            int gap = e.getValue() - rendered.getOrDefault(e.getKey(), 0);
            if (gap > 0) {
                omitted.put(e.getKey(), gap);
            }
        }
        return omitted;
    }

    /**
     * Feature 172 (FR-003) — the EMBEDDED test entry is leaned to a 4-key identity set
     * ({@code testId}/{@code selector}/{@code tier}/{@code confidence}); the bulky per-entry fields
     * ({@code testClass}/{@code method}/{@code coversArtifacts}/{@code sourcePath}/{@code module}/
     * {@code command}/{@code itHint}) are dropped (recoverable via the {@code embeddedFollowup}, the omission is
     * honest). Applied UNCONDITIONALLY — the testView block IS the embedded view; the standalone
     * {@code recommend_tests} surface does NOT route through {@link ChangePacketWire}, so it stays full.
     */
    private static List<Map<String, Object>> testsPayload(List<RecommendedTest> tests) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RecommendedTest t : tests) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("testId", t.testId());
            m.put("selector", t.selector());
            m.put("tier", t.tier() == null ? null : t.tier().label());
            m.put("confidence", t.confidence());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> gapsPayload(List<CoverageGap> gaps) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CoverageGap g : gaps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", g.artifactId());
            m.put("reason", g.reason());
            m.put("hint", g.hint());
            out.add(m);
        }
        return out;
    }

    // ===== omitted / nextSteps (168) =====

    private static List<Map<String, Object>> omittedPayload(List<OmittedSection> omitted) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (OmittedSection o : omitted) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("section", o.section());
            m.put("omittedCount", o.omittedCount());
            m.put("followupTool", o.followupTool());
            m.put("followupArgs", o.followupArgs());
            m.put("underlyingStatus", o.underlyingStatus());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> nextStepsPayload(List<NextStep> steps) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (NextStep s : steps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", s.tool());
            m.put("args", s.args());
            m.put("reason", s.reason());
            out.add(m);
        }
        return out;
    }

    // ===== uncertainty (167) =====

    private static Map<String, Object> uncertaintyPayload(UncertaintyBlock block) {
        if (block == null) {
            return null;
        }
        List<Map<String, Object>> heuristicLinks = new ArrayList<>();
        for (UncertaintyLink link : block.heuristicLinks()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", link.from());
            m.put("to", link.to());
            m.put("reason", link.reason());
            heuristicLinks.add(m);
        }
        List<Map<String, Object>> unpinnedCalls = new ArrayList<>();
        for (UnpinnedCall call : block.unpinnedCalls()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", call.from());
            m.put("to", call.to());
            m.put("reason", call.reason());
            m.put("candidateCount", call.candidateCount());
            // Feature 343 (FR-014/PG-1): same named-field copy on the unpinnedCalls wire. Every
            // UnpinnedCall is by construction a `may`, but the key is projected rather than synthesized —
            // a projection that hard-coded "may" here would keep passing if the mint broke.
            m.put("invocationForm", call.invocationForm());
            m.put("targetResolution", call.targetResolution());
            unpinnedCalls.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", block.clean());
        out.put("heuristicLinkCount", block.heuristicLinkCount());
        out.put("inferredLinkCount", block.inferredLinkCount());
        out.put("heuristicLinks", heuristicLinks);
        out.put("unpinnedCalls", unpinnedCalls);
        out.put("interfaceDispatchCount", block.interfaceDispatchCount());
        out.put("truncated", block.truncated());
        out.put("omittedCount", block.omittedCount());
        out.put("followupHandle", block.followupHandle());
        out.put("note", block.note());
        return out;
    }

    // ===== negativeConstraints (166) =====

    private static Map<String, Object> negativeConstraintsPayload(NegativeConstraintsBlock block) {
        if (block == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", block.clean());
        List<Map<String, Object>> constraints = new ArrayList<>();
        for (NegativeConstraint constraint : block.constraints()) {
            List<Map<String, Object>> evidence = new ArrayList<>();
            for (ConstraintEvidence row : constraint.evidence()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("type", row.type());
                e.put("id", row.id());
                e.put("file", row.file());
                e.put("line", row.line());
                if (row.detail() != null) {
                    e.put("detail", row.detail());
                }
                evidence.add(e);
            }
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("code", constraint.code());
            c.put("severity", constraint.severity().name());
            c.put("reason", constraint.reason());
            c.put("confidence", constraint.confidence().name());
            c.put("evidence", evidence);
            c.put("evidenceTruncated", constraint.evidenceTruncated());
            c.put("evidenceOmittedCount", constraint.evidenceOmittedCount());
            constraints.add(c);
        }
        out.put("constraints", constraints);
        out.put("truncated", block.truncated());
        out.put("omittedCount", block.omittedCount());
        out.put("followupHandle", block.followupHandle());
        out.put("configWarnings", block.configWarnings());
        return out;
    }

    // ===== risk (153) =====

    /**
     * Feature 181 (FR-012) — the PUBLIC risk-block wire projection, reused by the CLI {@code risk} operator so
     * its output is byte-identical to the {@code risk} sub-map this class embeds in the fix-context payload.
     */
    public static Map<String, Object> riskWire(RiskBlock risk) {
        return riskPayload(risk);
    }

    private static Map<String, Object> riskPayload(RiskBlock risk) {
        if (risk == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> overall = new LinkedHashMap<>();
        overall.put("band", risk.overall().band());
        overall.put("score", risk.overall().score());
        out.put("overall", overall);
        out.put("dominantAxis", risk.dominantAxis());
        List<Map<String, Object>> subScores = new ArrayList<>();
        for (SubScore sub : risk.subScores()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("name", sub.name());
            s.put("score", sub.score());
            s.put("band", sub.band());
            s.put("reasons", sub.reasons());
            s.put("missingEvidence", sub.missingEvidence());
            subScores.add(s);
        }
        out.put("subScores", subScores);
        // Feature 181 (173 trap): render weights in a STABLE axis order. RiskBlock wraps the map via
        // Map.copyOf → a per-JVM hash-reseeded iteration order; serialize through a canonical LinkedHashMap
        // (axis order, then any extra keys sorted) so the byte-determinism + drift gates compare like-for-like.
        out.put("weights", stableWeights(risk.weights()));
        out.put("basis", risk.basis());
        out.put("configWarnings", risk.configWarnings());
        return out;
    }

    private static Map<String, Object> stableWeights(Map<String, Integer> weights) {
        Map<String, Object> stable = new LinkedHashMap<>();
        if (weights == null) {
            return stable;
        }
        for (String axis : io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes.AXIS_ORDER) {
            if (weights.containsKey(axis)) {
                stable.put(axis, weights.get(axis));
            }
        }
        // Any non-canonical axes (project axes) appended in sorted order for determinism.
        new java.util.TreeSet<>(weights.keySet()).forEach(key -> {
            if (!stable.containsKey(key)) {
                stable.put(key, weights.get(key));
            }
        });
        return stable;
    }

    // ===== crossModule (155) =====

    private static Map<String, Object> crossModulePayload(FixContextPacket.CrossModule crossModule) {
        if (crossModule == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subjectModule", crossModule.subjectModule());
        out.put("crossModuleCallerCount", crossModule.crossModuleCallerCount());
        out.put("crossModuleCalleeCount", crossModule.crossModuleCalleeCount());
        out.put("modules", crossModule.modules());
        return out;
    }

    // ===== packingEvidence (156) =====

    private static Map<String, Object> packingEvidencePayload(PackingEvidence ev) {
        return io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidencePayload.toPayload(ev);
    }

    // ===== subject / neighbors / files (086/130) =====

    private static Map<String, Object> subjectPayload(Subject subject) {
        if (subject == null) {
            return null;
        }
        Map<String, Object> out = ArtifactRefFactory.compactRef(
                subject.id(), subject.name(), subject.qualifiedName(), subject.kind(),
                null, null, subjectLocation(subject), null);
        out.put("confidence", subject.confidence());
        out.put("containingTypeId", subject.containingTypeId());
        return out;
    }

    private static SourceLocation subjectLocation(Subject s) {
        if (s.sourcePath() == null || s.sourcePath().isBlank()) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
        if (s.lineStart() == null) {
            return new SourceLocation(s.sourcePath(), null, null,
                    RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
        }
        if (s.lineEnd() != null && s.lineEnd() > s.lineStart()) {
            return new SourceLocation(s.sourcePath(), s.lineStart(), s.lineEnd(),
                    RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        }
        return new SourceLocation(s.sourcePath(), s.lineStart(), s.lineStart(),
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
    }

    private static Map<String, Object> neighborListPayload(NeighborList list) {
        List<Map<String, Object>> neighbors = new ArrayList<>();
        for (Neighbor neighbor : list.neighbors()) {
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("id", neighbor.targetId());
            n.put("name", neighbor.targetName());
            n.put("kind", neighbor.targetKind());
            n.put("confidence", neighbor.confidence());
            n.put("resolutionStrategy", neighbor.resolutionStrategy());
            n.put("candidateCount", neighbor.candidateCount());
            n.put("interfaceCoverage", neighbor.interfaceCoverage());
            // Feature 343 (FR-014/PG-1): this wire map copies NAMED fields, so a new Link.fields key does
            // not arrive here by itself. Null means the link is unlabelled, never "direct"/"must".
            n.put("invocationForm", neighbor.invocationForm());
            n.put("targetResolution", neighbor.targetResolution());
            neighbors.add(n);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("neighbors", neighbors);
        out.put("truncated", list.truncated());
        out.put("omittedCount", list.omittedCount());
        out.put("followupHandle", list.followupHandle());
        return out;
    }

    private static Map<String, Object> fileListPayload(FileList list) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paths", list.paths());
        out.put("truncated", list.truncated());
        out.put("omittedCount", list.omittedCount());
        out.put("followupHandle", list.followupHandle());
        return out;
    }
}
