package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 309 (FR-000) — the RESULT-EQUIVALENCE comparison surface.
 *
 * <p>Two standards are in play and they are not interchangeable. When the control is absent or off,
 * FR-014 emits nothing at all, so the whole response must be <b>byte-identical</b> and no helper is
 * needed. When the control is on but inert, FR-014 requires exactly one additive {@code member_seed.*}
 * diagnostic <em>by design</em> — a request that asked for member seeding is entitled to be told why it
 * did not happen. Demanding byte-identity there is not a stricter contract, it is an unsatisfiable one.
 *
 * <p>So this strips <b>only</b> the member-seeding diagnostic code and its refinement hint, and nothing
 * else. {@link MemberSeedResponseComparisonTest} proves that: a response differing in any other field
 * still compares as different, so an inert path cannot smuggle a real change past the equivalence check.
 */
public final class MemberSeedResponseComparison {

    private MemberSeedResponseComparison() {
    }

    /** The response with the two member-seed diagnostic codes and their hints removed, nothing else. */
    public static <T> AgentNavigationResponse<T> withoutMemberSeedDiagnostic(AgentNavigationResponse<T> response) {
        if (response == null) {
            return null;
        }
        List<String> diagnostics = new ArrayList<>();
        for (String code : response.diagnostics()) {
            if (!isMemberSeedCode(code)) {
                diagnostics.add(code);
            }
        }
        List<RefinementHint> hints = new ArrayList<>();
        for (RefinementHint hint : response.refinementHints()) {
            if (!isMemberSeedCode(hint.reason())) {
                hints.add(hint);
            }
        }
        return new AgentNavigationResponse<>(response.generationId(), response.data(), response.summary(),
                response.followupHandles(), response.truncated(), response.responseSizeBytes(),
                response.continuation(), diagnostics, response.responseConfidence(), hints,
                response.pageInfo());
    }

    private static boolean isMemberSeedCode(String code) {
        return SearchDiagnosticCodes.MEMBER_SEED_APPLIED.equals(code)
                || SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED.equals(code);
    }
}
