package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ValidateRefactoringCommand;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.ChangeType;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.ValidateRefactoringReadModel;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, FR-012 / TQ-006 / Story 2 AC5) — MCP↔CLI parity for a PROMOTED {@code java.caller} finding: a
 * bytecode-confirmed (EXACT) caller escalated to BREAKING surfaces identically on the MCP tool payload and the
 * CLI render. Both surfaces consume the SINGLE shared {@link ValidateRefactoringReadModel} result, so the
 * promoted finding's severity, echoed confidence, and evidence are identical across the two surfaces with no
 * surface-specific divergence. Builds the snapshot directly (a deterministic confirmed-caller graph) rather
 * than compiling bytecode, so the promotion path is exercised without an ASM fixture.
 */
class ValidateRefactoringBandParityTest {

    private static final String GEN = "generation-cg3-parity";
    private static final String SUBJECT = "java.method:org.x.Target#t()";
    private static final String CALLER = "java.method:org.x.A#m()";

    @Test
    void promotedCallerFindingIsIdenticalAcrossMcpAndCli() {
        GraphSnapshot snapshot = confirmedCallerSnapshot();
        ValidationResult result = new ValidateRefactoringReadModel()
                .validate(snapshot, SUBJECT, ChangeType.DELETE, null, null, null, true);

        // The single shared result already carries the promotion.
        Finding promoted = result.findings().stream()
                .filter(f -> f.dependentId().equals(CALLER))
                .findFirst().orElseThrow(() -> new AssertionError("no caller finding: " + result.findings()));
        assertThat(promoted.severity().name()).isEqualTo("BREAKING");
        assertThat(promoted.confidence()).isEqualTo("EXACT");

        // MCP surface: the tool payload reflects the promoted finding's severity/confidence/evidence.
        Map<String, Object> payload = ValidateRefactoringTool.toPayload(result);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> payloadFindings = (List<Map<String, Object>>) payload.get("findings");
        Map<String, Object> mcpCaller = payloadFindings.stream()
                .filter(f -> CALLER.equals(f.get("dependentId")))
                .findFirst().orElseThrow(() -> new AssertionError("no MCP caller finding: " + payloadFindings));
        assertThat(mcpCaller.get("severity")).isEqualTo("BREAKING");
        assertThat(mcpCaller.get("confidence")).isEqualTo("EXACT");

        // CLI surface: the rendered text reflects the SAME promoted finding (severity + confidence + evidence).
        String cli = new ValidateRefactoringCommand().render(result);
        assertThat(cli).contains("[BREAKING] java.caller  " + CALLER + "  (EXACT, calls)");
        assertThat(cli).contains("evidence: A.java:9");

        // No surface-specific divergence: the MCP payload's confidence/severity match the CLI's rendered ones,
        // both derived from the one shared finding.
        assertThat(mcpCaller.get("confidence")).isEqualTo(promoted.confidence());
        assertThat(mcpCaller.get("severity")).isEqualTo(promoted.severity().name());
        assertThat(cli).contains("(" + promoted.confidence() + ", " + promoted.linkType() + ")");
    }

    private static GraphSnapshot confirmedCallerSnapshot() {
        Artifact target = method(SUBJECT, "t", "T.java");
        Artifact caller = method(CALLER, "m", "A.java");
        Evidence ev = new Evidence("java-source", "A.java", 9, 9, "t()", "call", Confidence.EXACT);
        Link confirmed = new Link("calls:" + CALLER + "->" + SUBJECT, CALLER, SUBJECT, "calls",
                Confidence.EXACT, "call reason",
                Map.of("resolutionStrategy", "bytecode-confirmed", "targetPrecision", "bytecode-confirmed"),
                "java-source", GEN, List.of(ev));
        return new GraphSnapshotStore().build(GEN, GEN, List.of(target, caller), List.of(confirmed));
    }

    private static Artifact method(String id, String name, String sourcePath) {
        Evidence ev = new Evidence("test", sourcePath, 10, 20, "snippet", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, name, name, name, sourcePath, Map.of(), "test",
                GEN, List.of(ev));
    }
}
