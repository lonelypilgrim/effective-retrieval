package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (RC-003) — MCP and CLI must serve an artifact's {@code fields} in the same order.
 *
 * <p><b>Why this test exists rather than a comment.</b> 347 makes {@code Artifact.fields} a SEQUENCED
 * map, because the Lucene identity flatten is rebuilt at write time and has to reproduce the
 * extract-time token order. Feature 188's canonicalizer treats a sequenced map as deliberate order
 * and preserves it, so without compensation the served field order would flip from sorted (op 037's
 * contract) to producer-insertion order. {@code GetArtifactTool.toPayload} compensates.
 *
 * <p>The diff gate raised "that compensation is tool-local, so the CLI will diverge" in three
 * successive rounds. It was refuted each time by reading the call site — the CLI's {@code get}
 * command delegates to the SAME {@code GetArtifactTool.toPayload}. A refutation that lives in a
 * commit message is worth less than one that fails the build, so it is pinned here: if anyone gives
 * the CLI its own artifact payload builder, this test goes red and the divergence is caught at the
 * moment it is introduced rather than by the next reviewer.
 */
class ArtifactFieldOrderParityTest {

    @Test
    void theCliGetCommandServesArtifactsThroughTheSamePayloadBuilderAsMcp() throws IOException {
        Path cli = Path.of("..").toRealPath().resolve(
                "retrieval-cli/src/main/java/io/effective/retrieval/cli/JavaRetrievalCli.java");
        assertThat(Files.isRegularFile(cli)).as("JavaRetrievalCli.java must exist").isTrue();

        String source = Files.readString(cli);
        assertThat(source)
                .as("the CLI's get command must build its payload with GetArtifactTool.toPayload — the "
                        + "one place that restores op 037's sorted field order over a sequenced map")
                .contains("GetArtifactTool.toPayload(envelope)");
    }

    @Test
    void onlyOneProductionSiteServesAnArtifactsFieldMap() throws IOException {
        // The compensation is correct precisely because there is a single site. If a second appears,
        // "tool-local" stops being a refutation and becomes the defect the gate suspected.
        Path root = Path.of("..").toRealPath();
        java.util.List<String> sites = new java.util.ArrayList<>();
        try (var modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).toList()) {
                Path main = module.resolve("src/main/java");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (var sources = Files.walk(main)) {
                    for (Path file : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                        if (Files.readString(file).contains("put(\"fields\", ")) {
                            sites.add(root.relativize(file).toString());
                        }
                    }
                }
            }
        }
        assertThat(sites)
                .as("production sites that serve an artifact's field map; a new one must either sort "
                        + "or justify not sorting (RC-003)")
                .containsExactly("retrieval-mcp/src/main/java/io/effective/retrieval/mcp/tools/GetArtifactTool.java");
    }
}
