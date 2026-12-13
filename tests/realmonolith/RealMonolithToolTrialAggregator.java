package realmonolith;

import com.fasterxml.jackson.databind.JsonNode;
import fixtures.EnvelopeShapeFixtures.ContractFamily;
import fixtures.EnvelopeShapeFixtures.EnvelopeConformanceMatrix;
import fixtures.EnvelopeShapeFixtures.Expectation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class RealMonolithToolTrialAggregator {
    private final Path projectRoot;
    private final String successorPrefix;
    private final String noFindingsText;
    private final List<String> findings = new ArrayList<>();
    private final List<String> scenarioNotes = new ArrayList<>();
    private final Map<String, MutableToolSummary> tools = new LinkedHashMap<>();
    private final Map<String, CliParitySummary> cliParity = new LinkedHashMap<>();
    private JsonNode validationSummary;
    private long elapsedMillis;

    RealMonolithToolTrialAggregator(Path projectRoot) {
        this(projectRoot, "031-or-later",
                "\"no findings\" — all executed feature 030 tool scenarios conformed to the 030 matrix.", true);
    }

    RealMonolithToolTrialAggregator(Path projectRoot, String trialName, String successorPrefix) {
        this(projectRoot, successorPrefix,
                "\"no new findings\" — all executed " + trialName
                        + " tool scenarios conformed to the 030 matrix.", true);
    }

    private RealMonolithToolTrialAggregator(
            Path projectRoot,
            String successorPrefix,
            String noFindingsText,
            boolean ignored
    ) {
        this.projectRoot = projectRoot;
        this.successorPrefix = successorPrefix;
        this.noFindingsText = noFindingsText;
        for (String tool : EnvelopeConformanceMatrix.TOOLS) {
            tools.put(tool, new MutableToolSummary(tool));
        }
    }

    void recordIndexSummary(JsonNode indexResult, long elapsedMillis) {
        this.elapsedMillis = elapsedMillis;
        validationSummary = indexResult.path("validationSummary");
    }

    void finding(String finding) {
        findings.add(finding);
    }

    void recordMatrixGaps(Collection<String> activeToolNames) {
        Set<String> matrixTools = Set.copyOf(EnvelopeConformanceMatrix.TOOLS);
        for (String tool : activeToolNames.stream().sorted().toList()) {
            if (!matrixTools.contains(tool)) {
                findings.add("`" + tool + "` is active in the default MCP gateway but absent from the 030 "
                        + "envelope-conformance matrix. Label: `" + successorPrefix
                        + "-envelope-shape-fix:" + tool + ":matrix-gap`.");
            }
        }
    }

    void recordScenarioNotApplicable(String tool, String scenario, String note) {
        scenarioNotes.add("`" + tool + "` " + scenario + " scenario not applicable: " + note);
    }

    void recordCliParity(String tool, String cliSubcommand, boolean passed, String note) {
        cliParity.put(tool, new CliParitySummary(tool, cliSubcommand, passed, note));
        if (!passed) {
            findings.add("`" + tool + "` CLI parity divergence: " + note
                    + ". Label: `" + successorPrefix + "-mcp-cli-parity-fix:" + tool + "`.");
        }
    }

    void record(String tool, String scenario, JsonNode envelope) {
        MutableToolSummary summary = tools.computeIfAbsent(tool, MutableToolSummary::new);
        summary.invocations++;
        if ("non-empty".equals(scenario)) {
            summary.nonEmpty++;
        }
        if ("empty".equals(scenario)) {
            summary.empty++;
        }
        summary.responseSizes.add(envelope.path("responseSizeBytes").asInt(serializedApproximation(envelope)));
        summary.truncationObserved |= familyPresent(ContractFamily.TM, envelope) && envelope.path("truncated").asBoolean(false);
        summary.cursorProduced |= familyPresent(ContractFamily.CH, envelope);

        Map<ContractFamily, Expectation> row = EnvelopeConformanceMatrix.CELLS.get(tool);
        if (row == null) {
            findings.add("Unknown tool observed: `" + tool + "`.");
            return;
        }
        row.forEach((family, expectation) -> {
            boolean present = familyPresent(family, envelope);
            if (expectation == Expectation.M_SCHEMA && !present) {
                summary.familyPass.put(family, false);
                findings.add("`" + tool + "` missing schema-required family `" + family + "` in " + scenario
                        + " scenario. Label: `" + successorPrefix + "-envelope-shape-fix:" + tool + ":" + family + "`.");
            } else if (expectation == Expectation.NOT_APPLICABLE && present) {
                summary.familyPass.put(family, false);
                findings.add("`" + tool + "` exposed inapplicable family `" + family + "` in " + scenario
                        + " scenario. Label: `" + successorPrefix + "-envelope-shape-fix:" + tool + ":" + family + "`.");
            }
        });
    }

    AggregateValidationRecord snapshot() {
        List<ToolSummary> summaries = tools.values().stream()
                .map(MutableToolSummary::snapshot)
                .toList();
        List<String> finalFindings = findings.isEmpty() ? List.of(noFindingsText) : List.copyOf(findings);
        return new AggregateValidationRecord(projectRoot, validationSummary, elapsedMillis, summaries,
                List.copyOf(cliParity.values()), finalFindings, List.copyOf(scenarioNotes));
    }

    private static int serializedApproximation(JsonNode envelope) {
        return envelope == null ? 0 : envelope.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static boolean familyPresent(ContractFamily family, JsonNode envelope) {
        return switch (family) {
            case RC -> present(envelope, "responseConfidence");
            case RH -> present(envelope, "refinementHints");
            case SDC -> hasDiagnosticWithPrefix(envelope, "search.");
            case DS -> present(envelope, "diagnosticSummaries")
                    || present(envelope.path("validationSummary"), "diagnosticSummaries");
            case TM -> present(envelope, "truncated") || present(envelope, "truncation")
                    || present(envelope.path("validationSummary"), "truncated")
                    || present(envelope.path("validationSummary"), "truncation");
            case CH -> present(envelope, "continuation");
        };
    }

    private static boolean present(JsonNode envelope, String field) {
        JsonNode value = envelope.path(field);
        return !value.isMissingNode() && !value.isNull();
    }

    private static boolean hasDiagnosticWithPrefix(JsonNode envelope, String prefix) {
        JsonNode diagnostics = envelope.path("diagnostics");
        if (!diagnostics.isArray()) {
            JsonNode counts = envelope.path("validationSummary").path("diagnosticCounts");
            if (!counts.isObject()) {
                return false;
            }
            var names = counts.fieldNames();
            while (names.hasNext()) {
                if (names.next().startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
        for (JsonNode diagnostic : diagnostics) {
            if (diagnostic.isTextual() && diagnostic.asText().startsWith(prefix)) {
                return true;
            }
            if (diagnostic.path("code").asText("").startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    record AggregateValidationRecord(
            Path projectRoot,
            JsonNode validationSummary,
            long elapsedMillis,
            List<ToolSummary> tools,
            List<CliParitySummary> cliParity,
            List<String> findings,
            List<String> scenarioNotes
    ) {
    }

    record CliParitySummary(String tool, String cliSubcommand, boolean passed, String note) {
    }

    record ToolSummary(
            String tool,
            int invocations,
            int nonEmpty,
            int empty,
            Map<ContractFamily, Boolean> familyPass,
            SizeSummary sizeSummary,
            boolean truncationObserved,
            boolean cursorProduced
    ) {
    }

    record SizeSummary(int min, int p50, int p95, int max) {
        static SizeSummary from(List<Integer> values) {
            if (values.isEmpty()) {
                return new SizeSummary(0, 0, 0, 0);
            }
            List<Integer> sorted = values.stream().sorted().toList();
            return new SizeSummary(sorted.get(0), percentile(sorted, 50), percentile(sorted, 95),
                    sorted.get(sorted.size() - 1));
        }

        private static int percentile(List<Integer> sorted, int percentile) {
            int index = Math.min(sorted.size() - 1,
                    (int) Math.ceil((percentile / 100.0) * sorted.size()) - 1);
            return sorted.get(Math.max(0, index));
        }
    }

    private static final class MutableToolSummary {
        private final String tool;
        private final Map<ContractFamily, Boolean> familyPass = new LinkedHashMap<>();
        private final List<Integer> responseSizes = new ArrayList<>();
        private int invocations;
        private int nonEmpty;
        private int empty;
        private boolean truncationObserved;
        private boolean cursorProduced;

        private MutableToolSummary(String tool) {
            this.tool = tool;
            for (ContractFamily family : ContractFamily.values()) {
                familyPass.put(family, true);
            }
        }

        private ToolSummary snapshot() {
            Map<ContractFamily, Boolean> ordered = familyPass.entrySet().stream()
                    .sorted(Comparator.comparing(entry -> entry.getKey().name()))
                    .collect(LinkedHashMap::new,
                            (map, entry) -> map.put(entry.getKey(), entry.getValue()),
                            LinkedHashMap::putAll);
            return new ToolSummary(tool, invocations, nonEmpty, empty, ordered,
                    SizeSummary.from(responseSizes), truncationObserved, cursorProduced);
        }
    }
}
