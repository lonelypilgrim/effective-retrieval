package io.effective.retrieval.tests.uncertainty;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T035, US3, SC-003/C-1) — per-surface SERVED goldens: a SERVED MCP-JSON payload AND a SERVED
 * CLI-TEXT rendering per surface (fix-context, impact, describe), round-tripped through the REAL serve path
 * (149 lesson). The two FORMATS are NOT compared against each other (CLI text ≠ MCP JSON, C-1) — each format
 * is asserted on its own surface. O-1 envelope co-residency is checked here on impact + describe.
 */
class UncertaintyServedGoldenTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int ENVELOPE_CEILING = 65536; // 64 KiB describe/impact envelope ceiling (O-1).

    @SuppressWarnings("unchecked")
    private static Map<String, Object> uncertaintyOf(Map<String, Object> payload) {
        return (Map<String, Object>) payload.get("uncertainty");
    }

    private static int bytes(Map<String, Object> payload) throws Exception {
        return MAPPER.writeValueAsBytes(payload).length;
    }

    // ---------- fix-context (full surface) ----------

    @Test
    void fixContextServedMcpJsonCarriesFullBlock() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        FixContextPacket packet = new FixContextReadModel().assemble(snapshot,
                UncertaintyCrossModuleFixtures.SUBJECT);
        Map<String, Object> served = AssembleFixContextTool.toPayload(packet);
        Map<String, Object> u = uncertaintyOf(served);
        assertThat(u.get("clean")).isEqualTo(false);
        assertThat(u.get("heuristicLinkCount")).isEqualTo(2);
        assertThat(u.get("inferredLinkCount")).isEqualTo(1);
        assertThat(u).containsKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
        assertThat(u).doesNotContainKey("reasonSummary");
        assertThat(u.get("note")).isEqualTo("heuristic links present — consider validate_refactoring");
    }

    // ---------- describe (full surface) ----------

    @Test
    void describeServedMcpJsonCarriesFullBlockAndCoResidesUnderEnvelope() throws Exception {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        ArtifactStructure structure = new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(UncertaintyCrossModuleFixtures.SUBJECT), List.of());
        // Feature 230: the enumerated full-surface block is now served only at detailLevel=full (standard
        // collapses it — the deliberate default change). Assert the full shape explicitly.
        Map<String, Object> served = DescribeArtifactStructureTool.toPayload(structure,
                io.effective.retrieval.core.api.model.DetailLevel.FULL);
        Map<String, Object> u = uncertaintyOf(served);
        assertThat(u.get("clean")).isEqualTo(false);
        assertThat(u.get("heuristicLinkCount")).isEqualTo(2);
        assertThat(u).containsKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
        // O-1: block + describe envelope co-resident under 64 KiB.
        assertThat(bytes(served)).isLessThan(ENVELOPE_CEILING);
    }

    @Test
    void describeServedMcpJsonAtStandardCollapsesUncertaintyToCountAndByReason() throws Exception {
        // Feature 230 (US2 AC2): the DEFAULT (standard) served describe payload collapses the uncertainty block
        // to {count, byReason} with count == sum(byReason.count); the enumerated keys are absent.
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        ArtifactStructure structure = new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(UncertaintyCrossModuleFixtures.SUBJECT), List.of());
        Map<String, Object> served = DescribeArtifactStructureTool.toPayload(structure,
                io.effective.retrieval.core.api.model.DetailLevel.STANDARD);
        Map<String, Object> u = uncertaintyOf(served);
        assertThat(u).containsOnlyKeys("count", "byReason");
        assertThat(u).doesNotContainKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byReason = (List<Map<String, Object>>) u.get("byReason");
        int sum = byReason.stream().mapToInt(r -> (int) r.get("count")).sum();
        assertThat(u.get("count")).isEqualTo(sum);
        assertThat(bytes(served)).isLessThan(ENVELOPE_CEILING);
    }

    @Test
    void describeStressTrimsTheBlockToHeadroomSoServedStaysUnderTheEnvelopeCeiling() throws Exception {
        // I-3 (167 remediation) STRESSING co-residency proof: a subject with 200 LONG-id HEURISTIC callees would
        // make the FULL uncertainty block ~near its 48 KiB budget. With a tight 16 KiB describe ceiling, the
        // surface MUST pass its remaining headroom so the block trims and the SERVED response stays ≤ ceiling.
        int ceiling = 16 * 1024;
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.manyLongHeuristicCallees(200);
        ArtifactStructure structure = new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(UncertaintyCrossModuleFixtures.SUBJECT)
                        .withMaxResponseSize(ceiling), List.of());
        // Feature 230: the truncation/headroom proof is about the enumerated full block → assert at full detail.
        Map<String, Object> served = DescribeArtifactStructureTool.toPayload(structure,
                io.effective.retrieval.core.api.model.DetailLevel.FULL);
        Map<String, Object> u = uncertaintyOf(served);
        // the block is present, NOT clean, and trimmed (truncated) under the headroom pressure.
        assertThat(u.get("clean")).isEqualTo(false);
        assertThat(u.get("truncated")).isEqualTo(true);
        // co-residency GUARANTEED: the whole served describe response is ≤ the surface ceiling (and 64 KiB).
        assertThat(bytes(served)).isLessThanOrEqualTo(ceiling);
        assertThat(bytes(served)).isLessThan(ENVELOPE_CEILING);
    }

    // ---------- impact (documented subset) ----------

    @Test
    void impactServedMcpJsonCarriesSubsetAndCoResidesUnderEnvelope() throws Exception {
        List<ImpactHop> hops = List.of(
                new ImpactHop("java.method:H1", "java.method", "h1", 1, "calls", null, Confidence.HEURISTIC),
                new ImpactHop("java.method:E1", "java.method", "e1", 1, "calls", null, Confidence.EXACT),
                new ImpactHop("java.template:V", "java.template", "v", 2, "renders", null, Confidence.INFERRED));
        var block = new UncertaintyReadModel().composeImpactSubset(hops);
        ImpactResult result = new ImpactResult("java.method:Origin#m()", hops,
                GenerationFreshnessState.CURRENT, null, List.of())
                .withUncertainty(UncertaintyViewMapper.toView(block));

        Map<String, Object> served = ImpactTool.toPayload(result);
        Map<String, Object> u = uncertaintyOf(served);
        assertThat(u.get("clean")).isEqualTo(false);
        assertThat(u.get("heuristicLinkCount")).isEqualTo(1);
        assertThat(u.get("inferredLinkCount")).isEqualTo(1);
        assertThat(u.get("reasonSummary")).isEqualTo(List.of("calls", "renders"));
        // C-2: impact OMITS the full-surface-only keys.
        assertThat(u).doesNotContainKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
        // O-1: block + impact envelope co-resident under 64 KiB.
        assertThat(bytes(served)).isLessThan(ENVELOPE_CEILING);

        // SERVED CLI-TEXT golden for impact (a DIFFERENT format — NOT compared to the JSON above, C-1).
        String text = new io.effective.retrieval.cli.commands.ImpactCommand(
                "java.method:Origin#m()", null, null, 8, 0.25, 20, 32768).render(result);
        assertThat(text).contains("uncertainty:");
        assertThat(text).contains("counts: heuristic=1, inferred=1");
        assertThat(text).contains("reasonSummary: [calls, renders]");
    }

    // ---------- CLI-TEXT served goldens for the full surfaces ----------

    @Test
    void fixContextServedCliTextCarriesFullBlock() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        FixContextPacket packet = new FixContextReadModel().assemble(snapshot,
                UncertaintyCrossModuleFixtures.SUBJECT);
        String text = new io.effective.retrieval.cli.commands.FixContextCommand().render(packet);
        assertThat(text).contains("uncertainty:");
        assertThat(text).contains("counts: heuristic=2, inferred=1, interfaceDispatch=0");
        assertThat(text).contains("unpinned: ");
        assertThat(text).contains("note: heuristic links present — consider validate_refactoring");
    }

    @Test
    void describeServedCliTextCarriesFullBlock() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        ArtifactStructure structure = new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(UncertaintyCrossModuleFixtures.SUBJECT), List.of());
        // Feature 230: the enumerated CLI rendering is the detailLevel=full path (standard collapses).
        String text = new io.effective.retrieval.mcp.render.DescribeArtifactStructureRenderer(
                io.effective.retrieval.mcp.render.ResponseFormat.PLAIN)
                .render(structure, io.effective.retrieval.core.api.model.DetailLevel.FULL);
        assertThat(text).contains("Uncertainty");
        assertThat(text).contains("counts: heuristic=2, inferred=1, interfaceDispatch=0");
        assertThat(text).contains("unpinned: ");
    }
}
