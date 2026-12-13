package contract;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 059 — CLI contract for the three clustering-retrieval commands. Verifies
 * each command honors {@code --format json|markdown|plain} and reports the
 * not-indexed degradation cleanly in the lightweight non-wired harness.
 * Positive paths covered at the service level.
 */
class ClusterCliContractTest {

    @Test
    void clusterForArtifactCommandRendersJsonAndMarkdownAndPlain() {
        String json = run("cluster-for-artifact", "spring.bean:Anything", "--format", "json");
        assertThat(json).contains("\"generation\"").contains("\"responseConfidence\"")
                .contains("clustering.not_indexed");

        String markdown = run("cluster-for-artifact", "spring.bean:Anything", "--format", "markdown");
        assertThat(markdown).contains("Generation:").contains("clustering.not_indexed");

        String plain = run("cluster-for-artifact", "spring.bean:Anything", "--format", "plain");
        assertThat(plain).contains("Generation:").contains("clustering.not_indexed");
    }

    @Test
    void describeClusterCommandRendersJsonAndMarkdown() {
        String json = run("describe-cluster", "c-anything", "--format", "json");
        assertThat(json).contains("\"generation\"").contains("clustering.not_indexed");

        String markdown = run("describe-cluster", "c-anything", "--format", "markdown");
        assertThat(markdown).contains("clustering.not_indexed");
    }

    @Test
    void listClustersCommandWithoutCursorRendersFirstPage() {
        String json = run("list-clusters", "--format", "json");
        // 130 T036: list-clusters routes through the shared compact ClusterPacketRenderer.toPayload.
        // The not-indexed packet has an EMPTY `clusters` array, which Rule 1 omits (absent ≡ empty,
        // FR-018), so the assertion is on the surviving envelope fields + the not-indexed diagnostic.
        assertThat(json).contains("\"generation\"").contains("\"responseConfidence\"")
                .contains("clustering.not_indexed");
        assertThat(json).doesNotContain("\"clusters\"");
    }

    @Test
    void missingRequiredArgIsUsageError() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code1 = JavaRetrievalCli.execute(new String[]{"cluster-for-artifact"}, facade(),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        int code2 = JavaRetrievalCli.execute(new String[]{"describe-cluster"}, facade(),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code1).isEqualTo(2);
        assertThat(code2).isEqualTo(2);
        String errStr = err.toString(StandardCharsets.UTF_8);
        assertThat(errStr).contains("artifact-id").contains("cluster-id");
    }

    private static String run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, facade(),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).isEqualTo(0);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static RetrievalCliFacade facade() {
        return new RetrievalCliFacade(new RetrievalService());
    }
}
