package contract;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 058 — CLI contract for {@code describe-structure}: returns the same
 * envelope as the MCP surface via the shared service, and honors
 * {@code --format json|markdown|plain}.
 */
class DescribeStructureCliContractTest {

    @Test
    void jsonFormatEmitsStructuredEnvelope() {
        String output = run("describe-structure", "spring.bean:orderRepo", "--format", "json");

        assertThat(output).contains("\"generation\"").contains("\"artifact\"")
                .contains("\"responseConfidence\"").contains("spring.bean:orderRepo")
                .contains("artifact_structure.generic_fallback");
    }

    @Test
    void markdownAndPlainFormatsRenderHumanReadableStructure() {
        String markdown = run("describe-structure", "spring.bean:orderRepo", "--format", "markdown");
        assertThat(markdown).contains("spring.bean:orderRepo").contains("(spring.bean)").contains("Section");

        String plain = run("describe-structure", "spring.bean:orderRepo", "--format", "plain");
        assertThat(plain).contains("[Artifact]").contains("spring.bean:orderRepo").contains("(spring.bean)");
    }

    @Test
    void detailLevelFlagIsAcceptedOnBothJsonAndRenderPaths() {
        // Feature 230 (T022 / RC-003 parity): the --detail-level flag is honored on both transport paths.
        // The spring.bean fixture is clean with no relationships, so both detail levels exit 0 and the clean
        // uncertainty path stays present; the flag plumbing is what is under test here.
        String fullJson = run("describe-structure", "spring.bean:orderRepo", "--format", "json",
                "--detail-level", "full");
        assertThat(fullJson).contains("spring.bean:orderRepo");

        String standardJson = run("describe-structure", "spring.bean:orderRepo", "--format", "json",
                "--detail-level", "standard");
        assertThat(standardJson).contains("spring.bean:orderRepo");

        String markdown = run("describe-structure", "spring.bean:orderRepo", "--format", "markdown",
                "--detail-level", "full");
        assertThat(markdown).contains("spring.bean:orderRepo");
    }

    @Test
    void unknownDetailLevelIsUsageErrorWithSharedMessage() {
        // Feature 230 (US2 AC5 / FR-020): an unknown non-blank --detail-level is rejected with the SHARED
        // DetailLevel.parse message (no silent fallback).
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(
                new String[]{"describe-structure", "spring.bean:orderRepo", "--detail-level", "verbose"},
                facade(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("detailLevel must be 'summary', 'standard', or 'full' (was: 'verbose')");
    }

    @Test
    void missingArtifactIdIsUsageError() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"describe-structure"}, facade(),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("artifact-id");
    }

    private static String run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, facade(),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).isEqualTo(0);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static RetrievalCliFacade facade() {
        RetrievalService service = new RetrievalService();
        Evidence evidence = new Evidence("spring-beans", "applicationContext.xml", 4, 4, "orderRepo",
                "bean definition", Confidence.EXACT);
        Artifact bean = new Artifact("spring.bean:orderRepo", "spring.bean", "orders", "orderRepo", "orderRepo",
                "summary", "bean", "applicationContext.xml:L4", Map.of("beanClass", "com.example.OrderRepository"),
                "spring-beans", "artifacts-1", List.of(evidence));
        service.addArtifacts(List.of(bean));
        return new RetrievalCliFacade(service);
    }
}
