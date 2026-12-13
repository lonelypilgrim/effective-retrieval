package io.effective.retrieval.mcp.madd;

import java.util.function.Supplier;

/**
 * Feature 179 — the per-gateway MADD context: the {@link McpResultCache}, the {@link MaddConfig},
 * and read-time suppliers for the current binding + generation identities (read at the seam to
 * STAMP {@code snapshotId} and at handle-read time to validate staleness, FR-030/FR-031/FR-032).
 *
 * <p>The suppliers wrap {@code McpRetrievalFacade} accessors so MADD does not depend on the facade
 * type directly and stays test-injectable.
 */
public final class MaddContext {
    private final McpResultCache cache;
    private final MaddConfig config;
    private final Supplier<String> artifactGenerationSupplier;
    private final Supplier<String> graphGenerationSupplier;
    private final Supplier<String> bindingSupplier;

    public MaddContext(
            McpResultCache cache,
            MaddConfig config,
            Supplier<String> artifactGenerationSupplier,
            Supplier<String> graphGenerationSupplier,
            Supplier<String> bindingSupplier
    ) {
        this.cache = cache;
        this.config = config;
        this.artifactGenerationSupplier = artifactGenerationSupplier;
        this.graphGenerationSupplier = graphGenerationSupplier;
        this.bindingSupplier = bindingSupplier;
    }

    public McpResultCache cache() {
        return cache;
    }

    public MaddConfig config() {
        return config;
    }

    public String currentArtifactGeneration() {
        return safe(artifactGenerationSupplier);
    }

    public String currentGraphGeneration() {
        return safe(graphGenerationSupplier);
    }

    public String currentBinding() {
        return safe(bindingSupplier);
    }

    public String currentSnapshotId() {
        return SnapshotId.of(currentArtifactGeneration(), currentGraphGeneration());
    }

    private static String safe(Supplier<String> supplier) {
        try {
            return supplier == null ? null : supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
