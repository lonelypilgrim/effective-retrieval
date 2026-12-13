package io.effective.retrieval.reviewllm;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/** Feature 216 (RC3): the OpenAI-compatible executor, tested against an IN-PROCESS server (no real network). */
class OpenAiCompatibleReviewExecutorTest {

    private static ReviewPacket packet() {
        ReviewMeta meta = new ReviewMeta("assemble_review_context", "code-reviewer",
                new GenerationInfo("a", "g", "CURRENT", "", ""), GenerationFreshnessState.CURRENT,
                List.of(), List.of(), new ReviewBounds(50, 25, 32768, 0), false, null, Confidence.EXACT,
                List.of());
        return new ReviewPacket(meta, new DeterministicZone("deterministic", "g", List.of(), List.of()));
    }

    private static ReviewExecutorConfig config(int port) {
        return new ReviewExecutorConfig(true, "http://localhost:" + port + "/", "mellum", 0.0, 10, List.of());
    }

    private HttpServer serve(int status, String body) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private static String openAiResponse(String contentJson) {
        // contentJson is embedded as a JSON string value — escape quotes, backslashes AND newlines.
        String escaped = contentJson.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
        return "{\"choices\":[{\"message\":{\"content\":\"" + escaped + "\"}}]}";
    }

    @Test
    void parsesCommentsFromAValidResponse() throws Exception {
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"correctness\",\"severity\":\"warning\",\"message\":\"check null\","
                        + "\"citedIds\":[\"java.method:X#m\"]}]"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.provenance()).isEqualTo(AdvisoryZone.PROVENANCE);
            assertThat(zone.producedBy()).contains("model=mellum").contains("temperature=0.0")
                    .contains("packetHash=").contains("deterministic=false");
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).dimension()).isEqualTo("correctness");
            assertThat(zone.comments().get(0).citedIds()).containsExactly("java.method:X#m");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void toleratesAFencedCodeBlock() throws Exception {
        HttpServer server = serve(200, openAiResponse(
                "```json\n[{\"dimension\":\"d\",\"severity\":\"info\",\"message\":\"m\",\"citedIds\":[]}]\n```"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nonTwoHundredStatusDegradesToNull() throws Exception {
        HttpServer server = serve(500, "boom");
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNull();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nonArrayContentYieldsEmptyComments() throws Exception {
        HttpServer server = serve(200, openAiResponse("I could not produce JSON."));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void disabledConfigReturnsNullWithoutAnyRequest() {
        AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                .execute(packet(), List.of(), ReviewExecutorConfig.disabled());
        assertThat(zone).isNull();
    }

    @Test
    void unreachableEndpointDegradesToNull() {
        // Nothing listening on this port → connection failure → null (no throw).
        AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                .execute(packet(), List.of(), new ReviewExecutorConfig(true, "http://localhost:1/", "m", 0.0,
                        1, List.of()));
        assertThat(zone).isNull();
    }

    @Test
    void sendsModelTemperatureAndChatMessagesInTheRequestBody() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> captured =
                new java.util.concurrent.atomic.AtomicReference<>("");
        java.util.concurrent.atomic.AtomicReference<String> path =
                new java.util.concurrent.atomic.AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            captured.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = openAiResponse("[]").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, b.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        try {
            new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(path.get()).isEqualTo("/v1/chat/completions");
            assertThat(captured.get())
                    .contains("\"model\":\"mellum\"")
                    .contains("\"temperature\":0.0")
                    .contains("\"role\":\"system\"")
                    .contains("\"role\":\"user\"");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void baseUrlWithoutTrailingSlashStillResolvesTheChatCompletionsPath() throws Exception {
        HttpServer server = serve(200, openAiResponse("[]"));
        try {
            int port = server.getAddress().getPort();
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(),
                            new ReviewExecutorConfig(true, "http://localhost:" + port, "m", 0.0, 10, List.of()));
            assertThat(zone).isNotNull(); // path normalized to .../v1/chat/completions
        } finally {
            server.stop(0);
        }
    }

    @Test
    void producedByIsReproducibleForTheSamePacketAndConfig() throws Exception {
        HttpServer server = serve(200, openAiResponse("[]"));
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleReviewExecutor exec = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient());
            String a = exec.execute(packet(), List.of(), config(port)).producedBy();
            String b = exec.execute(packet(), List.of(), config(port)).producedBy();
            assertThat(a).isEqualTo(b).contains("packetHash=");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void parsesMultipleCommentsPreservingOrder() throws Exception {
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"m1\",\"citedIds\":[\"id1\"]},"
                        + "{\"dimension\":\"b\",\"severity\":\"warning\",\"message\":\"m2\",\"citedIds\":[]}]"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).extracting(c -> c.dimension()).containsExactly("a", "b");
            assertThat(zone.comments().get(1).severity()).isEqualTo("warning");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void missingContentNodeYieldsEmptyComments() throws Exception {
        HttpServer server = serve(200, "{\"choices\":[{\"message\":{}}]}");
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nullPacketReturnsNull() {
        assertThat(new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                .execute(null, List.of(), config(1))).isNull();
    }

    @Test
    void systemPromptIncludesTheRequestedDimensions() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> body =
                new java.util.concurrent.atomic.AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = openAiResponse("[]").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, b.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        try {
            ReviewExecutorConfig cfg = new ReviewExecutorConfig(true,
                    "http://localhost:" + server.getAddress().getPort() + "/", "m", 0.0, 10,
                    List.of("security", "performance"));
            new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient()).execute(packet(), List.of(), cfg);
            assertThat(body.get()).contains("security, performance");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void userMessageCarriesTheDeterministicPacketAndFragments() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> body =
                new java.util.concurrent.atomic.AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = openAiResponse("[]").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, b.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        try {
            new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(body.get()).contains("REVIEW PACKET").contains("CALLER FRAGMENTS")
                    .contains("provenance"); // the serialized deterministic zone
        } finally {
            server.stop(0);
        }
    }

    @Test
    void producedByVariesWithModel() throws Exception {
        HttpServer server = serve(200, openAiResponse("[]"));
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleReviewExecutor exec = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient());
            String m1 = exec.execute(packet(), List.of(),
                    new ReviewExecutorConfig(true, "http://localhost:" + port + "/", "alpha", 0.0, 10, List.of()))
                    .producedBy();
            String m2 = exec.execute(packet(), List.of(),
                    new ReviewExecutorConfig(true, "http://localhost:" + port + "/", "beta", 0.0, 10, List.of()))
                    .producedBy();
            assertThat(m1).contains("model=alpha");
            assertThat(m2).contains("model=beta");
            assertThat(m1).isNotEqualTo(m2);
        } finally {
            server.stop(0);
        }
    }

    // ===== Feature 217 (F2): parse robustness against tool-call markup / unterminated arrays =====

    @Test
    void toleratesTrailingToolCallMarkerAfterAValidArray() throws Exception {
        // AC1: a well-formed array followed by a literal </tool_call> still parses to exactly 1 comment.
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"correctness\",\"severity\":\"warning\",\"message\":\"check null\","
                        + "\"citedIds\":[\"java.method:X#m\"]}]\n</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).dimension()).isEqualTo("correctness");
            assertThat(zone.comments().get(0).citedIds()).containsExactly("java.method:X#m");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stripsLeadingAndTrailingToolCallWrapper() throws Exception {
        // AC2: <tool_call>[{..},{..}]</tool_call> → exactly 2 comments in order.
        HttpServer server = serve(200, openAiResponse(
                "<tool_call>[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"m1\",\"citedIds\":[]},"
                        + "{\"dimension\":\"b\",\"severity\":\"warning\",\"message\":\"m2\",\"citedIds\":[]}]"
                        + "</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).extracting(c -> c.dimension()).containsExactly("a", "b");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void salvagesACompleteObjectFromAnUnterminatedArray() throws Exception {
        // AC3: the observed Mellum failure — one complete object then </tool_call>, NO closing ] — recovered.
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"correctness\",\"severity\":\"info\",\"message\":\"m\","
                        + "\"citedIds\":[\"id1\"]}\n</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).citedIds()).containsExactly("id1");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesABraceInsideAMessageString() throws Exception {
        // AC4: a literal } inside a message value must not split the object; both comments survive (strict path).
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"use } brace\",\"citedIds\":[]},"
                        + "{\"dimension\":\"b\",\"severity\":\"info\",\"message\":\"m2\",\"citedIds\":[]}]"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(2);
            assertThat(zone.comments().get(0).message()).isEqualTo("use } brace");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void salvageIsEscapeAwareForQuotesAndBracesInsideStrings() throws Exception {
        // AC10: escaped quote then } inside a string, on the SALVAGE path (unterminated array). Highest-risk
        // scanner bug. content = [{... "message":"he said \"hi\" }" ...}  </tool_call>  (no closing ]).
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"he said \\\"hi\\\" }\","
                        + "\"citedIds\":[]}\n</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).message()).isEqualTo("he said \"hi\" }");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dropsATrailingIncompleteObjectButKeepsTheCompleteOne() throws Exception {
        // AC6: [{complete},{incomplete... → exactly 1 comment (the partial is dropped, never half-parsed).
        HttpServer server = serve(200, openAiResponse(
                "[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"m1\",\"citedIds\":[]},"
                        + "{\"dimension\":\"x\""));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).dimension()).isEqualTo("a");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void incompleteOnlyArrayYieldsEmptyComments() throws Exception {
        // AC11: a single truncated object (no closing brace) salvages nothing; zone stays non-null.
        HttpServer server = serve(200, openAiResponse("[{\"dimension\":\"x\""));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void emptyArrayYieldsEmptyComments() throws Exception {
        // AC12: [] through the parse path → empty list, non-null zone.
        HttpServer server = serve(200, openAiResponse("[]\n</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void proseWithStrayBracketsYieldsEmptyComments() throws Exception {
        // AC13: a stray { } / [ ] in prose must not be mistaken for a comment object.
        HttpServer server = serve(200, openAiResponse(
                "Sorry, I cannot help { with this } request [really]."));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recoversFromCombinedWrapperFenceAndUnterminatedArray() throws Exception {
        // AC14: composition of all three robustness layers: <tool_call> + ```json fence + unterminated array.
        HttpServer server = serve(200, openAiResponse(
                "<tool_call>\n```json\n[{\"dimension\":\"a\",\"severity\":\"info\",\"message\":\"m\","
                        + "\"citedIds\":[]}\n```\n</tool_call>"));
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.comments().get(0).dimension()).isEqualTo("a");
        } finally {
            server.stop(0);
        }
    }

    // ===== Feature 221 (F4): role-tailored system prompt (package-private systemPrompt builder) =====

    private static final String OUTPUT_CONTRACT_CLAUSE =
            " Respond with ONLY a JSON array of comments, each: "
                    + "{\"dimension\":string,\"severity\":\"info\"|\"warning\",\"message\":string,"
                    + "\"citedIds\":[artifact ids you reference]}. Cite ONLY artifact IDs present in the packet. "
                    + "No prose outside the JSON array.";

    // Feature 222 (F5): mirror of the production TRUNCATION_CLAUSE literal (single leading space, no trailing
    // space) so AC4's byte-exact reconstruction is literal, not a hand-copied whole-prompt string.
    private static final String TRUNCATION_CLAUSE = " The listed members and callees are a bounded subset; the "
            + "shown, truncated, and omittedCount fields describe elision, not domain totals. Do NOT state any "
            + "member, method, coverage, or uncovered-callee total as a fact; reason only about the artifact IDs "
            + "explicitly listed in the packet.";

    @Test
    void testReviewerPromptCarriesRoleDimensionsAndFocusPhrase() {
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("test-reviewer",
                List.of("coverage", "testability", "uncovered-callees"));
        assertThat(prompt).contains("You are a test-reviewer")
                .contains("coverage, testability, uncovered-callees")
                .contains("Focus: prioritize uncovered call paths and missing test cases.")
                .contains(OUTPUT_CONTRACT_CLAUSE);
    }

    @Test
    void architectureReviewerPromptCarriesRoleDimensionsAndFocusPhrase() {
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("architecture-reviewer",
                List.of("coupling", "layering", "cycles"));
        assertThat(prompt).contains("You are a architecture-reviewer")
                .contains("coupling, layering, cycles")
                .contains("Focus: coupling, layering, and dependency cycles.")
                .contains(OUTPUT_CONTRACT_CLAUSE);
    }

    @Test
    void codeReviewerPromptCarriesRoleDimensionsAndFocusPhrase() {
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer",
                List.of("correctness", "maintainability", "smells"));
        assertThat(prompt).contains("You are a code-reviewer")
                .contains("correctness, maintainability, smells")
                .contains("Focus: correctness and maintainability of the supplied source bodies.")
                .contains(OUTPUT_CONTRACT_CLAUSE);
    }

    // ===== Feature 222 (F5): truncation-aware clause =====

    @Test
    void blankRolePromptIsTheStrictDefaultWithDirectivesThenFixedClauses() {
        // Feature 238: blank role → code-reviewer LABEL, NO focus hint, the four DIRECTIVES, then the fixed
        // TRUNCATION + byte-identical OUTPUT_CONTRACT tail. The DIRECTIVES are the only delta vs the pre-238 head.
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("", List.of("security", "performance"));
        String head = "You are a code-reviewer. Review the supplied deterministic packet across these "
                + "dimensions: security, performance.";
        String expected = head + OpenAiCompatibleReviewExecutor.DIRECTIVES + TRUNCATION_CLAUSE
                + OUTPUT_CONTRACT_CLAUSE;
        assertThat(prompt).isEqualTo(expected);
        assertThat(prompt).doesNotContain("Focus:");           // blank role → no focus hint (221 preserved)
        assertThat(prompt).contains("Report ONLY actionable"); // anti-sycophancy directive present
    }

    @Test
    void truncationClauseIsPresentForAllKnownRolesAndTheBlankRole() {
        // AC1: the exact full truncation-clause substring is present for the 3 known roles AND the blank role.
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("test-reviewer", List.of("coverage")))
                .contains(TRUNCATION_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("architecture-reviewer", List.of("coupling")))
                .contains(TRUNCATION_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer", List.of("correctness")))
                .contains(TRUNCATION_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("", List.of("security", "performance")))
                .contains(TRUNCATION_CLAUSE);
    }

    @Test
    void everyPromptEndsWithTheByteIdenticalOutputContractClause() {
        // AC2: FR-004 — the output-contract clause remains the byte-identical TAIL for all four cases.
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("test-reviewer", List.of("coverage")))
                .endsWith(OUTPUT_CONTRACT_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("architecture-reviewer", List.of("coupling")))
                .endsWith(OUTPUT_CONTRACT_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer", List.of("correctness")))
                .endsWith(OUTPUT_CONTRACT_CLAUSE);
        assertThat(OpenAiCompatibleReviewExecutor.systemPrompt("", List.of("security", "performance")))
                .endsWith(OUTPUT_CONTRACT_CLAUSE);
    }

    @Test
    void truncationClauseAppearsAfterDimensionsAndBeforeTheOutputContractForAllRoles() {
        // AC3: idx(dimsString) < idx(clause) < idx(outputContract) for all cases; focusHint < clause for known
        // roles only (the blank role has no focus hint, so the focus hint is NOT a valid lower anchor there).
        assertOrdering("test-reviewer", List.of("coverage", "testability"), "coverage, testability",
                "Focus: prioritize uncovered call paths and missing test cases.");
        assertOrdering("architecture-reviewer", List.of("coupling", "layering"), "coupling, layering",
                "Focus: coupling, layering, and dependency cycles.");
        assertOrdering("code-reviewer", List.of("correctness", "maintainability"), "correctness, maintainability",
                "Focus: correctness and maintainability of the supplied source bodies.");

        // Blank role: anchor only on the dimensions string (no focus hint exists).
        String blank = OpenAiCompatibleReviewExecutor.systemPrompt("", List.of("security", "performance"));
        assertThat(blank.indexOf("security, performance")).isLessThan(blank.indexOf(TRUNCATION_CLAUSE));
        assertThat(blank.indexOf(TRUNCATION_CLAUSE)).isLessThan(blank.indexOf(OUTPUT_CONTRACT_CLAUSE));
    }

    private static void assertOrdering(String role, List<String> dims, String dimsString, String focusHint) {
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt(role, dims);
        assertThat(prompt.indexOf(dimsString)).isLessThan(prompt.indexOf(TRUNCATION_CLAUSE));
        assertThat(prompt.indexOf(TRUNCATION_CLAUSE)).isLessThan(prompt.indexOf(OUTPUT_CONTRACT_CLAUSE));
        assertThat(prompt.indexOf(focusHint)).isLessThan(prompt.indexOf(TRUNCATION_CLAUSE));
    }

    @Test
    void focusHintRegressionHoldsAlongsideTheNewTruncationClause() {
        // AC5: 221 focus-hint behavior preserved — blank role gets the code-reviewer label and NO focus hint;
        // a known role still gets its focus hint, now alongside the truncation clause.
        String blank = OpenAiCompatibleReviewExecutor.systemPrompt("", List.of("security"));
        assertThat(blank).contains("You are a code-reviewer").doesNotContain("Focus:")
                .contains(TRUNCATION_CLAUSE);

        String known = OpenAiCompatibleReviewExecutor.systemPrompt("test-reviewer", List.of("coverage"));
        assertThat(known).contains("Focus: prioritize uncovered call paths and missing test cases.")
                .contains(TRUNCATION_CLAUSE);
    }

    // ===== Feature 238: strict per-role default prompts + project override =====

    @Test
    void everyKnownRoleDefaultEmbedsTheDirectivesAndSubstitutesDimensions() {
        // Three explicit directives in DIRECTIVES; the no-invented-numbers directive is carried by the
        // (always-appended) TRUNCATION_CLAUSE rather than duplicated in the body (the F3 dogfood showed the
        // redundant 4th body sentence pushed the model toward hedged/neutral output and cost actionable%).
        for (String role : List.of("code-reviewer", "test-reviewer", "architecture-reviewer")) {
            String prompt = OpenAiCompatibleReviewExecutor.systemPrompt(role, List.of("correctness", "security"));
            assertThat(prompt)
                    .as("role=%s", role)
                    .contains("You are a " + role)
                    .contains("Report ONLY actionable concerns")          // anti-sycophancy
                    .contains("MUST cite at least one artifactId")         // evidence-or-omit
                    .contains("severity \"warning\" only for a concrete")  // severity rubric
                    .contains("not domain totals")                         // no-invented-numbers (TRUNCATION_CLAUSE)
                    .contains("correctness, security")                     // {dimensions} substituted
                    .doesNotContain("{dimensions}")
                    .endsWith(OUTPUT_CONTRACT_CLAUSE);
        }
    }

    @Test
    void projectOverrideReplacesTheBodyButTheOutputContractStillFollowsVerbatim() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "", "m", 0.0, 10,
                List.of(), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS,
                java.util.Map.of("code-reviewer", "CUSTOM body for {dimensions} only."), java.util.Map.of());
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer",
                List.of("perf"), cfg);
        assertThat(prompt)
                .startsWith("CUSTOM body for perf only.")        // override body, {dimensions} substituted
                .doesNotContain("Report ONLY actionable")        // built-in directives NOT used
                .contains(TRUNCATION_CLAUSE)                      // fixed clauses still appended (non-overridable)
                .endsWith(OUTPUT_CONTRACT_CLAUSE);
    }

    @Test
    void overrideWithoutDimensionsPlaceholderIsUsedLiterallyAndStillGetsTheContract() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "", "m", 0.0, 10,
                List.of(), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS,
                java.util.Map.of("test-reviewer", "Just review tests, no dims here."), java.util.Map.of());
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("test-reviewer", List.of("coverage"), cfg);
        assertThat(prompt).startsWith("Just review tests, no dims here.").endsWith(OUTPUT_CONTRACT_CLAUSE);
    }

    @Test
    void blankOrWhitespaceOverrideFallsBackToTheBuiltInDefault() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "", "m", 0.0, 10,
                List.of(), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS,
                java.util.Map.of("code-reviewer", "   "), java.util.Map.of());
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer", List.of("correctness"), cfg);
        assertThat(prompt).contains("Report ONLY actionable concerns"); // built-in default, not the blank override
    }

    @Test
    void unknownRoleKeyInOverridesIsIgnoredAndDefaultIsUsed() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "", "m", 0.0, 10,
                List.of(), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS,
                java.util.Map.of("nonexistent-role", "X"), java.util.Map.of());
        String prompt = OpenAiCompatibleReviewExecutor.systemPrompt("code-reviewer", List.of("correctness"), cfg);
        assertThat(prompt).contains("Report ONLY actionable concerns").doesNotContain("X. ");
    }

    // ===== Feature 239: context-fit adaptive retry =====

    private static final String CTX_400 =
            "{\"error\":{\"code\":\"exceed_context_size_error\",\"message\":\"n_prompt_tokens > n_ctx\"}}";
    private static final String OK_BODY = openAiResponse(
            "[{\"dimension\":\"d\",\"severity\":\"warning\",\"message\":\"m\",\"citedIds\":[]}]");

    private static io.effective.retrieval.core.api.model.review.ReviewFragment frag(int i) {
        return new io.effective.retrieval.core.api.model.review.ReviewFragment(
                "f" + i, "source", "java.method:X#m" + i, "X.java", "1-9", "java",
                "BODY".repeat(500) + i); // ~2KB each so the request size shrinks as fragments drop
    }

    /** Server that 400-context-overflows while the request body exceeds {@code threshold} bytes, else 2xx. */
    private HttpServer sizeGatedServer(int threshold, java.util.concurrent.atomic.AtomicInteger hits)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            byte[] req = exchange.getRequestBody().readAllBytes();
            boolean tooBig = req.length > threshold;
            byte[] out = (tooBig ? CTX_400 : OK_BODY).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(tooBig ? 400 : 200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        return server;
    }

    /** Server that always returns the same status/body and counts hits. */
    private HttpServer countingServer(int status, String body,
                                      java.util.concurrent.atomic.AtomicInteger hits) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        return server;
    }

    @Test
    void retryRecoversAReducedAdvisoryOnContextOverflow() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        // threshold 4KB: full (3 frags ≈6KB+baseline) overflows; ~half (1 frag ≈2KB+baseline) fits.
        HttpServer server = sizeGatedServer(4000, hits);
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(frag(1), frag(2), frag(3)), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.comments()).hasSize(1);
            assertThat(zone.producedBy()).contains("contextFit=1/3"); // sent 1 of 3 handed
            assertThat(hits.get()).isLessThanOrEqualTo(3).isGreaterThanOrEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ladderExhaustionWhenEvenZeroFragmentsOverflowsReturnsNull() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = countingServer(400, CTX_400, hits); // always context-400
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(frag(1), frag(2), frag(3)), config(server.getAddress().getPort()));
            assertThat(zone).isNull();
            assertThat(hits.get()).isEqualTo(3); // full -> half -> none, all 400
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nonContextBadRequestReturnsNullWithoutRetrying() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = countingServer(400, "{\"error\":\"unknown model\"}", hits);
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(frag(1), frag(2)), config(server.getAddress().getPort()));
            assertThat(zone).isNull();
            assertThat(hits.get()).isEqualTo(1); // no ladder churn on a non-context 400
        } finally {
            server.stop(0);
        }
    }

    @Test
    void emptyBody400ReturnsNullWithOneHit() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = countingServer(400, "", hits);
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(frag(1)), config(server.getAddress().getPort()));
            assertThat(zone).isNull();
            assertThat(hits.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void zeroFragmentsContextOverflowDoesNotResendIdentically() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = countingServer(400, CTX_400, hits);
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), config(server.getAddress().getPort()));
            assertThat(zone).isNull();
            assertThat(hits.get()).isEqualTo(1); // ladder [0,0,0] deduped to ONE attempt
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fullContextSuccessHasNoContextFitMarker() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer server = countingServer(200, OK_BODY, hits); // 2xx first try
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(frag(1), frag(2)), config(server.getAddress().getPort()));
            assertThat(zone).isNotNull();
            assertThat(zone.producedBy()).doesNotContain("contextFit");
            assertThat(hits.get()).isEqualTo(1); // no retry on first success
        } finally {
            server.stop(0);
        }
    }

    @Test
    void isContextOverflowMatchesSpecificPhrasesOnly() {
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow(CTX_400)).isTrue();
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow("n_ctx is 16384")).isTrue();
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow("{\"error\":\"unknown model\"}"))
                .isFalse();
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow("")).isFalse();
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow(null)).isFalse();
        // bare "context" must NOT match (critique B)
        assertThat(OpenAiCompatibleReviewExecutor.isContextOverflow("invalid context value")).isFalse();
    }

    @Test
    void fragmentLadderIsFullHalfNone() {
        assertThat(OpenAiCompatibleReviewExecutor.fragmentLadder(5)).containsExactly(5, 2, 0);
        assertThat(OpenAiCompatibleReviewExecutor.fragmentLadder(1)).containsExactly(1, 0, 0);
        assertThat(OpenAiCompatibleReviewExecutor.fragmentLadder(0)).containsExactly(0, 0, 0);
    }

    // ===== Feature 240: opt-in constrained JSON output =====

    private HttpServer captureBodyServer(java.util.concurrent.atomic.AtomicReference<String> captured)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            captured.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = OK_BODY.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, b.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        return server;
    }

    private static ReviewExecutorConfig constrainedConfig(int port, boolean constrained) {
        return new ReviewExecutorConfig(true, "http://localhost:" + port + "/", "mellum", 0.0, 10,
                List.of(), ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS, java.util.Map.of(), java.util.Map.of(),
                constrained);
    }

    @Test
    void constrainedOutputOnAddsResponseFormatJsonSchema() throws Exception {
        var captured = new java.util.concurrent.atomic.AtomicReference<>("");
        HttpServer server = captureBodyServer(captured);
        try {
            AdvisoryZone zone = new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), constrainedConfig(server.getAddress().getPort(), true));
            assertThat(zone).isNotNull();
            assertThat(captured.get())
                    .contains("\"response_format\"")
                    .contains("\"type\":\"json_schema\"")
                    .contains("\"name\":\"advisory_comments\"")
                    .contains("\"citedIds\"");
            assertThat(zone.comments()).hasSize(1); // 217 parser still parses the response
        } finally {
            server.stop(0);
        }
    }

    @Test
    void constrainedOutputOffOmitsResponseFormatByteIdentity() throws Exception {
        var captured = new java.util.concurrent.atomic.AtomicReference<>("");
        HttpServer server = captureBodyServer(captured);
        try {
            new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient())
                    .execute(packet(), List.of(), constrainedConfig(server.getAddress().getPort(), false));
            assertThat(captured.get()).doesNotContain("response_format");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void executorIdIsStable() {
        assertThat(new OpenAiCompatibleReviewExecutor(HttpClient.newHttpClient()).id())
                .isEqualTo("openai-compatible");
    }

    @Test
    void serviceLoaderDiscoversTheExecutor() {
        List<String> ids = ServiceLoader.load(ReviewExecutor.class).stream()
                .map(p -> p.get().id()).filter("openai-compatible"::equals).toList();
        assertThat(ids).containsExactly("openai-compatible");
    }
}
