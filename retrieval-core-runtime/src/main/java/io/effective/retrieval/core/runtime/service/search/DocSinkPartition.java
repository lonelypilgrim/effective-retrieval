package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 506 (gap G7): the opt-in doc sink. The LAST step that orders a {@code search_artifacts} list: it
 * re-pours the lexical rows, code first and documentation after, into the positions lexical rows already
 * held. GRAPH appendix rows and every position's rank number stay where they were, and nothing upstream
 * (seeding, anchoring, the appendix, its window and placement, the removal filters) sees the sink.
 *
 * <p>A documentation row is one whose kind starts with {@code doc.}, the index's own documentation gate.
 * Every other row, {@code javadoc.*} included, counts as code. The step is positional only: scores,
 * confidence bands and match phases are untouched.
 */
public final class DocSinkPartition {

    static final String DOC_KIND_PREFIX = "doc.";

    private DocSinkPartition() {
    }

    /** The closed, ordered not-applied ladder (spec FR-006): evaluated in declaration order, first true wins. */
    public enum Reason {
        NO_DOC_ROW(SearchDiagnosticCodes.DOC_SINK_REASON_NO_DOC_ROW),
        NO_CODE_ROW(SearchDiagnosticCodes.DOC_SINK_REASON_NO_CODE_ROW),
        ALREADY_BELOW(SearchDiagnosticCodes.DOC_SINK_REASON_ALREADY_BELOW);

        private final String code;

        Reason(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /**
     * The step's outcome. {@code ordered} is the input list itself when nothing moved, so a not-applied
     * request serves control-off's list (spec FR-008).
     */
    public record Outcome(List<RankedResult> ordered, Reason reason, int movedCount, int docRowCount,
            int firstCodeRankBefore) {

        public boolean applied() {
            return reason == null;
        }

        public String diagnosticCode() {
            return applied() ? SearchDiagnosticCodes.DOC_SINK_APPLIED : SearchDiagnosticCodes.DOC_SINK_NOT_APPLIED;
        }

        /** The hint payload: the shared query reference, then the outcome's own fields. */
        public Map<String, Object> hintPayload(Map<String, Object> queryRef) {
            Map<String, Object> data = new LinkedHashMap<>(queryRef == null ? Map.of() : queryRef);
            if (applied()) {
                data.put("movedCount", movedCount);
                data.put("docRowCount", docRowCount);
                data.put("firstCodeRankBefore", firstCodeRankBefore);
            } else {
                data.put("reason", reason.code());
            }
            return data;
        }

        public String message() {
            return applied()
                    ? "docSink moved " + movedCount + " documentation row(s) below code rows; the first code row was"
                            + " lexical position " + firstCodeRankBefore + " before the sink."
                    : "docSink did not change the order: " + reason.code() + ".";
        }

        /** The cursor carries the control only when the order changed (spec FR-008). */
        public RetrievalControls cursorControls(RetrievalControls controls) {
            return controls.withDocSink(applied());
        }
    }

    static boolean isDoc(RankedResult row) {
        return row.kind() != null && row.kind().startsWith(DOC_KIND_PREFIX);
    }

    public static Outcome apply(List<RankedResult> ordered) {
        List<RankedResult> code = new ArrayList<>();
        List<RankedResult> docs = new ArrayList<>();
        int movedCount = 0;
        int pendingDocs = 0;
        int firstCodeRankBefore = 0;
        for (RankedResult row : ordered) {
            if (AppendixWindow.isAppendix(row)) {
                continue;
            }
            if (isDoc(row)) {
                docs.add(row);
                pendingDocs++;
            } else {
                code.add(row);
                if (firstCodeRankBefore == 0) {
                    firstCodeRankBefore = code.size() + docs.size();
                }
                movedCount += pendingDocs; // every doc row seen so far precedes this code row
                pendingDocs = 0;
            }
        }
        if (movedCount == 0) {
            Reason reason = docs.isEmpty() ? Reason.NO_DOC_ROW
                    : code.isEmpty() ? Reason.NO_CODE_ROW : Reason.ALREADY_BELOW;
            return new Outcome(ordered, reason, 0, docs.size(), firstCodeRankBefore);
        }
        List<RankedResult> sunk = new ArrayList<>(code.size() + docs.size());
        sunk.addAll(code);
        sunk.addAll(docs);
        List<RankedResult> out = new ArrayList<>(ordered.size());
        int next = 0;
        for (RankedResult slot : ordered) {
            out.add(AppendixWindow.isAppendix(slot) ? slot : sunk.get(next++).withRank(slot.rank()));
        }
        return new Outcome(List.copyOf(out), null, movedCount, docs.size(), firstCodeRankBefore);
    }
}
