package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.FileFactCache.FileFactEntry;
import io.effective.retrieval.graph.snapshot.testutil.GzipMembers;
import io.effective.retrieval.graph.snapshot.testutil.Oracle502;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 502 (T002): a level-6 re-deflate of the fact cache reproduces, byte for byte, the file the
 * merge-base build wrote: {@link GzipMembers#mergeBaseWrite}, the merge base's writer configuration on this
 * JVM's zlib. The inflated digests captured on the merge base are asserted; the captured compressed digest
 * is provenance for the capture JVM's zlib and is only printed (diff gate r1, Opus).
 *
 * <p><strong>Why every map in the fixture has at most one entry.</strong> {@link CacheContents} copies its
 * maps with {@code Map.copyOf}, whose iteration order is salted per JVM, and the cache's mapper does not
 * sort keys. A two-entry map would make the file's bytes differ from JVM to JVM on the merge base itself,
 * so no captured digest could hold. One entry per map, with the size carried by ordered lists, is
 * deterministic.
 */
class FactCacheLevel6ReferenceTest {

    static final String ORACLE = "/502/fact-cache-oracle.txt";

    @TempDir
    Path tempDir;

    /** Deterministic in every JVM: each map has at most one entry; lists carry the bulk, in order. */
    static CacheContents fixture() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 1_500; i++) {
            String id = "java.class:com.acme.pkg" + (i % 37) + ".Type" + i;
            ids.add(id);
            artifacts.add(new Artifact(id, "java.class", "root", "Type" + i, "com.acme.pkg" + (i % 37) + ".Type" + i,
                    "summary of Type" + i, "search text Type" + i + " pkg" + (i % 37),
                    "src/main/java/com/acme/pkg" + (i % 37) + "/Type" + i + ".java", Map.of("visibility", "public"),
                    "java-source", "gen-502", List.of(evidence(i))));
            if (i > 0) {
                links.add(new Link("link-" + i, ids.get(i - 1), id, "java.calls", Confidence.EXACT, "calls",
                        Map.of(), "java-source", "gen-502", List.of(evidence(i))));
            }
        }
        FileFactEntry entry = new FileFactEntry("sha256:502", artifacts, links, List.of("java-source"), ids);
        return new CacheContents(
                new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "lucene-7", List.of("java-source"), "sha256:p502"),
                Map.of("src/main/java/com/acme/All.java", entry),
                Map.of("type:com.acme.pkg0.Type0", List.of("src/main/java/com/acme/All.java")),
                List.of("calls"), Map.of(), Map.of(ids.get(0), "sha256:f0"), "snap-sig-502", "");
    }

    private static Evidence evidence(int i) {
        return new Evidence("java-source", "src/main/java/com/acme/Type" + i + ".java", 10 + i % 90, 12 + i % 90,
                "new Type" + i + "()", "declared", Confidence.EXACT);
    }

    @Test
    void levelSixReDeflateReproducesTheMergeBaseFactCache() throws Exception {
        FileFactCache.save(tempDir, fixture());
        byte[] saved = Files.readAllBytes(FileFactCache.cachePath(tempDir));

        if (Oracle502.capturing()) {
            Oracle502.write(ORACLE, Oracle502.describe(GzipMembers.mergeBaseWrite(saved))); // provenance stays the merge-base writer's
            return;
        }

        Map<String, String> oracle = Oracle502.read(getClass(), ORACLE);
        byte[] reference = GzipMembers.reDeflate(saved, 6);
        assertThat(reference).as("a level-6 re-deflate is what the merge-base writer writes")
                .isEqualTo(GzipMembers.mergeBaseWrite(saved));
        assertThat(Oracle502.content(Oracle502.describe(reference))).isEqualTo(Oracle502.content(oracle));
        assertThat(GzipMembers.split(reference)).hasSize(1);
        System.out.println("[502] captured merge-base fact-cache sha256 reproduced on this JVM's zlib: "
                + GzipMembers.sha256(reference).equals(oracle.get("file.sha256")));
    }
}
