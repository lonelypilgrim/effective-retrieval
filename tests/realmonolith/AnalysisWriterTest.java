package realmonolith;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fixtures.EnvelopeShapeFixtures.ContractFamily;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import realmonolith.RealMonolithToolTrialAggregator.AggregateValidationRecord;
import realmonolith.RealMonolithToolTrialAggregator.CliParitySummary;
import realmonolith.RealMonolithToolTrialAggregator.SizeSummary;
import realmonolith.RealMonolithToolTrialAggregator.ToolSummary;

import static org.assertj.core.api.Assertions.assertThat;

class AnalysisWriterTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void renderFeature031AnalysisContainsOnlyAggregateSections() {
        String markdown = new AnalysisWriter().render(syntheticRecord(), "Feature 031");

        assertThat(markdown)
                .contains("# Aggregate Validation Record", "Feature 031 Retrieval Tool Trial")
                .contains("## Live Aggregate Baselines")
                .contains("Artifact count: 42")
                .contains("Link count: 84")
                .contains("`maven-inferred: 3`")
                .contains("## Per-tool Envelope-Shape Compliance")
                .contains("## CLI-Parity Per-tool Compliance")
                .contains("## Validation Tolerance Baselines")
                .contains("Feature 031 artifact count: 42 ± 0")
                .contains("Feature 031 link count: 84 ± 0")
                .contains("## Scenario Notes")
                .contains("`index_status` empty/no-result scenario not applicable")
                .contains("## Findings")
                .contains("`032-investigation-needed:synthetic`")
                .contains("## Synthetic Fixture Coverage")
                .contains("reuses the feature 030 synthetic envelope-shape fixture");
    }

    @Test
    void renderFeature031AnalysisDoesNotLeakRawSourceDerivedChannels() {
        String markdown = new AnalysisWriter().render(syntheticRecord(), "Feature 031");

        assertThat(markdown)
                .doesNotContain("rawEnvelope")
                .doesNotContain("rawCliOutput")
                .doesNotContain("sourceSnippet")
                .doesNotContain("artifactIds=[")
                .doesNotContain("linkIds=[")
                .doesNotContain("diagnosticItems=[");
    }

    @Test
    void renderDefaultFeature030AnalysisKeepsFeature030CoverageAndRemediationText() {
        String markdown = new AnalysisWriter().render(syntheticRecord());

        assertThat(markdown)
                .contains("Feature 030 Retrieval Tool Trial")
                .contains("Feature 030 commits the synthetic envelope-shape fixture")
                .contains("`trace_path` MCP envelope/schema divergence was remediated in 030 task T010A")
                .doesNotContain("Feature 031 reuses");
    }

    private AggregateValidationRecord syntheticRecord() {
        return new AggregateValidationRecord(
                Path.of("/synthetic/feature031"),
                validationSummary(),
                1234,
                List.of(toolSummary()),
                List.of(new CliParitySummary("search_artifacts", "search", true, "synthetic parity observed")),
                List.of("Synthetic finding. Label: `032-investigation-needed:synthetic`."),
                List.of("`index_status` empty/no-result scenario not applicable: status tool"));
    }

    @Test
    void writeFeature031AnalysisUsesRequestedPathAndRendersFallbackRows(@TempDir Path tempDir) throws Exception {
        Path target = tempDir.resolve("analysis.md");
        AggregateValidationRecord record = new AggregateValidationRecord(
                Path.of("/synthetic/feature031"),
                validationSummary(),
                1234,
                List.of(toolSummary()),
                List.of(),
                List.of("\"no new findings\" — synthetic run conformed."),
                List.of());

        new AnalysisWriter().write(record, target, "Feature 031");

        assertThat(target).exists();
        assertThat(java.nio.file.Files.readString(target))
                .contains("| _not run_ | _not run_ | FAIL | CLI parity was not executed. |")
                .contains("\"no new findings\" — synthetic run conformed.")
                .contains("## Scenario Notes", "- _none_");
    }

    private ToolSummary toolSummary() {
        Map<ContractFamily, Boolean> familyPass = new LinkedHashMap<>();
        for (ContractFamily family : ContractFamily.values()) {
            familyPass.put(family, true);
        }
        return new ToolSummary("search_artifacts", 2, 1, 1, familyPass, new SizeSummary(10, 20, 30, 40),
                true, true);
    }

    private JsonNode validationSummary() {
        ObjectNode summary = JSON.createObjectNode()
                .put("artifactCount", 42)
                .put("generatedLinkCount", 120).put("graphLinkCount", 84);
        summary.set("activePlugins", JSON.createArrayNode().add("java-source").add("spring-beans"));
        summary.set("rootOriginCounts", JSON.createObjectNode().put("maven-inferred", 3));
        summary.set("artifactKindCounts", JSON.createObjectNode().put("java.class", 7));
        summary.set("linkTypeCounts", JSON.createObjectNode().put("calls", 9));
        summary.set("diagnosticCounts", JSON.createObjectNode().put("java.call_resolution_fallback", 5));
        summary.set("diagnosticSummaries", JSON.createArrayNode()
                .add(JSON.createObjectNode()
                        .put("code", "java.call_resolution_fallback")
                        .put("sampledCount", 1)
                        .put("omittedCount", 4)
                        .put("totalCount", 5)));
        return summary;
    }
}
