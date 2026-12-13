package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T042, US3, RC-003) — the {@code structural-search} CLI verb. Routes {@code --query <json>}
 * (and {@code --query @file}) through {@code RetrievalCliFacade -> RetrievalService.structuralSearchOutcome}
 * and renders via the SHARED {@code StructuralSearchTool.toPayload}; asserts the full arg-parsing matrix
 * (missing --query, bad JSON, the self-reject envelope, every control flag) and the success payload shape.
 */
class StructuralSearchCliTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String CROSS_KIND_QUERY = "{\"match\":{\"AND\":["
            + "{\"kind\":\"java.class\"},{\"name\":\"*Service\"}]}}";

    @TempDir
    Path projectRoot;

    private RetrievalCliFacade facade;

    @BeforeEach
    void indexCorpus() throws IOException {
        write("src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                        + "public class PatientService {\n"
                        + "    public int countAll() { return 0; }\n"
                        + "}\n");
        facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.index(projectRoot);
    }

    // ===== routing to the service (success) =====

    @Test
    void queryFlagRoutesThroughTheFacadeAndReturnsTheMatch() {
        Invocation invocation = run("structural-search", "--query", CROSS_KIND_QUERY);
        assertThat(invocation.exitCode()).isZero();
        JsonNode payload = parse(invocation.stdout());
        assertThat(payload.path("data")).hasSize(1);
        assertThat(payload.path("data").get(0).path("id").asText())
                .isEqualTo("java.class:org.openmrs.api.PatientService");
        assertThat(payload.path("data").get(0).path("confidence").asText()).isEqualTo("EXACT");
    }

    @Test
    void queryAtFileRoutesThroughTheFacade() throws IOException {
        Path queryFile = projectRoot.resolve("query.json");
        Files.writeString(queryFile, CROSS_KIND_QUERY, StandardCharsets.UTF_8);
        Invocation invocation = run("structural-search", "--query", "@" + queryFile);
        assertThat(invocation.exitCode()).isZero();
        assertThat(parse(invocation.stdout()).path("data")).hasSize(1);
    }

    // ===== arg-parsing matrix =====

    @Test
    void missingQueryArgumentIsAUsageErrorWithoutTouchingTheService() {
        Invocation invocation = run("structural-search", "--max-results", "5");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Missing required argument: --query");
        assertThat(invocation.stdout()).isEmpty();
    }

    @Test
    void malformedJsonQueryIsAUsageError() {
        Invocation invocation = run("structural-search", "--query", "{not json");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Invalid --query JSON");
        assertThat(invocation.stdout()).isEmpty();
    }

    @Test
    void unknownTopLevelKeyEmitsTheSelfRejectEnvelopeAndUsageExit() {
        Invocation invocation = run("structural-search",
                "--query", "{\"match\":{\"kind\":\"java.class\"},\"__bogus__\":1}");
        assertThat(invocation.exitCode()).isEqualTo(2);
        JsonNode reject = parse(invocation.stdout());
        assertThat(reject.path("error").asText()).isEqualTo("invalid_parameters");
        assertThat(reject.path("code").asText()).isEqualTo("structural_search.unknown_parameter");
        assertThat(reject.path("tool").asText()).isEqualTo("structural_search");
    }

    @Test
    void missingMatchBodyEmitsTheInvalidMatchSelfReject() {
        Invocation invocation = run("structural-search", "--query", "{\"maxResults\":5}");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(parse(invocation.stdout()).path("code").asText())
                .isEqualTo("structural_search.invalid_match");
    }

    @Test
    void controlFlagsOverrideTheJsonRequestControls() {
        // --max-results=1 caps the cross-kind class+method query to one row; pageInfo reports the omission.
        write2("src/main/java/org/openmrs/api/OrderService.java",
                "package org.openmrs.api;\npublic class OrderService {}\n");
        facade.index(projectRoot);
        Invocation invocation = run("structural-search",
                "--query", "{\"match\":{\"OR\":[{\"AND\":[{\"kind\":\"java.class\"},{\"name\":\"*Service\"}]}]}}",
                "--max-results", "1");
        assertThat(invocation.exitCode()).isZero();
        JsonNode payload = parse(invocation.stdout());
        assertThat(payload.path("data")).hasSize(1);
        assertThat(payload.path("pageInfo").path("total").asInt()).isEqualTo(2);
        assertThat(payload.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(payload.path("pageInfo").path("omittedCount").asInt()).isEqualTo(1);
    }

    @Test
    void invalidFormatValueIsRejected() {
        Invocation invocation = run("structural-search", "--query", CROSS_KIND_QUERY, "--format", "xml");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Invalid --format");
    }

    @Test
    void detailLevelFlagIsAccepted() {
        Invocation invocation = run("structural-search", "--query", CROSS_KIND_QUERY,
                "--detail-level", "full");
        assertThat(invocation.exitCode()).isZero();
        // FULL adds the matchedFields presentation list to each row.
        assertThat(parse(invocation.stdout()).path("data").get(0).has("matchedFields")).isTrue();
    }

    @Test
    void wellFormedZeroMatchIsAnHonestEmptySuccess() {
        Invocation invocation = run("structural-search",
                "--query", "{\"match\":{\"AND\":[{\"kind\":\"java.class\"},{\"name\":\"NoSuchName\"}]}}");
        assertThat(invocation.exitCode()).isZero();
        JsonNode payload = parse(invocation.stdout());
        assertThat(payload.path("data")).isEmpty();
        assertThat(payload.path("pageInfo").path("total").asInt()).isZero();
        assertThat(payload.has("error")).isFalse();
    }

    @Test
    void validatorRejectionIsSurfacedInTheEnvelopeNotASelfReject() {
        // An unknown attribute (no conjunctive kind) -> the service rejection rides response.diagnostics;
        // exit is OK (a structured envelope, not a parse-level usage reject).
        Invocation invocation = run("structural-search",
                "--query", "{\"match\":{\"noSuchAttribute\":\"hibernateValue\"}}");
        assertThat(invocation.exitCode()).isZero();
        JsonNode payload = parse(invocation.stdout());
        assertThat(payload.path("data")).isEmpty();
        assertThat(payload.path("diagnostics").toString())
                .contains("structural_search.unknown_attribute");
    }

    @Test
    void markdownFormatRendersTheCanonicalJsonPayloadInV1() {
        // v1 renders the same canonical JSON for every format (markdown/plain renderers are out of scope).
        Invocation invocation = run("structural-search", "--query", CROSS_KIND_QUERY, "--format", "markdown");
        assertThat(invocation.exitCode()).isZero();
        // Output parses as the JSON payload (not a markdown string).
        assertThat(parse(invocation.stdout()).path("data")).hasSize(1);
    }

    // ===== helpers =====

    private Invocation run(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private static JsonNode parse(String json) {
        try {
            return JSON.readTree(json);
        } catch (IOException ex) {
            throw new IllegalStateException("non-JSON stdout: " + json, ex);
        }
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void write2(String relative, String content) {
        try {
            write(relative, content);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
