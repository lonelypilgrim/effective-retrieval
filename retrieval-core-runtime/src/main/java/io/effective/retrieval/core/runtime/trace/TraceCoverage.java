package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Feature 169 — shared helpers for mapping {@code getTestCoverage} entries to covering-test {@link TraceHop}s
 * and parsing artifact source locations. Used by both read-models so the line/path/confidence parsing lives
 * in ONE place (no per-read-model duplication).
 */
final class TraceCoverage {

    private TraceCoverage() {
    }

    /** Map one subject's coverage entries (id-sorted) to covering-test hops, skipping already-seen ids. */
    static void appendCoveringTests(List<TraceHop> into, java.util.Set<String> seen, String subjectId,
                                    Function<String, TestCoverageView> testCoverage,
                                    Function<String, Optional<Artifact>> lookup) {
        TestCoverageView view = testCoverage.apply(subjectId);
        if (view == null || view.entries() == null) {
            return;
        }
        List<TestCoverageView.CoverageEntry> entries = new ArrayList<>(view.entries());
        entries.sort(Comparator.comparing(TestCoverageView.CoverageEntry::targetId));
        for (TestCoverageView.CoverageEntry entry : entries) {
            if (!seen.add(entry.targetId())) {
                continue;
            }
            Artifact artifact = lookup.apply(entry.targetId()).orElse(null);
            String producer = artifact != null ? artifact.producer() : TraceDiagnostics.PRODUCER;
            String path = artifact != null ? pathOf(artifact.sourceLocation()) : "";
            Integer line = artifact != null ? lineOf(artifact) : null;
            into.add(new TraceHop(entry.targetId(), entry.targetKind(), "tests", producer, path, line, null,
                    "covering test (" + entry.evidence() + ")", parseConfidence(entry.confidence())));
        }
    }

    static String pathOf(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isBlank()) {
            return "";
        }
        int marker = sourceLocation.indexOf(":L");
        return marker < 0 ? sourceLocation : sourceLocation.substring(0, marker);
    }

    static Integer lineOf(Artifact artifact) {
        if (artifact.evidence() != null && !artifact.evidence().isEmpty()
                && artifact.evidence().get(0).lineStart() != null) {
            return artifact.evidence().get(0).lineStart();
        }
        return lineFromLocation(artifact.sourceLocation());
    }

    static Integer lineFromLocation(String sourceLocation) {
        if (sourceLocation == null) {
            return null;
        }
        int marker = sourceLocation.indexOf(":L");
        if (marker < 0) {
            return null;
        }
        String tail = sourceLocation.substring(marker + 2);
        int dash = tail.indexOf('-');
        String first = dash < 0 ? tail : tail.substring(0, dash);
        try {
            int value = Integer.parseInt(first.trim());
            return value >= 1 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Confidence parseConfidence(String value) {
        if (value == null) {
            return Confidence.INFERRED;
        }
        try {
            return Confidence.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return Confidence.INFERRED;
        }
    }
}
