package io.effective.retrieval.core.runtime.fixcontext;

import java.util.Map;

/**
 * Feature 168 (FR-008, D5) — one deterministic rule-derived follow-up ER call keyed off a concrete field of the
 * assembled packet. Advisory; mints no facts. EVERY emitted {@link NextStep} names a SHIPPED ER tool whose
 * {@code args} resolve to a field present on the packet (asserted by {@code ChangePacketNextStepsTest}).
 *
 * <p>Catalog (exactly 3 resolvable rules), each emitting the TARGET tool's actual REQUIRED arg keys (C2):
 * {@code coverageGap → recommend_tests(artifactIds=[subject.id])};
 * {@code risk blastRadius band == high → impact(artifactId=subject.id)}; {@code negativeConstraints non-empty →
 * validate_refactoring(artifactId=subject.id, changeType=rename)} — validate_refactoring REQUIRES
 * {@code [artifactId, changeType]}, so both are emitted (changeType defaults to rename, caller-overridable).
 * The {@code doNotTouchFiles → get_code_fragment} rule is DROPPED (no owner artifact id on the packet →
 * unresolvable). These follow-ups are packet-derived, not task-keyed.
 *
 * @param tool   a real shipped ER tool/command name
 * @param args   concrete args resolvable from packet content; emitted in SORTED-key order (D7)
 * @param reason a short deterministic reason derived from the triggering packet field
 */
public record NextStep(
        String tool,
        Map<String, Object> args,
        String reason
) {
    public NextStep {
        args = OmittedSection.sortedCopy(args);
    }
}
