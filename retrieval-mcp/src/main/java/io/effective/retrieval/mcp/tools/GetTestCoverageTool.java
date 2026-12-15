package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestReferencePayload;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 113: the {@code get_test_coverage} MCP tool — deterministic, no-LLM confidence-labeled
 * test→production coverage for ONE artifact. Delegates to the SHARED coverage service (the same path the CLI
 * {@code test-coverage} command uses) and maps the bounded {@link TestCoverageView} to the JSON payload
 * declared by {@code get_test_coverage.schema.json}.
 *
 * <p>Reads the persisted graph (NOT a re-run resolver): per a {@code test.junit.method} subject it returns
 * the production methods it COVERS via outgoing {@code calls} edges (single-impl interface methods credited to
 * their impl per the persisted 064 redirect); per a {@code java.method}/{@code java.class} subject it returns
 * the COVERING tests. Naming-only coverage stays HEURISTIC and NEVER overrides a call-evidence edge. Bounded:
 * entries capped + {@code truncated}/{@code omittedCount}/{@code followupHandle}; returns
 * {@code test_coverage.not_indexed} when nothing is bound/indexed or the subject is unknown.
 */
public class GetTestCoverageTool {
    static final int MAX_RESPONSE_SIZE = 262_144;
    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Report confidence-labeled test-to-production coverage for one artifact from persisted graph edges.";

    public static final String MANUAL =
            "Experimental testReferences on explicit production classes identify test types only. Each item carries "
            + "a source witness and a local test owner, never a run hint or proof of a call. Merge itemsDefaults into "
            + "each item before reading it. A partial or absent section is inconclusive. "
            + "Deterministic, no-LLM confidence-labeled test->production coverage for ONE artifact. Reads the "
            + "persisted graph (NOT a re-run resolver): for a test.junit.method subject it returns the "
            + "production java.method s it COVERS via outgoing `calls` edges (single-implementor interface "
            + "methods credited to their impl per the persisted 064 redirect); for a java.method/java.class "
            + "subject it returns the tests that COVER it via incoming `calls`/`tests` edges. Each entry is "
            + "labeled evidence (call-evidence | naming-only) + confidence (EXACT|INFERRED|HEURISTIC). "
            + "Naming-only FooTest->Foo coverage stays HEURISTIC and NEVER overrides or hides a call-evidence "
            + "edge. Un-redirected interface call targets are flagged interfaceCoverage ambiguity, not fanned "
            + "out to all implementors. Auto-improves as `calls` recall improves (it reads the graph, not the "
            + "resolver). Pass pageInfo.cursor as cursor with the same subject and root to continue. Returns "
            + "direct pages by default. To defer on the active project pass deliveryPolicy=defer. "
            + "Read the whole page via read_cached_result without include or a reduced bound before continuing. "
            + "Returns test_coverage.not_indexed when nothing is bound/indexed or the subject is unknown.";

    private final McpRetrievalFacade facade;

    public GetTestCoverageTool() {
        this.facade = null;
    }

    public GetTestCoverageTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "get_test_coverage";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("get_test_coverage", DESCRIPTION,
                "mcp/tools/get_test_coverage.schema.json", "mcp/tools/get_test_coverage.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("test-coverage", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        return toPayload(serve(input).read().view());
    }

    public static io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request(String cursor) {
        return new io.effective.retrieval.core.runtime.coverage.CoveragePageRequest(cursor, view -> {
            try {
                var size = io.effective.retrieval.core.runtime.output.CompactJsonSizer.measure(
                        toPayload(view), MAX_RESPONSE_SIZE);
                return size.exceededLimit() ? MAX_RESPONSE_SIZE + 1 : size.bytes();
            } catch (java.io.IOException e) {
                return -1;
            }
        });
    }

