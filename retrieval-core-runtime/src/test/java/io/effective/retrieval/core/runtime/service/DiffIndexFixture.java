package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 531 (T011): an index over a real git work tree, built the way the indexer leaves it: a graph snapshot whose
 * artifacts carry primary-evidence line spans, and a fact cache holding each indexed file's content hash.
 */
public final class DiffIndexFixture {

    private final Path projectRoot;
    private final List<Artifact> artifacts = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();
    private final Map<String, String> fileHashes = new LinkedHashMap<>();
    private String factCacheOwner = "generation-1";

    public DiffIndexFixture(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    /** Records {@code content} as the indexed bytes of {@code path} (its fact-cache content hash). */
    public DiffIndexFixture file(String path, String content) {
        fileHashes.put(path, FileFactCache.contentHash(content.getBytes(StandardCharsets.UTF_8)));
        return this;
    }

    /** An artifact of {@code kind} whose primary evidence spans {@code start..end} of {@code path}. */
    public DiffIndexFixture artifact(String id, String kind, String path, int start, int end) {
        String name = id.substring(Math.max(id.lastIndexOf('#'), id.lastIndexOf('.')) + 1).replace("()", "");
        artifacts.add(new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, path + ":L" + start + "-L" + end, Map.of(), "diff-fixture", "generation-1",
                List.of(new Evidence("diff-fixture", path, start, end, name, "fixture", Confidence.EXACT))));
        return this;
    }

    /** The generation the fact cache header names (the indexer writes the snapshot's own; tests may differ). */
    public DiffIndexFixture factCacheOwner(String generationId) {
        this.factCacheOwner = generationId;
        return this;
    }

    public DiffIndexFixture link(String sourceId, String targetId, String type) {
        links.add(new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "diff-fixture", "generation-1", List.of(new Evidence("diff-fixture",
                        "src/link.java", 1, 1, type, "fixture", Confidence.EXACT))));
        return this;
    }

    /** Writes the snapshot, manifest, Lucene index and fact cache, and returns a service over them. */
    public RetrievalService build() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest(
                "generation-1", artifacts.size(), Map.of(), List.of(), List.of(), "2026-12-03T00:00:00Z"));
        Map<String, FileFactCache.FileFactEntry> entries = new LinkedHashMap<>();
        fileHashes.forEach((path, hash) -> entries.put(path,
                new FileFactCache.FileFactEntry(hash, List.of(), List.of(), List.of("java"), List.of())));
        FileFactCache.save(IndexingCoordinator.workspacePath(projectRoot), new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java"), "h",
                        factCacheOwner),
                entries, Map.of(), List.of()));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                new IndexingManifestStore(), projectRoot);
    }
}
