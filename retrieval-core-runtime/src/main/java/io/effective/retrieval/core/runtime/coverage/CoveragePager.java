package io.effective.retrieval.core.runtime.coverage;

import static io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel.*;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** One verified read. No query state survives the call. */
final class CoveragePager {
    private final TestCoverageView answer;
    private final CoveragePageRequest request;
    private final String fingerprint;
    private final List<Integer> groupEnds = new ArrayList<>();

    private CoveragePager(TestCoverageView full, CoveragePageRequest request, String root, String generation) {
        answer = full;
        this.request = request;
        MessageDigest hash = sha256();
        add(hash, "coverage-v1", root, generation, full.subjectId(), full.subjectKind(), full.direction());
        CoverageEntry prev = null;
        int index = 0;
        for (var row : full.entries()) {
            add(hash, row.targetId(), row.targetKind(), row.targetName(), row.evidence(),
                    row.confidence(), Boolean.toString(row.interfaceCoverage()));
            if (prev != null && (!prev.evidence().equals(row.evidence())
                    || !prev.confidence().equals(row.confidence()))) groupEnds.add(index);
            index++;
            prev = row;
        }
        groupEnds.add(index);
        fingerprint = HexFormat.of().formatHex(hash.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void add(MessageDigest hash, String... values) {
        for (String value : values) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            for (int shift = 24; shift >= 0; shift -= 8) hash.update((byte) (bytes.length >>> shift));
            hash.update(bytes);
        }
    }

    private String token(int offset) {
        MessageDigest hash = sha256();
        add(hash, fingerprint, Integer.toString(offset));
        return "cv1." + offset + "." + HexFormat.of().formatHex(hash.digest());
    }

    static TestCoverageView select(TestCoverageView full, GraphSnapshot graph, String root,
                                   CoveragePageRequest request) {
        boolean resume = request.cursor() != null;
        if (resume && (root == null || full.entries().isEmpty())) return stale();
        if (graph != null && (graph.graphGenerationId() == null || graph.graphGenerationId().isBlank()
                || !graph.graphGenerationId().equals(graph.artifactGenerationId()))) return unverified(request);
        if (full.entries().isEmpty()) return fits(full, request) ? full : tooLarge();
        var pager = new CoveragePager(full, request, root == null ? "" : root, graph.graphGenerationId());
        int offset = request.offset();
        if (resume && (offset >= full.entries().size() || !pager.token(offset).equals(request.cursor()))) {
            return stale();
        }
        // Preflight every remaining page before returning a cursor. A later mandatory row may never fit.
        TestCoverageView selected = null;
        while (offset < full.entries().size()) {
            var current = pager.cut(offset);
            if (current == null) return tooLarge();
            if (root == null && current.truncated()) return unverified(request);
            if (selected == null) selected = current;
            offset += current.entries().size();
        }
        return selected;
    }

    private static boolean fits(TestCoverageView view, CoveragePageRequest request) {
        int size = request.payloadBytes().applyAsInt(view);
        return size > 0 && size <= RESPONSE_SIZE_CEILING;
    }

    private TestCoverageView cut(int start) {
        var rows = answer.entries();
        int total = rows.size();
        int limit = start + Math.min(MAX_COVERAGE_ENTRIES, total - start);
        for (int end = limit; end > start; end--) {
            var kept = List.copyOf(rows.subList(start, end));
            int left = total - end;
            var notes = countNotes(kept, answer.notes().interfaceAmbiguityCount(),
                    answer.notes().droppedRedundantNaming());
            String hint = left == 0 ? null : answer.subjectId() + "@after=" + kept.getLast().targetId();
            if (hint != null && hint.length() > 4096) hint = null;
            int size = ResponseEstimator.coverageBytes(kept);
            var info = new PageInfo(total, kept.size(), left > 0, left, left == 0 ? null : token(end),
                    size, ResponseEstimator.tokens(size));
            var packing = left == 0 ? null : degenerateEvidence(kept, samples(end), left, limit - end);
            var view = new TestCoverageView(answer.status(), answer.subjectId(), answer.subjectKind(),
                    answer.direction(), kept, notes, left > 0, left, hint, info, packing,
                    answer.diagnostics(), answer.coverageSummary());
            if (fits(view, request)) return view;
        }
        return null;
    }

    /** Each evidence/confidence run is ID-sorted. Its first five suffice for the global top five. */
    private List<CoverageEntry> samples(int from) {
        List<CoverageEntry> result = new ArrayList<>();
        for (int end : groupEnds) {
            if (end <= from) continue;
            int count = Math.min(PackingEvidence.TOP_DROPPED_CAP, end - from);
            result.addAll(answer.entries().subList(from, from + count));
            from = end;
        }
        return result;
    }

    static TestCoverageView invalid() {
        return refusal("invalid_cursor", "Invalid coverage cursor. Restart without the cursor.");
    }

    static TestCoverageView stale() {
        return refusal("stale_cursor", "Coverage binding or order changed. Restart without the cursor.");
    }

    static TestCoverageView unverified(CoveragePageRequest request) {
        return request.cursor() != null ? stale()
                : refusal("unverified_index", "Cannot verify coverage. Refresh the index and restart.");
    }

    private static TestCoverageView tooLarge() {
        return refusal("page_too_large", "Coverage cannot fit a whole page. Narrow the subject and restart.");
    }

    private static TestCoverageView refusal(String suffix, String message) {
        String code = "test_coverage." + suffix;
        var diagnostic = new Diagnostic(code, DiagnosticSeverity.WARN, message, List.of(), null,
                List.of(), message, "not-indexed", TestCoverageDiagnosticCodes.PRODUCER);
        return new TestCoverageView(code, "unavailable", "", "", List.of(), new TestCoverageView.Notes(0, 0, 0, 0),
                false, 0, null, List.of(diagnostic));
    }
}
