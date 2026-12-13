package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 472 (FR-009, RC-005, TQ-007 served half): over a real Java tree indexed by the shipped plugin
 * set, a method found only by a code-shaped string literal in its body is served by the CLI
 * {@code search} and MCP {@code search_artifacts} alike, byte for byte; a nonsense identifier stays
 * suppressed on both.
 *
 * <p>{@code HqlQueries#encounterPatients} returns the HQL literal; nothing in its name matches the
 * query. {@code Patient#getPatientId} is a name-supported decoy that shares the sub-terms.
 */
class VerbatimTokenServedParityTest {

    private static final String LITERAL = "c.patient.patientId";
    private static final String TARGET = "java.method:com.acme.data.HqlQueries#encounterPatients()";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void indexTree() throws Exception {
        Path pkg = projectRoot.resolve("src/main/java/com/acme/data");
        Files.createDirectories(pkg);
        Files.writeString(pkg.resolve("HqlQueries.java"), """
                package com.acme.data;

                public class HqlQueries {
                    public String encounterPatients() {
                        return "select c.patient.patientId from Encounter c where c.voided = false";
                    }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(pkg.resolve("Patient.java"), """
                package com.acme.data;

                public class Patient {
                    private Integer patientId;

                    public Integer getPatientId() {
                        return patientId;
                    }
                }
                """, StandardCharsets.UTF_8);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        Invocation index = cli("index", projectRoot.toString(), "--format", "json");
        assertThat(index.exit()).as(index.err()).isZero();
    }

    private record Invocation(int exit, String out, String err) {
    }

    private Invocation cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Invocation(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private AgentNavigationResponse<RankedResult> mcp(String query) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("detailLevel", "full");
        return new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input);
    }

    @Test
    void theLiteralFindsItsMethodOnMcp() {
        AgentNavigationResponse<RankedResult> response = mcp(LITERAL);

        assertThat(response.data()).extracting(RankedResult::artifactId).contains(TARGET);
        RankedResult target = response.data().stream()
                .filter(r -> r.artifactId().equals(TARGET)).findFirst().orElseThrow();
        assertThat(target.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(target.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void cliAndMcpServeTheSameBytesForTheLiteral() {
        String mcpJson = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp(LITERAL), DetailLevel.FULL));

        Invocation cli = cli("search", LITERAL, "--detailLevel", "full", "--format", "json");

        assertThat(cli.exit()).as(cli.err()).isZero();
        assertThat(cli.out().stripTrailing()).isEqualTo(mcpJson);
        assertThat(cli.out()).contains(TARGET);
    }

    @Test
    void aPackageNextToANonsenseIdentifierStaysSuppressedOnBothSurfaces() {
        // Diff gate r1: com.acme.data is both classes' packageName, a standalone word in their indexed
        // flatten. It is structure, not literal content, so it must not keep them.
        String query = "com.acme.data NoSuchMethodXyz";
        AgentNavigationResponse<RankedResult> response = mcp(query);
        String mcpJson = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.FULL));

        Invocation cli = cli("search", query, "--detailLevel", "full", "--format", "json");

        assertThat(response.data()).isEmpty();
        assertThat(cli.exit()).as(cli.err()).isZero();
        assertThat(cli.out().stripTrailing()).isEqualTo(mcpJson);
        // Non-vacuity (diff r2): BM25 does find the package's members; only the policy drops them.
        Map<String, Object> fuzzy = new LinkedHashMap<>();
        fuzzy.put("query", query);
        fuzzy.put("includeFuzzyMatches", true);
        assertThat(new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(fuzzy).data())
                .extracting(RankedResult::artifactId).anyMatch(id -> id.contains("com.acme.data."));
    }

    @Test
    void aNonsenseIdentifierStaysSuppressedOnBothSurfaces() {
        AgentNavigationResponse<RankedResult> response = mcp("NoSuchOpenmrsMethodXYZ");
        String mcpJson = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.FULL));

        Invocation cli = cli("search", "NoSuchOpenmrsMethodXYZ", "--detailLevel", "full", "--format", "json");

        assertThat(response.data()).isEmpty();
        assertThat(cli.exit()).as(cli.err()).isZero();
        assertThat(cli.out().stripTrailing()).isEqualTo(mcpJson);
    }
}
