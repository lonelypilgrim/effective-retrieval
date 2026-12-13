package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** MaddContext: snapshotId composition + exception-safe suppliers. */
class MaddContextTest {

    private MaddContext context(java.util.function.Supplier<String> a,
                                java.util.function.Supplier<String> g,
                                java.util.function.Supplier<String> b) {
        return new MaddContext(new McpResultCache(MaddConfig.defaults()), MaddConfig.defaults(), a, g, b);
    }

    @Test
    void currentSnapshotIdComposesBothGenerations() {
        MaddContext ctx = context(() -> "art-1", () -> "graph-9", () -> "/root");
        assertThat(ctx.currentSnapshotId()).isEqualTo("index:art-1:graph-9");
        assertThat(ctx.currentArtifactGeneration()).isEqualTo("art-1");
        assertThat(ctx.currentGraphGeneration()).isEqualTo("graph-9");
        assertThat(ctx.currentBinding()).isEqualTo("/root");
    }

    @Test
    void throwingSupplierResolvesToNullNotPropagated() {
        MaddContext ctx = context(
                () -> { throw new IllegalStateException("not indexed"); },
                () -> { throw new IllegalStateException("not indexed"); },
                () -> { throw new IllegalStateException("unbound"); });
        assertThat(ctx.currentArtifactGeneration()).isNull();
        assertThat(ctx.currentGraphGeneration()).isNull();
        assertThat(ctx.currentBinding()).isNull();
        // SnapshotId normalizes null generations to "none".
        assertThat(ctx.currentSnapshotId()).isEqualTo("index:none:none");
    }

    @Test
    void nullSupplierIsSafe() {
        MaddContext ctx = context(null, null, null);
        assertThat(ctx.currentSnapshotId()).isEqualTo("index:none:none");
    }

    @Test
    void snapshotIdHelperNormalizesBlankToNone() {
        assertThat(SnapshotId.of("", "  ")).isEqualTo("index:none:none");
        assertThat(SnapshotId.of("a", null)).isEqualTo("index:a:none");
    }
}
