package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.OmittedSection;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TokenBudgetExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code packet.tokenBudget} (US2/FR-007). Pure, side-effect-free scorer that
 * measures token-budget compliance with NO silent truncation, over a SERVED {@link FixContextPacket}:
 *
 * <ul>
 *   <li>derives {@code ceiling = Math.min(effectiveTokenBudget() * 4L, RESPONSE_SIZE_CEILING)} from the
 *       SERVED packet (mirrors {@code ChangePacketReadModel.java:102} — {@code BYTES_PER_TOKEN=4},
 *       {@code RESPONSE_SIZE_CEILING=262144}); NOT a flat {@code budget*4}, NOT a re-serialization;</li>
 *   <li>asserts {@code serializedByteSize() <= ceiling} (reads the already-stamped byte size — the
 *       EXACT compacted wire bytes MCP/CLI emit);</li>
 *   <li>asserts the mandatory subject survives ({@code subject()} present) and
 *       {@code budgetExceededByMandatory() == false};</li>
 *   <li>cites every budget-excluded section enumerated in {@code omitted()} (honest accounting).</li>
 * </ul>
 *
 * <p>An empty packet (null subject / null budget) yields a defined FAIL, never a throw.
 */
public final class TokenBudgetScorer {

    /** Mirrors {@code FixContextReadModel.RESPONSE_SIZE_CEILING} (256 KiB) — verified in package-info. */
    static final long RESPONSE_SIZE_CEILING = 262_144L;

    /** Mirrors {@code ChangePacketReadModel.BYTES_PER_TOKEN}. */
    static final long BYTES_PER_TOKEN = 4L;

    public AgentTaskScore score(FixContextPacket packet, TokenBudgetExpectation expectation) {
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        Integer effectiveBudget = packet == null ? null : packet.effectiveTokenBudget();
        Integer serialized = packet == null ? null : packet.serializedByteSize();
        if (effectiveBudget == null || serialized == null) {
            missing.add("budget-fields-absent(effectiveTokenBudget/serializedByteSize)");
            return new AgentTaskScore("packet.tokenBudget", false, 0.0, List.of("subject=absent"), missing);
        }

        long ceiling = Math.min((long) effectiveBudget * BYTES_PER_TOKEN, RESPONSE_SIZE_CEILING);
        evidence.add("effectiveTokenBudget=" + effectiveBudget);
        evidence.add("ceiling=" + ceiling);
        evidence.add("serializedByteSize=" + serialized);

        boolean withinCeiling = serialized <= ceiling;
        if (!withinCeiling) {
            missing.add("over-ceiling(serializedByteSize=" + serialized + " > ceiling=" + ceiling + ")");
        }

        boolean subjectPresent = packet.subject() != null;
        if (subjectPresent) {
            evidence.add("subject=" + packet.subject().id());
        } else {
            missing.add("subject=absent");
        }

        boolean notExceededByMandatory = !packet.budgetExceededByMandatory();
        evidence.add("budgetExceededByMandatory=" + packet.budgetExceededByMandatory());
        if (!notExceededByMandatory) {
            missing.add("budgetExceededByMandatory=true(mandatory subject did not fit)");
        }

        // Enumerate the omitted sections (honest accounting; no silent truncation).
        List<OmittedSection> omitted = packet.omitted();
        if (omitted.isEmpty()) {
            evidence.add("omitted=<none>");
        } else {
            for (OmittedSection section : omitted) {
                evidence.add("omitted=" + section.section() + "(count=" + section.omittedCount() + ")");
            }
        }

        boolean passed = withinCeiling && subjectPresent && notExceededByMandatory;
        return new AgentTaskScore("packet.tokenBudget", passed, passed ? 1.0 : 0.0, evidence, missing);
    }
}
