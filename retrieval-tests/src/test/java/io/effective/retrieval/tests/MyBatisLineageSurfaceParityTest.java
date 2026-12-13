package io.effective.retrieval.tests;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.tools.ExplainFlowTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisLineageSurfaceParityTest {
    private static final String MAPPER = "src/main/resources/mappers/LineageMapper.xml";
    private static final String COMBINED = "mybatis.statement:demo.Lineage.combined";
    private static final String PROFILED = "mybatis.statement:demo.Lineage.profiled";
    private static final String COPIED = "mybatis.statement:demo.Lineage.copied";
    private static final String ORDERS = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
    private static final String COPIED_ORDERS = "db.table:catalog=@missing;schema=u:AUDIT;table=u:ORDERS";
    private static final String ACCOUNTS = "db.table:catalog=@missing;schema=u:SALES;table=u:ACCOUNTS";
    private static final String CONFIGURED = "db.table:catalog=@missing;schema=u:AUDITVAULT;table=u:TABLENONCE";

    @TempDir Path project;
    private RetrievalCliFacade cli;
    private McpRetrievalFacade mcp;
    private McpToolGateway gateway;
    private String generation;

    @BeforeEach
    void publishFixtureAndBindBothSurfaces() throws Exception {
        Path mapper = project.resolve(MAPPER);
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, """
                <mapper namespace="demo.Lineage">
                  <select id="combined">
                    <choose>
                      <when test="useFallback">SELECT 'FROM PHANTOM' AS label FROM sales.orders WHERE details IS JSON OBJECT</when>
                      <otherwise>SELECT id FROM sales.accounts WHERE id = #{id}</otherwise>
                    </choose>
                  </select>
                  <select id="profiled">SELECT ProfiledColumn FROM ${targetRelation} WHERE id = #{id}</select>
                  <insert id="copied">INSERT INTO audit.orders SELECT id FROM sales.orders</insert>
                </mapper>
                """);
        Files.writeString(project.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  mybatis:
                    identifierValues:
                      targetRelation: [AuditVault.TableNonce]
                      unusedRelation: [Bystander.NeverExpose]
                """);

        var factory = RetrievalRuntimeFactory.localDefault();
        cli = RetrievalCliFacade.withRuntimeFactory(factory);
        var indexed = cli.index(project);
        assertThat(indexed.freshness()).isEqualTo("FRESH");
        generation = indexed.artifactGenerationId();

        mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        assertThat(mcp.switchProject(project).artifactGenerationId()).isEqualTo(generation);
        gateway = McpServerMain.gatewayForTier(true);
        JsonNode bound = json(gateway.invoke("manage_project_index",
                Map.of("action", "bind", "projectRoot", project.toString())));
        assertThat(bound.path("freshness").asText()).isEqualTo("FRESH");
        assertThat(bound.path("artifactGenerationId").asText()).isEqualTo(generation);
    }

    @Test
    void singleArgumentCliExplainAndControlledMcpFacadeApplyTheSameConfidenceFloors() throws Exception {
        JsonNode permissive = cliJson("explain", COMBINED, "--max-hops", "1", "--min-score", "0.55",
                "--format", "json");
        var mcpPermissive = mcpFlow(0.55);
        assertThat(permissive).isEqualTo(json(ExplainFlowTool.toPayload(mcpPermissive)));
        assertThat(permissive.path("entryArtifactId").asText()).isEqualTo(COMBINED);
        assertThat(permissive.path("generationId").asText()).isEqualTo(generation);
        assertThat(permissive.path("steps")).extracting(
                step -> step.path("id").asText(),
                step -> step.path("linkType").asText(),
                step -> step.path("confidence").asText(),
                step -> step.path("confidenceWeight").asDouble())
                .containsExactlyInAnyOrder(tuple(ORDERS, "reads", "HEURISTIC", 0.55),
                        tuple(ACCOUNTS, "reads", "INFERRED", 0.85));
        assertThat(permissive.path("dataStoresReached")).extracting(
                table -> table.path("id").asText(), table -> table.path("accessMode").asText())
                .containsExactlyInAnyOrder(tuple(ORDERS, "read"), tuple(ACCOUNTS, "read"));
        assertStepEvidence(byField(permissive.path("steps"), "id", ORDERS), 4, "HEURISTIC",
                "SQL table reference from guarded fallback");
        assertStepEvidence(byField(permissive.path("steps"), "id", ACCOUNTS), 5, "INFERRED",
                "SQL table reference");

        JsonNode strict = cliJson("explain", COMBINED, "--max-hops", "1", "--min-score", "0.85", "--format", "json");
        var mcpStrict = mcpFlow(0.85);
        assertThat(strict).isEqualTo(json(ExplainFlowTool.toPayload(mcpStrict)));
        assertThat(strict.path("generationId").asText()).isEqualTo(generation);
        assertThat(strict.path("steps")).extracting(step -> step.path("id").asText()).containsExactly(ACCOUNTS);
        assertThat(strict.path("dataStoresReached")).extracting(table -> table.path("id").asText())
                .containsExactly(ACCOUNTS);
        assertThat(mcpStrict.diagnostics()).filteredOn(d -> d.code().equals(FlowDiagnosticCodes.CONFIDENCE_FILTERED))
                .singleElement().satisfies(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry("threshold", 0.85).containsEntry("omittedCount", 1));
        assertThat(permissive.toString() + strict).doesNotContain("PHANTOM", "IS JSON OBJECT");
    }

    @Test
    void registeredMcpForwardFlowAgreesWithTheCliDefaultAndLinksToStructure() throws Exception {
        // The registered no-to explain_related input uses its default floor. Only the MCP facade
        // accepts explicit FlowExplanationQuery controls, exercised separately above.
        JsonNode toolFlow = json(gateway.invoke("explain_related",
                Map.of("from", COMBINED, "maxDepth", 1, "responseFormat", "json")));
        JsonNode cliFlow = cliJson("explain", COMBINED, "--max-hops", "1", "--format", "json");
        assertThat(toolFlow).isEqualTo(cliFlow);
        assertThat(toolFlow.path("steps")).extracting(step -> step.path("id").asText())
                .containsExactlyInAnyOrder(ORDERS, ACCOUNTS);

        JsonNode structure = describeOnBothSurfaces(toolFlow.path("entryArtifactId").asText());
        assertThat(structure.path("artifact").path("id").asText()).isEqualTo(COMBINED);
        assertThat(section(structure, "tables").path("items")).extracting(item -> item.path("label").asText())
                .containsExactly("accounts", "orders");
        JsonNode analysis = section(structure, "mybatis.analysis").path("items");
        assertThat(byField(analysis, "label", "coverage").path("value").asText()).isEqualTo("INCOMPLETE");
        assertThat(byField(analysis, "label", "reasonCodes").path("value").asText()).isEqualTo("[parse_error]");
        JsonNode dependencies = section(structure, "mybatis.dependencies").path("items");
        assertThat(dependencies).extracting(item -> item.path("targetId").asText(), item -> item.path("kind").asText())
                .containsExactlyInAnyOrder(tuple(ORDERS, "reads"), tuple(ACCOUNTS, "reads"));

        JsonNode fallback = byField(dependencies, "targetId", ORDERS);
        assertThat(fallback.path("confidence").asText()).isEqualTo("HEURISTIC");
        assertThat(fallback.path("value").asText()).isEqualTo("CONDITIONAL");
        JsonNode fallbackSupport = onlySupport(fallback, "REGEX_FALLBACK", 4);
        assertThat(fallbackSupport.path("fallbackReason").asText()).isEqualTo("parse_error");
        assertThat(fallbackSupport.path("conditions")).extracting(
                guard -> guard.path("kind").asText(), guard -> guard.path("outcome").asBoolean())
                .containsExactly(tuple("when", true));

        JsonNode primary = byField(dependencies, "targetId", ACCOUNTS);
        assertThat(primary.path("confidence").asText()).isEqualTo("INFERRED");
        assertThat(primary.path("value").asText()).isEqualTo("UNKNOWN");
        JsonNode primarySupport = onlySupport(primary, "JSQLPARSER", 5);
        assertThat(primarySupport.has("fallbackReason")).isFalse();
        assertThat(primarySupport.path("conditions")).extracting(
                guard -> guard.path("kind").asText(), guard -> guard.path("outcome").asBoolean())
                .containsExactly(tuple("when", false), tuple("otherwise", true));
        assertThat(structure.toString()).doesNotContain("PHANTOM", "IS JSON OBJECT");

        JsonNode table = describeOnBothSurfaces(fallback.path("targetId").asText());
        assertThat(table.path("artifact").path("id").asText()).isEqualTo(ORDERS);
        assertThat(table.path("relationships")).extracting(link -> link.path("direction").asText(),
                link -> link.path("type").asText(), link -> link.path("neighborId").asText(),
                link -> link.path("confidence").asText()).containsExactlyInAnyOrder(
                        tuple("INCOMING", "reads", COMBINED, "HEURISTIC"),
                        tuple("OUTGOING", "table.read_by", COMBINED, "HEURISTIC"),
                        tuple("INCOMING", "reads", COPIED, "INFERRED"),
                        tuple("OUTGOING", "table.read_by", COPIED, "INFERRED"));
        assertThat(table.path("relationships")).filteredOn(link -> COMBINED.equals(link.path("neighborId").asText()))
                .allSatisfy(link -> assertEvidence(link.path("evidence"), 4, "HEURISTIC",
                        "SQL table reference from guarded fallback"));

        JsonNode writtenTable = describeOnBothSurfaces(COPIED_ORDERS);
        assertThat(writtenTable.path("relationships")).extracting(link -> link.path("direction").asText(),
                link -> link.path("type").asText(), link -> link.path("neighborId").asText(),
                link -> link.path("confidence").asText()).containsExactlyInAnyOrder(
                        tuple("INCOMING", "writes", COPIED, "INFERRED"),
                        tuple("OUTGOING", "table.written_by", COPIED, "INFERRED"));
        assertThat(writtenTable.path("relationships")).allSatisfy(link ->
                assertEvidence(link.path("evidence"), 9, "INFERRED", "SQL table reference"));
    }

    @Test
    void configuredIdentifierIsNavigableAndRenderedSqlStaysOutsideBothPayloads() throws Exception {
        JsonNode structure = describeOnBothSurfaces(PROFILED);
        JsonNode analysis = section(structure, "mybatis.analysis").path("items");
        assertThat(byField(analysis, "label", "coverage").path("value").asText()).isEqualTo("COMPLETE");
        JsonNode dependency = byField(section(structure, "mybatis.dependencies").path("items"), "targetId", CONFIGURED);
        assertThat(dependency.path("value").asText()).isEqualTo("COMMON");
        JsonNode support = onlySupport(dependency, "JSQLPARSER", 8);
        assertThat(support.path("conditions")).singleElement().satisfies(condition -> {
            assertThat(condition.path("kind").asText()).isEqualTo("binding");
            assertThat(condition.path("key").asText()).isEqualTo("targetRelation");
            assertThat(condition.path("choice").asInt(-1)).isZero();
            assertThat(condition.path("path").asText()).isEqualTo(MAPPER);
        });
        assertThat(support.toString()).doesNotContain("AuditVault", "TableNonce", "Bystander", "NeverExpose");

        JsonNode mcpFlow = json(gateway.invoke("explain_related", Map.of("from", PROFILED, "responseFormat", "json")));
        assertThat(mcpFlow).isEqualTo(cliJson("explain", PROFILED, "--format", "json"));
        assertThat(mcpFlow.path("steps")).extracting(step -> step.path("id").asText()).containsExactly(CONFIGURED);
        JsonNode step = byField(mcpFlow.path("steps"), "id", CONFIGURED);
        assertStepEvidence(step, 8, "INFERRED", "SQL table reference");
        assertThat(step.path("evidence").toString()).doesNotContain("AuditVault", "TableNonce");
        assertThat(structure.toString() + mcpFlow)
                .doesNotContain("ProfiledColumn", "FROM AuditVault.TableNonce", "${targetRelation}",
                        "Bystander", "NeverExpose");
    }

    private FlowExplanationResult mcpFlow(double floor) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return mcp.explainFlow(new FlowExplanationQuery(COMBINED,
                new RetrievalControls(floor, defaults.maxResults(), defaults.maxResponseSize(), 1, 1,
                        defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), Set.of(), Set.of()),
                Set.of(), null));
    }

    private JsonNode describeOnBothSurfaces(String id) throws Exception {
        JsonNode fromMcp = json(gateway.invoke("describe_artifact_structure",
                Map.of("artifactId", id, "responseFormat", "json")));
        assertThat(fromMcp).isEqualTo(cliJson("describe-structure", id, "--format", "json"));
        return fromMcp;
    }

    private static JsonNode onlySupport(JsonNode dependency, String provenance, int line) {
        JsonNode support = dependency.path("details").path("support");
        assertThat(support).hasSize(1);
        JsonNode item = support.get(0);
        assertThat(item.path("provenance").asText()).isEqualTo(provenance);
        JsonNode location = item.path("evidence");
        assertThat(location.path("path").asText()).isEqualTo(MAPPER);
        assertThat(location.path("lineStart").asInt()).isEqualTo(line);
        assertThat(location.path("lineEnd").asInt()).isEqualTo(line);
        assertThat(location.path("precision").asText()).isEqualTo("PARTIAL_LINE");
        return item;
    }

    private static void assertStepEvidence(JsonNode step, int line, String confidence, String reason) {
        assertThat(step.path("producer").asText()).isEqualTo("mybatis");
        assertThat(step.path("distance").asInt()).isEqualTo(1);
        assertThat(step.path("accessMode").asText()).isEqualTo("read");
        assertEvidence(step.path("evidence"), line, confidence, reason);
    }

    private static void assertEvidence(JsonNode evidence, int line, String confidence, String reason) {
        assertThat(evidence.path("count").asInt()).isEqualTo(1);
        assertThat(evidence.path("bestConfidence").asText()).isEqualTo(confidence);
        JsonNode primary = evidence.path("primary");
        assertThat(primary.path("path").asText()).isEqualTo(MAPPER);
        assertThat(primary.path("startLine").asInt()).isEqualTo(line);
        assertThat(primary.path("endLine").asInt()).isEqualTo(line);
        assertThat(primary.path("reason").asText()).isEqualTo(reason);
        assertThat(primary.path("precision").asText()).isEqualTo("PARTIAL_LINE");
    }

    private static JsonNode section(JsonNode structure, String name) {
        return byField(structure.path("sections"), "name", name);
    }

    private static JsonNode byField(JsonNode values, String key, String value) {
        for (JsonNode element : values) {
            if (value.equals(element.path(key).asText())) {
                return element;
            }
        }
        throw new AssertionError("No item with " + key + "=" + value + " in " + values);
    }

    private JsonNode cliJson(String... args) throws Exception {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, cli, new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertThat(code).as(stderr.toString(StandardCharsets.UTF_8)).isZero();
        return ResponseJson.mapper().readTree(stdout.toByteArray());
    }

    private static JsonNode json(Object payload) throws Exception {
        return ResponseJson.mapper().readTree(ResponseJson.toJson(payload));
    }
}
