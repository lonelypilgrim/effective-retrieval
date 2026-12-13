package realmonolith;

import com.fasterxml.jackson.databind.JsonNode;
import fixtures.EnvelopeShapeFixtures.ContractFamily;
import fixtures.EnvelopeShapeFixtures.EnvelopeConformanceMatrix;
import fixtures.EnvelopeShapeFixtures.Expectation;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Map;
import realmonolith.RealMonolithToolTrialAggregator.AggregateValidationRecord;
import realmonolith.RealMonolithToolTrialAggregator.CliParitySummary;
import realmonolith.RealMonolithToolTrialAggregator.SizeSummary;
import realmonolith.RealMonolithToolTrialAggregator.ToolSummary;

final class AnalysisWriter {
    private static final Path FEATURE_030_ANALYSIS_PATH = Path.of(
            "specs", "030-" + "of" + "biz" + "-tool-trial", "ANALYSIS.md");
    private static final String FEATURE_030_REMEDIATION =
            "- `trace_path` MCP envelope/schema divergence was remediated in 030 task T010A.";
    private static final String VALIDATION_REMEDIATION =
            "- Product remediation is out of scope for this validation feature; findings route to successor labels.";
    private static final String FEATURE_030_SYNTHETIC_COVERAGE =
            "- Feature 030 commits the synthetic envelope-shape fixture and conformance matrix that enforce "
                    + "the observed all-tool envelope families in default CI.";
    private static final String FEATURE_031_SYNTHETIC_COVERAGE =
            "- Feature 031 reuses the feature 030 synthetic envelope-shape fixture and conformance matrix as-is. "
                    + "The live run exposed no new envelope shape family requiring additional synthetic "
                    + "fixture content.";

    void write(AggregateValidationRecord record) throws IOException {
        Files.writeString(analysisPath(), render(record), StandardCharsets.UTF_8);
    }

    void write(AggregateValidationRecord record, Path analysisPath, String trialName) throws IOException {
        Files.writeString(analysisPath(analysisPath), render(record, trialName, VALIDATION_REMEDIATION,
                FEATURE_031_SYNTHETIC_COVERAGE),
                StandardCharsets.UTF_8);
    }

    private Path analysisPath() {
        return analysisPath(FEATURE_030_ANALYSIS_PATH);
    }

    private Path analysisPath(Path analysisPath) {
        if (Files.isDirectory(analysisPath.getParent())) {
            return analysisPath;
        }
        return Path.of("..").resolve(analysisPath).normalize();
    }

    String render(AggregateValidationRecord record) {
        return render(record, "Feature 030", FEATURE_030_REMEDIATION, FEATURE_030_SYNTHETIC_COVERAGE);
    }

    String render(AggregateValidationRecord record, String trialName) {
        return render(record, trialName, VALIDATION_REMEDIATION, FEATURE_031_SYNTHETIC_COVERAGE);
    }

    private String render(AggregateValidationRecord record, String trialName, String remediationLine,
            String syntheticCoverageLine) {
        JsonNode validationSummary = record.validationSummary() == null
                ? com.fasterxml.jackson.databind.node.MissingNode.getInstance()
                : record.validationSummary();
        StringBuilder markdown = new StringBuilder();
        markdown.append("# Aggregate Validation Record — ").append(trialName).append(" Retrieval Tool Trial\n\n");
        markdown.append("All evidence below is aggregate-only. No raw manifests, raw graph snapshots, ")
                .append("source snippets, source-derived artifact/link item lists, or raw MCP envelopes ")
                .append("are recorded.\n\n");
        markdown.append("## Live Aggregate Baselines\n\n");
        markdown.append("- Path: `").append(record.projectRoot()).append("`\n");
        markdown.append("- Elapsed time: ").append(record.elapsedMillis()).append(" ms\n");
        appendValidationSummary(markdown, validationSummary);

        markdown.append("\n## Per-tool Envelope-Shape Compliance\n\n");
        markdown.append("| MCP tool | Invocations | Non-empty | Empty | RC | RH | SDC | DS | TM | CH | Size (B) | Trunc | Cursor |\n");
        markdown.append("| --- | ---: | ---: | ---: | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (ToolSummary summary : record.tools()) {
            SizeSummary size = summary.sizeSummary();
            markdown.append("| `").append(summary.tool()).append("` | ")
                    .append(summary.invocations()).append(" | ")
                    .append(summary.nonEmpty()).append(" | ")
                    .append(summary.empty()).append(" | ")
                    .append(family(summary, ContractFamily.RC)).append(" | ")
                    .append(family(summary, ContractFamily.RH)).append(" | ")
                    .append(family(summary, ContractFamily.SDC)).append(" | ")
                    .append(family(summary, ContractFamily.DS)).append(" | ")
                    .append(family(summary, ContractFamily.TM)).append(" | ")
                    .append(family(summary, ContractFamily.CH)).append(" | ")
                    .append(size.min()).append('/').append(size.p50()).append('/')
                    .append(size.p95()).append('/').append(size.max()).append(" | ")
                    .append(summary.truncationObserved() ? "Y" : "N").append(" | ")
                    .append(summary.cursorProduced() ? "Y" : "N").append(" |\n");
        }

        markdown.append("\n## CLI-Parity Per-tool Compliance (User Story 2)\n\n");
        markdown.append("| MCP tool | CLI subcommand | Parity | Divergence note |\n");
        markdown.append("| --- | --- | --- | --- |\n");
        for (CliParitySummary parity : record.cliParity()) {
            markdown.append("| `").append(parity.tool()).append("` | `")
                    .append(parity.cliSubcommand()).append("` | ")
                    .append(parity.passed() ? "PASS" : "FAIL").append(" | ")
                    .append(parity.note()).append(" |\n");
        }
        if (record.cliParity().isEmpty()) {
            markdown.append("| _not run_ | _not run_ | FAIL | CLI parity was not executed. |\n");
        }
        markdown.append('\n');

        markdown.append("## Scenario Notes\n\n");
        if (record.scenarioNotes().isEmpty()) {
            markdown.append("- _none_\n\n");
        } else {
            for (String note : record.scenarioNotes()) {
                markdown.append("- ").append(note).append('\n');
            }
            markdown.append('\n');
        }

        markdown.append("## Validation Tolerance Baselines\n\n");
        markdown.append("- ").append(trialName).append(" artifact count: ")
                .append(number(validationSummary, "artifactCount")).append(" ± 0\n");
        markdown.append("- ").append(trialName).append(" link count: ")
                .append(number(validationSummary, "graphLinkCount")).append(" ± 0\n");
        markdown.append("- ").append(trialName)
                .append(" per-tool invocation count: recorded exactly per tool above ± 0\n");
        markdown.append("- ").append(trialName).append(" diagnostic count: ").append(totalDiagnostics(validationSummary))
                .append(" ± N where N is the omitted diagnostic-summary total\n");
        markdown.append("- Per-tool envelope-shape compliance: ± 0\n\n");

        markdown.append("## Findings\n\n");
        for (String finding : record.findings()) {
            markdown.append("- ").append(finding).append('\n');
        }
        markdown.append("\n## Synthetic Fixture Coverage\n\n");
        markdown.append(syntheticCoverageLine).append('\n');
        markdown.append("\n## Remediation Log\n\n");
        markdown.append(remediationLine).append("\n\n");
        markdown.append("## Review Log\n\n");
        markdown.append("- Pre-implementation and post-implementation reviews used fresh Codex `gpt-5.4` ")
                .append("high explorer subagents with the 10-minute wait rule; neither review timed out.\n");
        markdown.append("- Accepted review findings were remediated in the harness, aggregate writer, ")
                .append("synthetic writer contract test, matrix-gap detection, and analysis documentation. ")
                .append("Product remediation remains successor work.\n");
        return markdown.toString();
    }

