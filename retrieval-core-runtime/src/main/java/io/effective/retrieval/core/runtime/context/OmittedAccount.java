package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-033) — per-category truncation counts + a reason + nextSteps. The seed (rank #1) + its
 * primary path survive truncation by a STRUCTURAL reserve in the packer whenever the floor allows.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record OmittedAccount(
        int resources,
        int links,
        int evidence,
        int paths,
        String reason,
        List<String> nextSteps
) {
    public OmittedAccount {
        nextSteps = List.copyOf(nextSteps == null ? List.of() : nextSteps);
    }

    public static OmittedAccount none() {
        return new OmittedAccount(0, 0, 0, 0, null, List.of());
    }

    public boolean isEmpty() {
        return resources == 0 && links == 0 && evidence == 0 && paths == 0;
    }
}
