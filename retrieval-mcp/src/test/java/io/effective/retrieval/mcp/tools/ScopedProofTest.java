package io.effective.retrieval.mcp.tools;

import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.FEIGN;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P3;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScopedProofTest {
    @TempDir Path root;

    private ExplainRelatedTool tool() {
        return new ExplainRelatedTool(new McpRetrievalFacade(ReverseHopWalkFixture.withShortcuts(root)));
    }

    private static ProofTrace ask(ExplainRelatedTool tool, String from, String to, String direction,
                                  List<String> scope, int depth) {
        Map<String, Object> args = new HashMap<>(Map.of("from", from, "to", to,
                "direction", direction, "maxDepth", depth, "maxPaths", 1));
        if (scope != null) args.put("allowedLinkTypes", scope);
        return (ProofTrace) tool.handle(args);
    }

    @Test
    void forbiddenShortcutCannotConsumeTheOnlySlotAndTheWarmWalkStaysScoped() {
        ExplainRelatedTool tool = tool();
        ProofTrace full = ask(tool, P1, P3, "forward", null, 2);
        assertThat(full.paths().getFirst().hops()).extracting(ProofHop::linkType).containsExactly(FEIGN);
        assertThat(ExplainRelatedTool.toPayload(full)).doesNotContainKey("allowedLinkTypes");
        ProofTrace via = ask(tool, P1, P3, "forward", List.of(" calls ", "calls", "Z"), 2);
        assertThat(via.paths()).hasSize(1);
        List<ProofHop> hops = via.paths().getFirst().hops();
        assertThat(hops).extracting(ProofHop::sourceId).containsExactly(P1, P2);
        assertThat(hops).extracting(ProofHop::targetId).containsExactly(P2, P3);
        assertThat(hops).extracting(ProofHop::linkType).containsExactly("calls", "calls");
        assertThat(hops).noneMatch(ProofHop::reversed);
        assertThat(via.evidencePacket()).extracting(EvidenceRecord::lineStart).containsExactly(21, 22);
        assertThat(ExplainRelatedTool.toPayload(via)).containsEntry("allowedLinkTypes", List.of("Z", "calls"));
        assertThat(via.generationId()).isEqualTo(full.generationId());
        assertThat(ask(tool, P1, P3, "forward", List.of(), 2)).isEqualTo(full);
        assertThat(ask(tool, P1, P3, "forward", List.of("Z", "calls"), 2)).isEqualTo(via);
    }

    @Test
    void reverseAndBothIgnoreForwardDecoyAndPreserveActualWitnessLines() {
        ExplainRelatedTool tool = tool();
        for (String direction : List.of("reverse", "both")) {
            ProofTrace proof = ask(tool, P3, P1, direction, List.of("calls"), 2);
            assertThat(proof.paths()).hasSize(1);
            List<ProofHop> hops = proof.paths().getFirst().hops();
            assertThat(hops).extracting(ProofHop::linkType).containsExactly("calls", "calls");
            assertThat(hops).extracting(ProofHop::sourceId).containsExactly(P3, P2);
            assertThat(hops).extracting(ProofHop::targetId).containsExactly(P2, P1);
            assertThat(hops).allMatch(ProofHop::reversed);
            assertThat(hops).extracting(ProofHop::confidence).containsExactly("INFERRED", "EXACT");
            assertThat(proof.evidencePacket()).extracting(EvidenceRecord::lineStart).containsExactly(22, 21);
            assertThat(hops.getLast().invocationForm()).isEqualTo("direct");
        }
    }

    @Test
    void noScopedRouteCannotImplyGlobalAbsence() {
        ExplainRelatedTool tool = tool();
        for (ProofTrace miss : List.of(
                ask(tool, P1, P3, "forward", List.of("CALLS"), 2),
                ask(tool, P1, P3, "forward", List.of("calls"), 1),
                ask(tool, P3, P1, "forward", List.of("calls"), 2))) {
            assertThat(miss.paths()).isEmpty();
            assertThat(miss.evidencePacket()).isEmpty();
            assertThat(miss.whyNot().reason()).isEqualTo(WhyNot.NO_PATH_WITHIN_BOUNDS);
            assertThat(miss.whyNot().message()).contains("allowedLinkTypes");
        }
        ProofTrace self = ask(tool, P1, P1, "both", List.of("calls"), 2);
        assertThat(self.whyNot().reason()).isEqualTo(WhyNot.SELF_REFERENCE);
        assertThat(self.generationId()).isNull();
    }

    @Test
    void scopeCannotTurnAnUnavailableGenerationIntoAMiss() {
        var service = new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), root);
        var tool = new ExplainRelatedTool(new McpRetrievalFacade(service));
        ProofTrace control = ask(tool, P1, P3, "forward", null, 2);
        ProofTrace scoped = ask(tool, P1, P3, "forward", List.of("calls"), 2);
        assertThat(scoped.whyNot().reason()).isEqualTo(WhyNot.NOT_INDEXED);
        assertThat(scoped.whyNot()).isEqualTo(control.whyNot());
        assertThat(scoped.diagnostics()).contains("retrieval.not_indexed").isEqualTo(control.diagnostics());
        assertThat(scoped.generationId()).isNull();
        assertThat(scoped.paths()).isEmpty();
        assertThat(scoped.evidencePacket()).isEmpty();
        assertThat(ExplainRelatedTool.toPayload(scoped)).containsEntry("allowedLinkTypes", List.of("calls"));
    }

    @Test
    void explicitTypeOptsIntoAnOtherwiseExcludedImport() {
        ExplainRelatedTool tool = new ExplainRelatedTool(new McpRetrievalFacade(ImportOnlyWalkFixture.service(root)));
        String from = ImportOnlyWalkFixture.V;
        String to = ImportOnlyWalkFixture.T;
        assertThat(ask(tool, from, to, "forward", List.of(), 1).paths()).isEmpty();
        ProofTrace result = ask(tool, from, to, "forward", List.of(ImportOnlyWalkFixture.TYPE), 1);
        assertThat(result.paths()).hasSize(1);
        ProofHop hop = result.paths().getFirst().hops().getFirst();
        assertThat(hop.linkType()).isEqualTo(ImportOnlyWalkFixture.TYPE);
        assertThat(hop.linkSites()).containsExactly("import-unused");
    }

    @Test
    void invalidTargetScopeIsNeverCoercedToAnUnfilteredRequest() {
        var rejecting = new McpRetrievalFacade(new RetrievalService()) {
            @Override
            public ProofTrace explainRelated(io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest req) {
                throw new AssertionError("malformed request dispatched");
            }
        };
        var tool = new ExplainRelatedTool(rejecting);
        for (Object bad : Arrays.asList(null, 1, "calls", List.of(false), List.of("calls", ""),
                List.of("   "), Arrays.asList("calls", null), Map.of("calls", true))) {
            Map<String, Object> args = new HashMap<>(Map.of("from", P1, "to", P3));
            args.put("allowedLinkTypes", bad);
            Map<?, ?> refusal = (Map<?, ?>) tool.handle(args);
            assertThat(refusal.get("error")).isEqualTo("invalid_parameters");
            assertThat(refusal.get("tool")).isEqualTo("explain_related");
        }
    }
}
