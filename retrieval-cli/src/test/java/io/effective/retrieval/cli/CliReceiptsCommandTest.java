package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (T024, contracts/receipts.md): the CLI's {@code index receipts} command. It maps its flags onto one
 * {@code SkipReceiptQuery.Request}, answers in JSON only, exits 2 on a refusal payload and 0 on any answer, and
 * reads nothing but what the facade returns. {@code ReceiptsSurfaceParityTest} compares it with MCP over a real
 * index. This test pins the command's own branches.
 */
class CliReceiptsCommandTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    /** Records each request and answers with the payload it was given. */
    static final class Capturing extends CliTestFixture.StubFacade {
        final List<SkipReceiptQuery.Request> requests = new ArrayList<>();
        Map<String, Object> answer = Map.of("status", "NOT_IN_SCOPE");

        @Override
        public Map<String, Object> receipts(SkipReceiptQuery.Request request) {
            requests.add(request);
            return answer;
        }
    }

    @Test
    void everyFlagReachesTheQueryUnchanged() {
        Capturing facade = new Capturing();

        CliTestFixture.Invocation listing = CliTestFixture.run(facade, "index", "receipts", "--reason", "too_large",
                "--plugin", "java-source", "--cursor", "abc", "--limit", "7", "--format", "json");
        CliTestFixture.Invocation lookup = CliTestFixture.run(facade, "index", "receipts", "--path", "src/A.java");
        CliTestFixture.Invocation bare = CliTestFixture.run(facade, "index", "receipts");

        assertThat(List.of(listing.exitCode(), lookup.exitCode(), bare.exitCode())).containsOnly(0);
        assertThat(facade.requests).containsExactly(
                new SkipReceiptQuery.Request(null, "too_large", "java-source", "abc", 7),
                SkipReceiptQuery.Request.lookup("src/A.java"),
                SkipReceiptQuery.Request.listing());
    }

    @Test
    void theAnswerIsPrintedAsJsonAndExitsZero() throws Exception {
        Capturing facade = new Capturing();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("status", "RECEIPTS_UNAVAILABLE");
        answer.put("reason", "pre_feature");
        facade.answer = answer;

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "receipts");

        assertThat(inv.exitCode()).isZero();
        assertThat(MAPPER.readTree(inv.stdout())).isEqualTo(MAPPER.valueToTree(answer));
        assertThat(inv.stderr()).isEmpty();
    }

    @Test
    void aRefusalPayloadIsPrintedAndExitsTwo() throws Exception {
        Capturing facade = new Capturing();
        facade.answer = Map.of("error", "index.receipt_cursor_stale", "message", "the receipt set changed");

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "receipts", "--cursor", "old");

        assertThat(inv.exitCode()).isEqualTo(2);
        JsonNode body = MAPPER.readTree(inv.stdout());
        assertThat(body.path("error").asText()).isEqualTo("index.receipt_cursor_stale");
        assertThat(body.path("message").asText()).isEqualTo("the receipt set changed");
    }

    @Test
    void aTextFormatIsAUsageErrorAndNoQueryRuns() {
        Capturing facade = new Capturing();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "receipts", "--format", "text");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stderr()).contains("index receipts answers in JSON only");
        assertThat(inv.stdout()).isEmpty();
        assertThat(facade.requests).isEmpty();
    }

    @Test
    void aNonNumericLimitIsAUsageErrorAndNoQueryRuns() {
        Capturing facade = new Capturing();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "receipts", "--limit", "many");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(facade.requests).isEmpty();
    }

    @Test
    void anUnknownFlagIsAUsageErrorAndNoQueryRuns() {
        Capturing facade = new Capturing();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "receipts", "--force");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(facade.requests).isEmpty();
    }

    @Test
    void aRootThatWasNeverIndexedAnswersNotIndexedFromTheRealQuery() throws Exception {
        Map<String, Object> real = SkipReceiptQuery.run(tempDir, SkipReceiptQuery.Request.listing());

        assertThat(real).containsEntry("status", "RECEIPTS_UNAVAILABLE").containsEntry("reason", "not_indexed");
    }
}
