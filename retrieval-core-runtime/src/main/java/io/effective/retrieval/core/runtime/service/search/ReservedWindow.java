package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;

/**
 * Feature 364 — the pre-365 behaviour, byte for byte, and still explicitly requestable.
 *
 * <p>Reproduces {@code Math.min(merged.size(), offset + maxResults)} exactly, which is what the read
 * model computed inline before this seam existed. It is spelled out as a strategy rather than left
 * inline so that this posture has a NAME the response can report, and so the A/B has a control arm
 * that is the real production path rather than a reconstruction of it.
 *
 * <p>The appendix is taken FROM the requested size here: admitting an appendix row costs the caller
 * a row the expansion-off posture would have served. That is the behaviour ROADMAP #90 describes. It
 * was the shipped default until feature 365 (ROADMAP #243) measured the per-depth cost of the
 * alternative and moved {@link AppendixWindows#DEFAULT_NAME} to {@link AdditiveWindow#NAME};
 * {@code appendixWindow=reserved} still selects it and still serves exactly that page (FR-017).
 */
public final class ReservedWindow implements AppendixWindow {

    public static final String NAME = "reserved";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int cut(List<RankedResult> merged, int offset, int maxResults) {
        List<RankedResult> rows = AppendixWindow.orEmpty(merged);
        int start = Math.max(0, Math.min(offset, rows.size()));
        // maxResults is validated positive upstream; clamping here keeps the strategy total rather
        // than making a degenerate call throw from inside pagination.
        return Math.min(rows.size(), start + Math.max(0, maxResults));
    }
}
