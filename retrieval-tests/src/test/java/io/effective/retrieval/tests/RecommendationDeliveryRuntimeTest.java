package io.effective.retrieval.tests;

import static io.effective.retrieval.mcp.RecommendationDeliverySafetyTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecommendationDeliveryRuntimeTest {
    @TempDir Path root;

    @Test
    void actualCliJsonRestoresAllFittingRowsAndMatchesMcp() throws Exception {
        try (Fixture f = fixture(root, 3000, 0, 50)) {
            String text = execute(new RetrievalCliFacade(f.service()), f.ids(), true, 50);
            JsonNode out = JSON.readTree(text);
            assertThat(rows(out, "directEvidenceTests")).hasSize(50);
            assertThat(out.path("omittedCount").asInt()).isZero();
            assertThat(text).isEqualTo(ResponseJson.toJson(expectedComplete(f.ids().getFirst(), 50)));
            assertThat(text).isEqualTo(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
        }
    }

    @Test
    void actualCliJsonAndTerminalRefuseGiantGapsWithKnownCountsAndCaveat() throws Exception {
        try (Fixture f = fixture(root, 0, 49, 50)) {
            RetrievalCliFacade cli = new RetrievalCliFacade(f.service());
            String text = execute(cli, f.ids(), true, 50);
            assertRefusal(JSON.readTree(text), "envelope_too_large", 50, 49, 0);
            assertThat(bytes(text)).isLessThanOrEqualTo(262144);
            assertThat(text).isEqualTo(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            String terminal = execute(cli, f.ids(), false, 50);
            assertThat(terminal).startsWith("recommend-tests: recommend_tests.delivery_refused")
                    .contains("envelope_too_large", "materialized=50, returned=0", "coverage gaps=49", "NEVER");
            assertThat(terminal).doesNotContain("directEvidenceTests (0)", "extendedTests (0)");
        }
    }

    @Test
    void acceptedCliCapAboveFiftyRemainsEffective() throws Exception {
        try (Fixture f = fixture(root, 0, 0, 80)) {
            JsonNode out = JSON.readTree(execute(new RetrievalCliFacade(f.service()), f.ids(), true, 80));
            assertThat(rows(out, "directEvidenceTests")).hasSize(80);
            assertThat(out.path("totalDistinct").asInt()).isEqualTo(80);
            assertThat(out.path("omittedCount").asInt()).isZero();
        }
    }
    @Test
    void actualCliPartialKeepsWholeRowsAndSeparatesCapAndByteLoss() throws Exception {
        try (Fixture f = pathFixture(root, 70, 1600)) {
            RetrievalCliFacade cli = new RetrievalCliFacade(f.service());
            String text = execute(cli, f.ids(), true, 50); JsonNode out = JSON.readTree(text);
            int kept = out.path("totalDistinct").asInt(); assertThat(kept).isBetween(1, 49);
            assertThat(rows(out, "directEvidenceTests")).hasSize(kept);
            assertThat(out.path("delivery").path("capOmittedCount").asInt()).isEqualTo(20);
            assertThat(out.path("delivery").path("byteOmittedCount").asInt()).isEqualTo(50 - kept);
            assertThat(out.path("omittedCount").asInt()).isEqualTo(70 - kept);
            assertThat(text).isEqualTo(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertThat(bytes(text)).isLessThanOrEqualTo(262144);
            String terminal = execute(cli, f.ids(), false, 50);
            assertThat(terminal).contains("materialized=50", "returned=" + kept, "cap-omitted=20",
                    "byte-omitted=" + (50 - kept), "diagnostic locator=after=", "NEVER");
        }
    }

    private static String execute(RetrievalCliFacade cli, List<String> ids, boolean json, int cap) {
        List<String> args = new ArrayList<>(List.of("recommend-tests")); args.addAll(ids);
        args.addAll(List.of("--no-extended", "true", "--max-tests-per-tier", Integer.toString(cap)));
        args.addAll(List.of("--format", json ? "json" : "plain"));
        ByteArrayOutputStream out = new ByteArrayOutputStream(); ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), cli,
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).as(err.toString(StandardCharsets.UTF_8)).isZero();
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
        return out.toString(StandardCharsets.UTF_8).stripTrailing();
    }
}
