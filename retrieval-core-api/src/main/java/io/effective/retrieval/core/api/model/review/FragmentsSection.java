package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 218 (RC3.1): the ReviewPacket-level section carrying the REAL source bodies ER auto-retrieved
 * for high-signal members so the local-LLM advisory executor reviews actual code rather than
 * structure-only facts. It is a sibling of the {@code advisory} zone: present ONLY on the advisory path
 * (when an executor would run), absent on the packet-only path — so the deterministic zone bytes are
 * untouched and the packet-only response stays byte-identical (the wire emits the {@code fragments} key
 * only when the section is present).
 *
 * <p>The list is the SAME list passed to {@code ReviewExecutor.execute(...)} — the caller sees exactly
 * what the model saw. Bounded by a dedicated byte budget with the standard truncation contract.
 *
 * @param fragments     the ordered bodies (caller-supplied first, then auto-retrieved anchors), bounded
 * @param truncated     true when one or more anchors were omitted because the byte budget filled
 * @param omittedCount  exact count of anchors omitted for budget (NOT resolve/read failures — those are
 *                      surfaced as diagnostics)
 * @param followupHandle a stable {@code get_code_fragment} follow-up handle when truncated, else empty
 */
public record FragmentsSection(
        List<ReviewFragment> fragments,
        boolean truncated,
        int omittedCount,
        String followupHandle) {
    public FragmentsSection {
        fragments = List.copyOf(fragments == null ? List.of() : fragments);
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }

    /** The present-but-empty section (advisory path ran but no fragments were assembled; FR-012). */
    public static FragmentsSection empty() {
        return new FragmentsSection(List.of(), false, 0, "");
    }
}
