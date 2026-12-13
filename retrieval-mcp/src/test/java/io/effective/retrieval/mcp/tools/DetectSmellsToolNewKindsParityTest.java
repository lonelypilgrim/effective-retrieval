package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T029/T030 — FR-015/RC-003): the MCP {@code detect_smells} renderer emits the three new kinds
 * with their full metrics/subjects/evidence through the SAME field-generic {@code toPayload} the increment-2
 * kinds use (no new code path). The CLI {@code smells} JSON reuses {@code DetectSmellsTool.toPayload}, so this
 * pins the byte-parity payload for all six kinds.
 */
class DetectSmellsToolNewKindsParityTest {

    @Test
    void payloadRendersTheThreeNewKindsWithTheirMetricsSubjectsAndEvidence() {
        SmellFinding untested = SmellFinding.of("coverage.untested-impact", List.of("java.method:t"),
                List.of(SmellEvidence.source("T.java", 12, 14)),
                metrics("impactCount", 25, "coveringTests", 0, "threshold", 25), Confidence.EXACT, "warning",
                "wide impact, untested", List.of("impact@artifactId=java.method:t"));
        SmellFinding dangling = SmellFinding.of("link.dangling", List.of("java.class:A", "linkType:reads"),
                List.of(SmellEvidence.source("M.xml", 42, 42)),
                metrics("linkType", "reads", "droppedTargetIds", List.of("db.table:Absent"),
                        "droppedCount", 1, "droppedTargetIdsTruncated", false), Confidence.INFERRED, "warning",
                "dangling ref", List.of("get_artifact@artifactId=java.class:A"));
        SmellFinding orphan = SmellFinding.of("artifact.orphan", List.of("java.class:Orphan"),
                List.of(SmellEvidence.source("Orphan.java", 10, 20)),
                metrics("kind", "java.class", "inboundCount", 0), Confidence.HEURISTIC, "info",
                "orphan", List.of("get_artifact@artifactId=java.class:Orphan"));

        DetectSmellsResult result = new DetectSmellsResult("ok", "g1", "g2", "CURRENT",
                new LinkedHashMap<>(Map.of("scope", "whole-project")),
                List.of(untested, dangling, orphan), 3, 0, null, List.of(),
                ResponseConfidenceCalculator.fromConfidences(
                        List.of(Confidence.EXACT, Confidence.INFERRED, Confidence.HEURISTIC)));

        Map<String, Object> payload = DetectSmellsTool.toPayload(result);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) payload.get("findings");
        assertThat(findings).hasSize(3);

        Map<String, Object> u = findings.get(0);
        assertThat(u.get("smellKind")).isEqualTo("coverage.untested-impact");
        @SuppressWarnings("unchecked")
        Map<String, Object> um = (Map<String, Object>) u.get("metrics");
        assertThat(um).containsEntry("impactCount", 25).containsEntry("coveringTests", 0)
                .containsEntry("threshold", 25);
        assertThat(u.get("severityBand")).isEqualTo("warning");

        Map<String, Object> d = findings.get(1);
        assertThat(d.get("smellKind")).isEqualTo("link.dangling");
        assertThat(d.get("subjects")).isEqualTo(List.of("java.class:A", "linkType:reads"));
        @SuppressWarnings("unchecked")
        Map<String, Object> dm = (Map<String, Object>) d.get("metrics");
        assertThat(dm).containsEntry("linkType", "reads").containsEntry("droppedCount", 1)
                .containsEntry("droppedTargetIdsTruncated", false);
        assertThat(dm.get("droppedTargetIds")).isEqualTo(List.of("db.table:Absent"));

        Map<String, Object> o = findings.get(2);
        assertThat(o.get("smellKind")).isEqualTo("artifact.orphan");
        assertThat(o.get("confidence")).isEqualTo("HEURISTIC");
        assertThat(o.get("severityBand")).isEqualTo("info");
        @SuppressWarnings("unchecked")
        Map<String, Object> om = (Map<String, Object>) o.get("metrics");
        assertThat(om).containsEntry("kind", "java.class").containsEntry("inboundCount", 0);
    }

    private static Map<String, Object> metrics(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
