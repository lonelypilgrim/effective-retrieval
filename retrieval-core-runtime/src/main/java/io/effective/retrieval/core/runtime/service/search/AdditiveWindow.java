package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;

/**
 * Feature 364 — the appendix is ADDED to the requested result size rather than taken from it, and
 * feature 365 (ROADMAP #243) made it {@link AppendixWindows#DEFAULT_NAME} after measuring its
 * per-depth cost. A response under this window CAN exceed {@code maxResults}.
 *
 * <p>Scans forward from {@code offset} and stops immediately after the {@code maxResults}-th
 * non-appendix row, or at the end of the merged list. So the page holds exactly {@code maxResults}
 * non-appendix rows whenever that many remain — which, given that expansion never reorders or drops
 * lexical rows, is precisely what the expansion-off posture serves at the same size.
 *
 * <p><b>Monotonicity is structural, not a check.</b> There is no comparison against a control arm at
 * request time and no second retrieval: the property falls out of the cut rule. That is also why it
 * costs no recall — the appendix rows are still all there, ahead of the rows they used to displace.
 *
 * <p><b>What it is NOT.</b> It is not "the expansion-off window union the appendix rows the reserved
 * posture placed". Those coincide under both shipped orderings, and they diverge under an ordering
 * that interleaves the blocks — where this rule serves a superset and the union would serve a
 * non-contiguous page, breaking pagination. The cut is the contract; the union is a consequence.
 */
public final class AdditiveWindow implements AppendixWindow {

    public static final String NAME = "additive";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int cut(List<RankedResult> merged, int offset, int maxResults) {
        List<RankedResult> rows = AppendixWindow.orEmpty(merged);
        int start = Math.max(0, Math.min(offset, rows.size()));
        int wanted = Math.max(0, maxResults);
        if (wanted == 0) {
            return start;
        }
        int nonAppendix = 0;
        for (int i = start; i < rows.size(); i++) {
            if (!AppendixWindow.isAppendix(rows.get(i))) {
                nonAppendix++;
                // Stop immediately AFTER the wanted-th non-appendix row, never after a trailing run
                // of appendix rows that follows it: those belong to the next page, and swallowing
                // them here would make the page depend on what comes after its own last countable
                // row.
                if (nonAppendix == wanted) {
                    return i + 1;
                }
            }
        }
        // W4: the merged list ran out first. An honest full page, not a failed guarantee.
        return rows.size();
    }
}
