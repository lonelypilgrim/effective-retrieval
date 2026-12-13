package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleSet;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRulesConfigLoader;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 086 — the thin shared facade behind BOTH the {@code assemble_fix_context} MCP tool and the
 * {@code fix-context} CLI command (constitution V: one service, two surfaces — mirrors 113's
 * {@link io.effective.retrieval.core.runtime.coverage.TestCoverageService}). Resolves the active snapshot per
 * call via the SAME store the read tools use and delegates composition to the pure {@link FixContextReadModel}.
 *
 * <p>Stateless. Never throws: an unbound project / missing/unreadable snapshot / unknown subject returns the
 * {@code fix_context.not_indexed} envelope (FR-016).
 */
public final class FixContextService {

    private final FixContextReadModel readModel = new FixContextReadModel();
    private final ProjectProfileLoader profileLoader = new ProjectProfileLoader();
    // Feature 181 — the single resolver for .er/risk-rules.yaml (weights + rules in one file).
    private final RiskRulesConfigLoader riskRulesLoader = new RiskRulesConfigLoader();
    // Feature 181 — the 178 edge-type registry, injected by RetrievalRuntimeFactory via the factory-injection
    // pattern (withEdgeTypeRegistry). NON-NULL on every production risk/assemble path (CLI + MCP) so the
    // load-time edge-type validation (FR-005) runs. Null only in a bare no-arg test construction (conservative:
    // edgeCount operands then validate as unknown).
    private EdgeTypeRegistry edgeTypeRegistry;
    // Feature 268: the entrypoint-kind registry, forwarded to the read model so the injected artifact.orphan
    // exclusion matches the production detect_smells path (entrypoint-kind OR role.entry).
    private io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointKindRegistry;

    /** Feature 181: inject the 178 edge-type registry (factory wiring; mirrors {@code withStructureService}). */
    public FixContextService withEdgeTypeRegistry(EdgeTypeRegistry registry) {
        if (registry != null) {
            this.edgeTypeRegistry = registry;
            // Feature 268: forward to the read model's smell-findings injection (same registry detect_smells uses).
            readModel.withSmellRegistries(registry, entrypointKindRegistry);
        }
        return this;
    }

    /** Feature 268: inject the entrypoint-kind registry so the injected artifact.orphan exclusion matches detect_smells. */
    public FixContextService withEntrypointKindRegistry(
            io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry registry) {
        if (registry != null) {
            this.entrypointKindRegistry = registry;
            readModel.withSmellRegistries(edgeTypeRegistry, registry);
        }
        return this;
    }
    // Feature 168 — the singleton recommend_tests authority composed into the evolved ChangePacket.
    private final io.effective.retrieval.core.runtime.recommendtests.RecommendTestsReadModel recommendReadModel =
            new io.effective.retrieval.core.runtime.recommendtests.RecommendTestsReadModel();
    private final ChangePacketReadModel changePacketReadModel = new ChangePacketReadModel();

    /**
     * Compose the bounded fix-context packet for {@code subjectId} against the index at {@code projectRoot}.
     *
     * @param projectRoot the active project root; {@code null} → not-indexed envelope
     * @param subjectId   the subject artifact id (v1: java.method)
     * @param graphStore  the injected snapshot store (same load path the read tools use)
     */
    public FixContextPacket assemble(Path projectRoot, String subjectId, GraphSnapshotStore graphStore) {
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        if (snapshot == null) {
            return readModel.assemble(null, subjectId);
        }
        return basePacket(projectRoot, snapshot, subjectId);
    }

    /**
     * Feature 168 — the EVOLVED overload: compose the base {@link FixContextPacket} + the singleton
     * {@code recommend_tests} result on the SAME loaded snapshot, then delegate to the pure
     * {@link ChangePacketReadModel} for the budget-bounded, reconciled, omission-accounted packet. {@code
     * tokenBudget} null ⇒ NO token budget applied (the FULL evolved packet, 256 KiB ceiling only). {@code
     * intent} null/blank/unknown ⇒ {@link Intent#NEUTRAL}.
     */
    public FixContextPacket assemble(Path projectRoot, String subjectId, Integer tokenBudget, Intent intent,
                                     GraphSnapshotStore graphStore) {
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        if (snapshot == null) {
            return readModel.assemble(null, subjectId);
        }
        FixContextPacket base = basePacket(projectRoot, snapshot, subjectId);
        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult tests =
                recommendReadModel.materialize(snapshot, List.of(subjectId), true, 50);
        return changePacketReadModel.assemble(base, tests, tokenBudget, intent);
    }

    /** Load the active snapshot via the SAME store the read tools use; null on any unbound/unreadable path. */
    private static GraphSnapshot resolveSnapshot(Path projectRoot, GraphSnapshotStore graphStore) {
        if (projectRoot == null || graphStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Compose the un-evolved base packet (the 086/153/156/166 path) from an already-loaded snapshot. */
    private FixContextPacket basePacket(Path projectRoot, GraphSnapshot snapshot, String subjectId) {
        // Feature 153 (I3) + 156 (FR-005/Q2): the query-time profile load — load BOTH the changeRisk weight
        // override (for the risk block) AND the packing role/confidence override (for FR-002 selection). One
        // pluginSettings read; the SAME configWarnings list collects both the changeRisk.* and packing.*
        // CLOSED codes (the read model partitions the packing subset into packingEvidence).
        List<String> configWarnings = new ArrayList<>();
        Map<String, Object> pluginSettings = loadPluginSettings(projectRoot);
        // Feature 181 — the risk weights AND rules now come from .er/risk-rules.yaml (ONE source, FR-009).
        // The loader collects the CLOSED changeRisk.* + riskRules.* diagnostics onto the SAME configWarnings
        // list (the read model partitions the packing.* subset into packingEvidence and the risk subset onto
        // the risk block).
        RiskRuleSet riskRuleSet = riskRulesLoader.resolve(projectRoot, edgeTypeRegistry, configWarnings::add);
        PackingWeights packingWeights = PackingWeights.fromProfile(pluginSettings, configWarnings::add);
        // Feature 166 — load the negative-constraints config from the SAME pluginSettings; its CLOSED
        // negative.config.* warnings live in a SEPARATE list surfaced on the block's own configWarnings.
        List<String> negativeWarnings = new ArrayList<>();
        io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig negativeConfig =
                io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig
                        .fromProfile(pluginSettings, negativeWarnings::add);
        return readModel.assemble(snapshot, subjectId, riskRuleSet, packingWeights, configWarnings,
                negativeConfig, negativeWarnings);
    }

    /**
     * Feature 181 (FR-012) — compose the standalone {@code risk} block for {@code subjectId} via the SAME
     * loader + provider + engine the {@code assemble} path uses (ONE service path). Routes through
     * {@link #basePacket} and returns the {@code RiskBlock} (or null on a non-ok/not-indexed envelope). The CLI
     * {@code risk} operator serializes this, so the standalone operator and the embed are byte-identical.
     */
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(
            Path projectRoot, String subjectId, GraphSnapshotStore graphStore) {
        FixContextPacket packet = assemble(projectRoot, subjectId, graphStore);
        return packet.risk();
    }

    /** Load {@code pluginSettings} once (DEFAULT-empty on load failure). */
    private Map<String, Object> loadPluginSettings(Path projectRoot) {
        List<Diagnostic> profileDiagnostics = new ArrayList<>();
        try {
            return profileLoader.loadPluginSettings(projectRoot, profileDiagnostics);
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }
}