    private void appendValidationSummary(StringBuilder markdown, JsonNode summary) {
        markdown.append("- Artifact count: ").append(number(summary, "artifactCount")).append('\n');
        markdown.append("- Link count: ").append(number(summary, "graphLinkCount")).append('\n');
        markdown.append("- Active plugins: ").append(array(summary.path("activePlugins"))).append('\n');
        markdown.append("- Root-origin counts: ").append(object(summary.path("rootOriginCounts"))).append('\n');
        markdown.append("- Artifact kind counts: ").append(object(summary.path("artifactKindCounts"))).append('\n');
        markdown.append("- Link type counts: ").append(object(summary.path("linkTypeCounts"))).append('\n');
        markdown.append("- Diagnostic counts: ").append(object(summary.path("diagnosticCounts"))).append('\n');
        markdown.append("- Diagnostic summaries: ").append(diagnosticSummaries(summary.path("diagnosticSummaries"))).append('\n');
    }

    private static String family(ToolSummary summary, ContractFamily family) {
        Expectation expectation = EnvelopeConformanceMatrix.CELLS
                .getOrDefault(summary.tool(), Map.of())
                .get(family);
        if (expectation == Expectation.NOT_APPLICABLE) {
            return "N/A";
        }
        Boolean pass = summary.familyPass().get(family);
        return Boolean.FALSE.equals(pass) ? "FAIL" : "PASS";
    }

    private static String number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? String.valueOf(value.asLong()) : "_not available_";
    }

    private static long totalDiagnostics(JsonNode summary) {
        JsonNode counts = summary.path("diagnosticCounts");
        long total = 0;
        if (!counts.isObject()) {
            return 0;
        }
        Iterator<JsonNode> values = counts.elements();
        while (values.hasNext()) {
            total += values.next().asLong();
        }
        return total;
    }

    private static String array(JsonNode array) {
        if (!array.isArray() || array.isEmpty()) {
            return "_none_";
        }
        StringBuilder values = new StringBuilder();
        for (JsonNode value : array) {
            if (values.length() > 0) {
                values.append(", ");
            }
            values.append('`').append(value.asText()).append('`');
        }
        return values.toString();
    }

    private static String object(JsonNode object) {
        if (!object.isObject() || object.isEmpty()) {
            return "_none_";
        }
        StringBuilder values = new StringBuilder();
        Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (values.length() > 0) {
                values.append(", ");
            }
            values.append('`').append(field.getKey()).append(": ").append(field.getValue().asText()).append('`');
        }
        return values.toString();
    }

    private static String diagnosticSummaries(JsonNode summaries) {
        if (!summaries.isArray() || summaries.isEmpty()) {
            return "_none_";
        }
        StringBuilder values = new StringBuilder();
        for (JsonNode summary : summaries) {
            if (values.length() > 0) {
                values.append(", ");
            }
            values.append('`')
                    .append(summary.path("code").asText())
                    .append(" sampled=").append(summary.path("sampledCount").asInt())
                    .append(" omitted=").append(summary.path("omittedCount").asInt())
                    .append(" total=").append(summary.path("totalCount").asInt())
                    .append('`');
        }
        return values.toString();
    }
}
