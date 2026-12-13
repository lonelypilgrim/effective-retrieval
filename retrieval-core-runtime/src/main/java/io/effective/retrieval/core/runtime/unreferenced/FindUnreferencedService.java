package io.effective.retrieval.core.runtime.unreferenced;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Feature 191 — the thin shared facade behind BOTH the {@code find_unreferenced} MCP tool and the
 * {@code find-unreferenced} CLI command (constitution V; mirrors {@code RecommendTestsService}).
 * Resolves the active snapshot EXACTLY ONCE per call (182 lesson — the store re-parses per load) and
 * the current generation's manifest active-plugin list (adjudication IMP-3), then delegates to the
 * pure {@link FindUnreferencedReadModel}. Stateless; never throws — an unbound project / missing or
 * unreadable snapshot yields the {@code find_unreferenced.not_indexed} envelope.
 */
public final class FindUnreferencedService {

    private final FindUnreferencedReadModel readModel = new FindUnreferencedReadModel();

    public FindUnreferencedResult find(Path projectRoot, FindUnreferencedRequest request,
                                       GraphSnapshotStore graphStore, IndexingManifestStore manifestStore,
                                       EdgeTypeRegistry registry, String freshness,
                                       EntrypointKindRegistry entrypointKindRegistry) {
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        List<String> activePlugins = resolveActivePlugins(projectRoot, manifestStore);
        return readModel.find(snapshot, request, registry, activePlugins, freshness,
                entrypointKindRegistry);
    }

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

    /**
     * The current generation's active-plugin ids from the on-disk manifest (what actually produced
     * THIS index). Older manifests without {@code activePlugins} fall back to the pluginStatuses ids
     * (the {@code ManifestValidationSummaryMapper} precedent). Missing/unreadable manifest → empty.
     */
    private static List<String> resolveActivePlugins(Path projectRoot, IndexingManifestStore manifestStore) {
        if (projectRoot == null || manifestStore == null) {
            return List.of();
        }
        try {
            return manifestStore.load(IndexingCoordinator.manifestPath(projectRoot))
                    .map(FindUnreferencedService::activePlugins)
                    .orElse(List.of());
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private static List<String> activePlugins(IndexingManifest manifest) {
        if (!manifest.activePlugins().isEmpty()) {
            return manifest.activePlugins();
        }
        return manifest.pluginStatuses().stream().map(PluginStatus::pluginId).toList();
    }
}
