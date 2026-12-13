package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.CrossModule;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 168 — the PURE budget-bounded packer that EVOLVES the {@link FixContextPacket} into the ChangePacket
 * superset. Composes a base {@link FixContextPacket} (086) + a singleton {@link RecommendTestsResult} (152)
 * BY VALUE into a single packet whose ACTUAL serialized bytes are {@code <= tokenBudget*4} (mandatory-excepted),
 * with:
 *
 * <ol>
 *   <li>a reconciled {@link ChangePacketTestView} REPLACING the legacy coverage/coverageGap on the surfaces;</li>
 *   <li>a deterministic cross-section tier ladder packed by the EXACT canonical-wire byte sizer
 *       ({@link ChangePacketWire#serializedWireSize} — the SAME bytes the MCP tool emits, so measured ==
 *       emitted);</li>
 *   <li>a mandatory honest {@code omitted} accounting (every dropped section whole + a resumable follow-up);</li>
 *   <li>a 3-rule deterministic {@code nextSteps} catalog keyed off concrete packet fields;</li>
 *   <li>{@code budgetExceededByMandatory} when the always-present mandatory tier alone overflows.</li>
 * </ol>
 *
 * <p><b>Bounded packing</b> (D1/I1): size each optional section ONCE, greedy-fill against a running byte total,
 * a SINGLE final {@code serializedSize} verify, then {@code <= sectionCount} correction passes that each remove
 * one already-counted lowest-priority optional section (strictly shrinking → terminates; NOT O(n^2)).
 *
 * <p><b>Plugin-first</b>: composes typed VALUES only; imports NO {@code io.effective.retrieval.plugin.*} package
 * (guarded by {@code ChangePacketReadModelImportGuardTest}).
 */
public final class ChangePacketReadModel {

    /** D2 — the chars-per-token ratio (reuses the documented divisor; bytes = tokens * 4). */
    static final int BYTES_PER_TOKEN = 4;

    /**
     * C2 — the caller-overridable default {@code changeType} on the {@code validate_refactoring} next step.
     * {@code rename} is the ONLY change type valid for EVERY supported subject kind (signature-change is
     * java.method-only, move is Java-type/jpa.entity-only), so it never trips
     * {@code validation.unsupported_change_type}.
     */
    static final String VALIDATE_REFACTORING_DEFAULT_CHANGE_TYPE = "rename";

    /** Structural ceiling (256 KiB) — the ONLY bound when no token budget is applied. */
    static final int RESPONSE_SIZE_CEILING = FixContextReadModel.RESPONSE_SIZE_CEILING;

    /**
     * Feature 172 (R1) — the EMBEDDED testView top-K bound: at most this many entries per banner tier
     * (call-evidence/class-naming/impact-radius) are inlined into the packet's {@code testView}. A compile-time
     * constant, NOT profile-overridable in v1 (the full list is one {@code recommend_tests} follow-up away).
     */
    static final int EMBEDDED_TOP_K = 5;

    // ===== section identity strings (tierMembership / omitted keys) =====
    static final String SUBJECT = "subject";
    static final String CALLERS = "callers";
    static final String CALL_EVIDENCE_TESTS = "callEvidenceTests";
    static final String NEGATIVE_CONSTRAINTS = "negativeConstraints";
    static final String RISK = "risk";
    static final String UNCERTAINTY = "uncertainty";
    static final String CALLEES = "callees";
    static final String EXTENDED_TESTS = "extendedTests";
    static final String LIKELY_CHANGE_FILES = "likelyChangeFiles";
    static final String DO_NOT_TOUCH_FILES = "doNotTouchFiles";
    static final String CROSS_MODULE = "crossModule";

    /** The fixed mandatory tier (D4) — ALWAYS present. */
    static final List<String> MANDATORY = List.of(SUBJECT, CALLERS, CALL_EVIDENCE_TESTS, NEGATIVE_CONSTRAINTS);

    /** The fixed Tier-2+ optional ladder (D4) — included while budget remains; intent-reweightable. */
    static final List<String> OPTIONAL = List.of(RISK, UNCERTAINTY, CALLEES, EXTENDED_TESTS,
            LIKELY_CHANGE_FILES, DO_NOT_TOUCH_FILES, CROSS_MODULE);

    /**
     * Test observability (I1): the number of final-verify correction passes the LAST {@code packed} call ran.
     * Bounded by {@link #OPTIONAL}.size() (each pass strictly removes one already-counted optional section).
     * Not part of the wire packet; read by {@code ChangePacketPackingBoundTest}.
     */
    int lastCorrectionPasses;

    /**
     * Compose the budget-bounded evolved packet. {@code tokenBudget} null ⇒ NO token budget applied (the full
     * evolved packet, bounded only by the 256 KiB ceiling). {@code intent} null ⇒ {@link Intent#NEUTRAL}.
     */
    public FixContextPacket assemble(FixContextPacket base, RecommendTestsResult tests,
                                     Integer tokenBudget, Intent intent) {
        Intent effectiveIntent = intent == null ? Intent.NEUTRAL : intent;
        // Non-ok base envelope → pass through unchanged (no testView/packing on an error envelope).
        if (base == null || !FixContextPacket.STATUS_OK.equals(base.status())) {
            return base;
        }

        // Feature 172 (R2/R6) — lean the embedded testView ONCE here, before branching, so BOTH the no-budget
        // full(...) path and the budgeted packed(...) path (and the mandatoryView/viewForKept/viewFor
        // reconstructors, which rebuild from the already-leaned lists) operate on the bounded view. The byte
        // sizer (ChangePacketWire.serializedWireSize → ResponseJson.compact(toWire)) therefore measures the
        // LEANED bytes — measured == emitted by construction (FR-011).
        ChangePacketTestView fullView = tests == null
                ? null : ChangePacketTestView.from(tests).embedded(EMBEDDED_TOP_K);

        // No token budget → the full evolved packet (all sections present, no trimming).
        if (tokenBudget == null) {
            return full(base, fullView, effectiveIntent, null);
        }

        long bytesBudget = Math.min((long) tokenBudget * BYTES_PER_TOKEN, RESPONSE_SIZE_CEILING);
        return packed(base, fullView, tests, effectiveIntent, tokenBudget, bytesBudget);
    }

    /** The full (no-trim) evolved packet — every section present in the fixed ladder order. */
    private FixContextPacket full(FixContextPacket base, ChangePacketTestView view, Intent intent,
                                  Integer effectiveTokenBudget) {
        List<String> tierMembership = new ArrayList<>(MANDATORY);
        tierMembership.addAll(orderedOptional(base, view, intent));
        FixContextPacket packet = compose(base, view, tierMembership, List.of(), effectiveTokenBudget, false);
        packet = withNextSteps(packet, base, view);
        return withByteSize(packet);
    }

    /** Greedy-fill mandatory-then-optional against the byte budget; bounded correction passes (D1/I1). */
    private FixContextPacket packed(FixContextPacket base, ChangePacketTestView fullView,
                                    RecommendTestsResult tests, Intent intent, int tokenBudget,
                                    long bytesBudget) {
        // The mandatory tier is ALWAYS present; build it first and measure it.
        FixContextPacket mandatoryOnly = compose(base, mandatoryView(fullView), new ArrayList<>(MANDATORY),
                List.of(), tokenBudget, false);
        int mandatoryBytes = ChangePacketWire.serializedWireSize(withNextSteps(mandatoryOnly, base, fullView));

        List<String> ordered = orderedOptional(base, fullView, intent);

        if (mandatoryBytes > bytesBudget) {
            // Mandatory tier alone overflows: keep it, disclose the overage, omit EVERY optional section.
            List<OmittedSection> omitted = new ArrayList<>();
            for (String section : ordered) {
                addOmission(omitted, base, fullView, section);
            }
            FixContextPacket packet = compose(base, mandatoryView(fullView), new ArrayList<>(MANDATORY),
                    omitted, tokenBudget, true);
            packet = withNextSteps(packet, base, fullView);
            return withByteSize(packet);
        }

        // Greedy-fill the optional sections against the running byte total (size each section's marginal cost
        // ONCE). The marginal cost is measured by composing the candidate WITH the section and diffing bytes.
        List<String> kept = new ArrayList<>(MANDATORY);
        List<String> dropped = new ArrayList<>();
        for (String section : ordered) {
            FixContextPacket withSection = compose(base, viewFor(fullView, kept, section),
                    appended(kept, section), List.of(), tokenBudget, false);
            int candidateBytes = ChangePacketWire.serializedWireSize(withNextSteps(withSection, base, fullView));
            if (candidateBytes <= bytesBudget) {
                kept.add(section);
            } else {
                dropped.add(section);
            }
        }

        List<OmittedSection> omitted = new ArrayList<>();
        for (String section : ordered) {
            if (dropped.contains(section)) {
                addOmission(omitted, base, fullView, section);
            }
        }

        FixContextPacket packet = compose(base, viewForKept(fullView, kept), kept, omitted, tokenBudget, false);
        packet = withNextSteps(packet, base, fullView);
        packet = withByteSize(packet);

        // SINGLE final verify + bounded correction: if final framing pushes over budget, trim the
        // lowest-priority kept OPTIONAL section and re-verify. Bounded by the optional-section count.
        int correctionPasses = 0;
        int maxPasses = OPTIONAL.size();
        while (packet.serializedByteSize() != null && packet.serializedByteSize() > bytesBudget
                && correctionPasses < maxPasses) {
            String victim = lowestPriorityKeptOptional(kept, ordered);
            if (victim == null) {
                break; // only the mandatory tier remains.
            }
            kept.remove(victim);
            dropped.add(victim);
            omitted = new ArrayList<>();
            for (String section : ordered) {
                if (dropped.contains(section)) {
                    addOmission(omitted, base, fullView, section);
                }
            }
            packet = compose(base, viewForKept(fullView, kept), kept, omitted, tokenBudget, false);
            packet = withNextSteps(packet, base, fullView);
            packet = withByteSize(packet);
            correctionPasses++;
        }
        this.lastCorrectionPasses = correctionPasses;

        // Honest disclosure: if even the mandatory tier + its omitted accounting cannot fit the byte budget
        // (every optional dropped and STILL over), this is a mandatory overflow — the mandatory sub-sections
        // stay present and the overage is disclosed (FR-006), never silently truncated below the mandatory tier.
        if (packet.serializedByteSize() != null && packet.serializedByteSize() > bytesBudget
                && !packet.budgetExceededByMandatory()) {
            packet = compose(base, mandatoryView(fullView), new ArrayList<>(MANDATORY), packet.omitted(),
                    tokenBudget, true);
            packet = withNextSteps(packet, base, fullView);
            packet = withByteSize(packet);
        }
        return packet;
    }

    /** The highest-ladder-index (lowest-priority) optional section still kept. */
    private static String lowestPriorityKeptOptional(List<String> kept, List<String> ordered) {
        for (int i = ordered.size() - 1; i >= 0; i--) {
            if (kept.contains(ordered.get(i))) {
                return ordered.get(i);
            }
        }
        return null;
    }

    private static List<String> appended(List<String> base, String section) {
        List<String> out = new ArrayList<>(base);
        out.add(section);
        return out;
    }

    // ===== intent re-weighting (Tier-2+ only; never the mandatory tier; mints no facts) =====

    /**
     * The optional ladder in inclusion order, with {@code intent} lifting its preferred section(s) toward the
     * front. NEUTRAL → the fixed {@link #OPTIONAL} order. Re-orders ONLY optional sections (D6/FR-009).
     */
    static List<String> orderedOptional(FixContextPacket base, ChangePacketTestView view, Intent intent) {
        List<String> order = new ArrayList<>(OPTIONAL);
        List<String> lifted = switch (intent) {
            case ADD_TEST -> List.of(EXTENDED_TESTS);
            case ASSESS_RISK -> List.of(RISK, UNCERTAINTY);
            case RENAME -> List.of(DO_NOT_TOUCH_FILES);
            case MODIFY_BEHAVIOR -> List.of(CALLEES);
            case NEUTRAL -> List.of();
        };
        if (lifted.isEmpty()) {
            return order;
        }
        // Stable lift: move each lifted section to the front (preserving the lifted-list order), keep the rest.
        List<String> out = new ArrayList<>(lifted);
        for (String section : OPTIONAL) {
            if (!lifted.contains(section)) {
                out.add(section);
            }
        }
        return out;
    }

    // ===== test-view slicing =====

    /** The mandatory-only test view: call-evidence tests only (extendedTests/coverageGaps dropped). */
    private static ChangePacketTestView mandatoryView(ChangePacketTestView full) {
        if (full == null) {
            return null;
        }
        return new ChangePacketTestView(full.mandatoryTests(), List.of(), List.of(), full.coverageGap(),
                full.caveat(), full.countsByTier(), full.omittedByTier(), full.artifactGenerationId(),
                full.graphGenerationId(), full.status());
    }

    /** The test view for a kept-set BEFORE adding {@code section}: mandatory tests + extendedTests iff already kept. */
    private static ChangePacketTestView viewFor(ChangePacketTestView full, List<String> kept, String section) {
        List<String> probe = appended(kept, section);
        return viewForKept(full, probe);
    }

    /** The test view reflecting which test sections survived in {@code kept}. */
    private static ChangePacketTestView viewForKept(ChangePacketTestView full, List<String> kept) {
        if (full == null) {
            return null;
        }
        boolean extended = kept.contains(EXTENDED_TESTS);
        return new ChangePacketTestView(full.mandatoryTests(),
                extended ? full.extendedTests() : List.of(),
                extended ? full.coverageGaps() : List.of(),
                full.coverageGap(), full.caveat(), full.countsByTier(), full.omittedByTier(),
                full.artifactGenerationId(), full.graphGenerationId(), full.status());
    }

    // ===== omitted accounting (FR-007) — sections are all-or-nothing: a dropped section is omitted WHOLE,
    // so omittedCount is ALWAYS the full section element count (no partial M-N remainder; I2 decision). =====

    private static void addOmission(List<OmittedSection> out, FixContextPacket base, ChangePacketTestView view,
                                    String section) {
        int count = sectionElementCount(base, view, section);
        Map<String, Object> args = new LinkedHashMap<>();
        String tool;
        if (EXTENDED_TESTS.equals(section)) {
            // The extended (impact-radius) tests + coverage gaps come from recommend_tests directly.
            tool = "recommend_tests";
            args.put("artifactIds", List.of(base.subject().id()));
            args.put("includeExtended", true);
        } else {
            // Every other section is re-fetchable by re-calling assemble_fix_context (a larger or absent budget
            // returns it) — a SHIPPED tool with a packet-resolvable arg.
            tool = "assemble_fix_context";
            args.put("artifactId", base.subject().id());
        }
        out.add(new OmittedSection(section, count, tool, args));
        out.sort(java.util.Comparator.comparing(OmittedSection::section));
    }

    private static int sectionElementCount(FixContextPacket base, ChangePacketTestView view, String section) {
        return switch (section) {
            case CALLERS -> base.callers().neighbors().size();
            case CALLEES -> base.callees().neighbors().size();
            case EXTENDED_TESTS -> view == null ? 0 : view.extendedTests().size() + view.coverageGaps().size();
            case LIKELY_CHANGE_FILES -> base.likelyChangeFiles().paths().size();
            case DO_NOT_TOUCH_FILES -> base.doNotTouchFiles().paths().size();
            case NEGATIVE_CONSTRAINTS -> base.negativeConstraints() == null
                    ? 0 : base.negativeConstraints().constraints().size();
            default -> 1; // risk / uncertainty / crossModule / subject — single-block sections.
        };
    }

    // ===== nextSteps (D5 — exactly 3 resolvable rules) =====

    private static FixContextPacket withNextSteps(FixContextPacket packet, FixContextPacket base,
                                                  ChangePacketTestView view) {
        List<NextStep> steps = new ArrayList<>();
        String subjectId = base.subject().id();
        // 1) coverageGap (reconciled) → recommend_tests([subject.id])
        if (view != null && view.coverageGap()) {
            steps.add(new NextStep("recommend_tests",
                    mapOf("artifactIds", List.of(subjectId)),
                    "no call-evidence test covers the subject (reconciled coverage gap)"));
        }
        // 2) risk blastRadius band == high → impact(subject.id)
        if (blastRadiusHigh(base.risk())) {
            steps.add(new NextStep("impact", mapOf("artifactId", subjectId),
                    "the blastRadius risk axis is banded high"));
        }
        // 3) negativeConstraints non-empty → validate_refactoring(artifactId, changeType). C2: validate_refactoring
        // REQUIRES [artifactId, changeType]; emit BOTH (changeType=rename — the universally-applicable default
        // documented as caller-overridable; rename applies to every supported subject kind, never rejected).
        if (base.negativeConstraints() != null && !base.negativeConstraints().constraints().isEmpty()) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("artifactId", subjectId);
            args.put("changeType", VALIDATE_REFACTORING_DEFAULT_CHANGE_TYPE);
            steps.add(new NextStep("validate_refactoring", args,
                    "the subject carries one or more negative constraints; changeType defaults to rename "
                    + "(caller may override with delete/signature-change/move)"));
        }
        // Deterministic, stable order: by (tool, args.toString()).
        steps.sort(java.util.Comparator.comparing(NextStep::tool)
                .thenComparing(s -> s.args().toString()));
        return withNextStepsField(packet, steps);
    }

    private static boolean blastRadiusHigh(RiskBlock risk) {
        if (risk == null) {
            return false;
        }
        for (SubScore sub : risk.subScores()) {
            if (ChangeRiskCodes.AXIS_BLAST_RADIUS.equals(sub.name())) {
                return ChangeRiskCodes.BAND_HIGH.equals(sub.band());
            }
        }
        return false;
    }

    private static Map<String, Object> mapOf(String k, Object v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k, v);
        return m;
    }

    // ===== packet assembly (compose the evolved FixContextPacket with the kept sections) =====

    private static FixContextPacket compose(FixContextPacket base, ChangePacketTestView view,
                                            List<String> tierMembership, List<OmittedSection> omitted,
                                            Integer effectiveTokenBudget, boolean budgetExceededByMandatory) {
        boolean keepCallers = tierMembership.contains(CALLERS);
        boolean keepCallees = tierMembership.contains(CALLEES);
        boolean keepRisk = tierMembership.contains(RISK);
        boolean keepUncertainty = tierMembership.contains(UNCERTAINTY);
        boolean keepLikely = tierMembership.contains(LIKELY_CHANGE_FILES);
        boolean keepDnt = tierMembership.contains(DO_NOT_TOUCH_FILES);
        boolean keepCrossModule = tierMembership.contains(CROSS_MODULE);
        boolean keepNegative = tierMembership.contains(NEGATIVE_CONSTRAINTS);

        return new FixContextPacket(
                base.status(),
                base.subject(),
                keepCallers ? base.callers() : emptyNeighbors(),
                keepCallees ? base.callees() : emptyNeighbors(),
                /* legacy coverage dropped on the evolved packet */ null,
                /* legacy coverageGap superseded by testView */ false,
                keepLikely ? base.likelyChangeFiles() : emptyFiles(),
                keepDnt ? base.doNotTouchFiles() : emptyFiles(),
                keepUncertainty ? base.uncertainty() : new Uncertainty(0, 0, 0, 0),
                keepRisk ? base.risk() : null,
                base.recoveryHint(),
                keepCrossModule ? base.crossModule() : CrossModule.EMPTY,
                base.packingEvidence(),
                keepNegative ? base.negativeConstraints() : NegativeConstraintsBlock.clean(List.of()),
                keepUncertainty ? base.uncertaintyBlock() : null,
                view,
                omitted,
                List.of(), // nextSteps stamped separately
                List.copyOf(tierMembership),
                budgetExceededByMandatory,
                effectiveTokenBudget,
                null, // serializedByteSize stamped last
                base.smellFindings()); // Feature 268: preserve the additive smell-findings section.
    }

    private static FixContextPacket withNextStepsField(FixContextPacket p, List<NextStep> steps) {
        return new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(), p.coverage(),
                p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock(), p.testView(), p.omitted(), steps, p.tierMembership(),
                p.budgetExceededByMandatory(), p.effectiveTokenBudget(), p.serializedByteSize(),
                p.smellFindings());
    }

    /**
     * Stamp {@code serializedByteSize} to the EXACT actual CANONICAL-WIRE serialized length of the FINAL packet
     * INCLUDING that very field (a small self-referential fixed point — as the stored integer gains a digit the
     * length grows by 1, e.g. crossing 9999 → 10000 adds one byte). Sized against {@link ChangePacketWire} so
     * the stamped value is the byte length the MCP tool actually emits (measured == emitted). Bounded by the
     * digit count of the ceiling (≤ ~10 iterations); converges monotonically.
     */
    private static FixContextPacket withByteSize(FixContextPacket p) {
        int size = ChangePacketWire.serializedWireSize(withSize(p, 0));
        for (int i = 0; i < 12; i++) {
            FixContextPacket stamped = withSize(p, size);
            int real = ChangePacketWire.serializedWireSize(stamped);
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

    private static NeighborList emptyNeighbors() {
        return new NeighborList(List.of(), false, 0, null);
    }

    private static FileList emptyFiles() {
        return new FileList(List.of(), false, 0, null);
    }
}
