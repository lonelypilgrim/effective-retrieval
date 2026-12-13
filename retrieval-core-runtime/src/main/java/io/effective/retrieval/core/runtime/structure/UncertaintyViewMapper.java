package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyLink;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 167 — maps the core-runtime {@code UncertaintyBlock} into the core-api {@link UncertaintyView}
 * attached to {@code ImpactResult}/{@code ArtifactStructure} (core-api MUST NOT depend on core-runtime). A
 * faithful 1:1 projection — no logic, no re-ordering.
 */
public final class UncertaintyViewMapper {

    private UncertaintyViewMapper() {
    }

    public static UncertaintyView toView(UncertaintyBlock block) {
        if (block == null) {
            return null;
        }
        List<UncertaintyView.Link> heuristicLinks = new ArrayList<>();
        for (UncertaintyLink link : block.heuristicLinks()) {
            heuristicLinks.add(new UncertaintyView.Link(link.from(), link.to(), link.reason()));
        }
        List<UncertaintyView.UnpinnedCall> unpinnedCalls = new ArrayList<>();
        for (UnpinnedCall call : block.unpinnedCalls()) {
            // Feature 343: still a faithful 1:1 projection — the two new components map straight across.
            unpinnedCalls.add(new UncertaintyView.UnpinnedCall(call.from(), call.to(), call.reason(),
                    call.candidateCount(), call.invocationForm(), call.targetResolution()));
        }
        // Feature 230 (I1): project the count-bearing byReason breakdown (computed over the FULL population).
        List<UncertaintyView.ReasonCount> byReason = new ArrayList<>();
        for (UncertaintyBlock.ReasonCount rc : block.byReason()) {
            byReason.add(new UncertaintyView.ReasonCount(rc.reason(), rc.count()));
        }
        return new UncertaintyView(block.clean(), block.heuristicLinkCount(), block.inferredLinkCount(),
                heuristicLinks, unpinnedCalls, block.interfaceDispatchCount(), block.reasonSummary(),
                block.truncated(), block.omittedCount(), block.followupHandle(), block.note(), byReason,
                block.byReasonTotal(), block.byReasonOmittedCount());
    }
}