    public McpRetrievalFacade.ServedCoverage serve(Map<String,Object> input) {
        if (facade == null) {
            throw new IllegalStateException("GetTestCoverageTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 179 (US5/FR-038): STANDARD (the single default) is a documented NO-OP for
        // get_test_coverage, but an UNKNOWN detailLevel VALUE is still rejected (no silent fallback).
        // Absent-arg behavior is byte-identical to the legacy projection no-op (parse-to-validate only).
        io.effective.retrieval.core.api.model.DetailLevel.parse(string(values, "detailLevel", null));
        String subjectId = string(values, "artifactId", "");
        String projectRoot = string(values, "projectRoot", "");
        String cursor = values.containsKey("cursor") ? values.get("cursor") instanceof String text ? text : "" : null;
        return facade.coveragePage(subjectId, projectRoot.isBlank() ? null : Path.of(projectRoot), request(cursor));
    }

    /** Maps the bounded read-model value to the JSON output payload (get_test_coverage.schema.json). */
    public static Map<String, Object> toPayload(TestCoverageView view) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", view.status());
        payload.put("subjectId", view.subjectId());
        payload.put("subjectKind", view.subjectKind());
        payload.put("direction", view.direction());

        List<Map<String, Object>> entries = new ArrayList<>();
        for (CoverageEntry entry : view.entries()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("targetId", entry.targetId());
            e.put("targetKind", entry.targetKind());
            e.put("targetName", entry.targetName());
            e.put("evidence", entry.evidence());
            e.put("confidence", entry.confidence());
            e.put("interfaceCoverage", entry.interfaceCoverage());
            entries.add(e);
        }
        payload.put("entries", entries);

        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("callEvidenceCount", view.notes().callEvidenceCount());
        notes.put("namingOnlyCount", view.notes().namingOnlyCount());
        notes.put("interfaceAmbiguityCount", view.notes().interfaceAmbiguityCount());
        notes.put("droppedRedundantNaming", view.notes().droppedRedundantNaming());
        payload.put("notes", notes);

        payload.put("truncated", view.truncated());
        payload.put("omittedCount", view.omittedCount());
        payload.put("followupHandle", view.followupHandle());
        // Feature 200: serialize the view's explanatory diagnostics via the SAME DiagnosticCompactor path
        // the impact tool uses. compact(...) returns null for an empty list, so the key is omitted on the
        // common non-empty/covered case (additive: present ONLY on the honest-empty results).
        List<Map<String, Object>> diagnostics = DiagnosticCompactor.compact(view.diagnostics());
        if (diagnostics != null) {
            payload.put("diagnostics", diagnostics);
        }
        // Feature 083: the unified pageInfo envelope (CONCISE is a documented NO-OP for coverage).
        payload.put("pageInfo", view.pageInfo() == null ? null : PageInfoPayload.of(view.pageInfo()));
        // Feature 156 (FR-014, OBSERVABILITY-ONLY): the single degenerate-basis packingEvidence block — emitted
        // ONLY on truncation (absent otherwise, preserving byte-identity). Shared renderer with fix-context.
        if (view.packingEvidence() != null) {
            payload.put("packingEvidence", AssembleFixContextTool.packingEvidencePayload(view.packingEvidence()));
        }
        // Feature 230 (FR-001): the additive coverageSummary orientation block — present ONLY on a non-empty
        // result (the read model leaves it null on empty, so the key is OMITTED — canonical-parity AC3).
        if (view.coverageSummary() != null) {
            payload.put("coverageSummary", coverageSummaryPayload(view.coverageSummary()));
        }
        if (view.testReferences() != null) {
            var refs = TestReferencePayload.fit(view.testReferences(),payload,262144);
            if (refs != null) payload.put("testReferences", TestReferencePayload.of(refs));
        }
        return payload;
    }

    /** Feature 230 — map the additive {@link TestCoverageView.CoverageSummary} to its JSON payload. */
    private static Map<String, Object> coverageSummaryPayload(TestCoverageView.CoverageSummary summary) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", summary.total());
        List<Map<String, Object>> byContainer = new ArrayList<>();
        for (TestCoverageView.ContainerCount cc : summary.byContainer()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("container", cc.container());
            c.put("count", cc.count());
            byContainer.add(c);
        }
        out.put("byContainer", byContainer);
        out.put("distinctContainerCount", summary.distinctContainerCount());
        out.put("byContainerOmittedCount", summary.byContainerOmittedCount());
        List<Map<String, Object>> topEntries = new ArrayList<>();
        for (TestCoverageView.TopEntry te : summary.topEntries()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("targetId", te.targetId());
            t.put("targetKind", te.targetKind());
            t.put("evidence", te.evidence());
            t.put("confidence", te.confidence());
            topEntries.add(t);
        }
        out.put("topEntries", topEntries);
        return out;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }
}
