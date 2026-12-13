package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 516 (SC-001, US1–US3, TQ-006): the brief's synthetic Acme tree (an SQL schema under {@code db/},
 * Spring XML beans with a property reference, a Struts 2 {@code struts.xml}, Java classes) indexed by the
 * shipped plugin set through the CLI {@code index} verb, then searched on both served surfaces. CLI JSON equals
 * the MCP payload byte for byte, and the page's {@code summary} and {@code responseConfidence} are asserted
 * whole.
 */
class HonestNegativeConfidenceEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SUFFIX = "; none is named by the request (noExactMatch)";

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>com.acme</groupId>"
                + "<artifactId>acme</artifactId><version>1</version></project>\n");
        write("db/schema.sql", """
                CREATE TABLE STORAGE_OBJECT (id BIGINT PRIMARY KEY, body VARCHAR(100));
                CREATE TABLE CUSTODY_TXN (id BIGINT PRIMARY KEY, amount DECIMAL(10,2));
                CREATE TABLE SETTLEMENT_TXN (id BIGINT PRIMARY KEY, amount DECIMAL(10,2));
                CREATE TABLE LEDGER_ENTRY (id BIGINT PRIMARY KEY, note VARCHAR(100));
                """);
        write("src/main/resources/config/spring/service-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans">
                    <bean id="acmePropertyService" class="com.acme.ledger.AcmePropertyService">
                        <property name="store" ref="storageService"/>
                    </bean>
                    <bean id="storageService" class="com.acme.storage.StorageService"/>
                    <bean id="settlementService" class="com.acme.ledger.SettlementService"/>
                </beans>
                """);
        write("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE struts PUBLIC "-//Apache Software Foundation//DTD Struts Configuration 2.5//EN" \
                "http://struts.apache.org/dtds/struts-2.5.dtd">
                <struts>
                  <package name="rescind" namespace="/rescind" extends="struts-default">
                    <action name="settlement" class="com.acme.ledger.SettlementService" method="run"/>
                    <action name="custody" class="com.acme.ledger.CustodyService" method="hold"/>
                  </package>
                  <package name="setup" namespace="/setup/ledger" extends="struts-default">
                    <action name="detail" class="com.acme.ledger.LedgerService" method="run"/>
                  </package>
                </struts>
                """);
        for (String name : List.of("AcmePropertyService", "LedgerService", "SettlementService")) {
            write("src/main/java/com/acme/ledger/" + name + ".java",
                    "package com.acme.ledger;\n\npublic class " + name + " {\n    public void run() {\n    }\n}\n");
        }
        write("src/main/java/com/acme/ledger/CustodyService.java", """
                package com.acme.ledger;

                public class CustodyService {
                    public void hold(String id) {
                    }

                    public void release(String id) {
                    }
                }
                """);
        write("src/main/java/com/acme/storage/StorageService.java", """
                package com.acme.storage;

                public class StorageService {
                    public void store() {
                    }
                }
                """);
        write("src/main/java/com/acme/storage/MybatisStorageDao.java", """
                package com.acme.storage;

                public class MybatisStorageDao {
                    public Object put(String key, byte[] v) {
                        return null;
                    }

                    public byte[] get(String key) {
                        return null;
                    }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
    }

    private static void write(String relative, String body) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    private static String cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static String mcp(String query) {
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        return ResponseJson.toJson(SearchArtifactsTool.toPayload(tool.handle(Map.of("query", query)),
                io.effective.retrieval.core.api.model.DetailLevel.STANDARD));
    }

    /** Both surfaces, asserted byte-equal, then parsed. */
    private static JsonNode search(String query) throws Exception {
        String cli = cli("search", query, "--format", "json");
        assertThat(cli).as("CLI JSON equals the MCP payload for " + query).isEqualTo(mcp(query));
        return JSON.readTree(cli);
    }

    /** Rows after {@code dataDefaults} restoration, so a hoisted matchPhase is read, not missed. */
    private static List<JsonNode> rows(JsonNode page) {
        JsonNode defaults = page.path("dataDefaults");
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode row : page.path("data")) {
            com.fasterxml.jackson.databind.node.ObjectNode merged = defaults.isObject()
                    ? ((com.fasterxml.jackson.databind.node.ObjectNode) defaults).deepCopy()
                    : JSON.createObjectNode();
            merged.setAll((com.fasterxml.jackson.databind.node.ObjectNode) row);
            out.add(merged);
        }
        return out;
    }

    private static long count(JsonNode page, String phase) {
        return rows(page).stream().filter(row -> phase.equals(row.path("matchPhase").asText())).count();
    }

    private static long count(JsonNode page, String phase, String band) {
        return rows(page).stream().filter(row -> phase.equals(row.path("matchPhase").asText())
                && band.equals(row.path("confidence").asText())).count();
    }

    @Test
    void theBriefsDaoPageNoLongerReadsExactAndNamesTheLeftOutRow() throws Exception {
        JsonNode page = search("MybatisStorageDaoV2");

        assertThat(page.path("noExactMatch").booleanValue()).isTrue();
        int size = rows(page).size();
        assertThat(count(page, "GRAPH", "EXACT")).as("the fixture reproduces the brief: a GRAPH row carrying EXACT")
                .isPositive();
        assertThat(page.path("summary").asText()).isEqualTo(size + " ranked result(s)" + SUFFIX);
        long graph = count(page, "GRAPH");
        long heuristicLexical = count(page, "BM25", "HEURISTIC");
        assertThat(heuristicLexical + graph).as("every other row is a BM25 HEURISTIC row").isEqualTo(size);
        assertThat(page.path("responseConfidence")).isEqualTo(JSON.readTree(
                "{\"highest\":\"HEURISTIC\",\"lowest\":\"HEURISTIC\",\"countsByBand\":{\"HEURISTIC\":"
                        + heuristicLexical + "},\"excludedGraphRows\":" + graph + "}"));
    }

    @Test
    void theBriefsOtherNegativesCarryTheSummaryAndTheirMergeBaseConfidence() throws Exception {
        for (String query : List.of("CUSTODY_TXN_V2", "ACME_SETTLEMENT_TXN", "custodyTransactionAction")) {
            JsonNode page = search(query);

            assertThat(page.path("noExactMatch").booleanValue()).as(query).isTrue();
            assertThat(count(page, "GRAPH")).as("%s: no graph row, so the confidence is unchanged", query).isZero();
            int size = rows(page).size();
            assertThat(page.path("summary").asText()).as(query).isEqualTo(size + " ranked result(s)" + SUFFIX);
            assertThat(page.path("responseConfidence").has("excludedGraphRows")).as(query).isFalse();
            assertThat(size).as("%s: the page has rows, so its confidence is compared (diff gate r1)", query)
                    .isPositive();
            assertThat(page.path("responseConfidence")).as(query).isEqualTo(JSON.readTree(
                    "{\"highest\":\"HEURISTIC\",\"lowest\":\"HEURISTIC\",\"countsByBand\":{\"HEURISTIC\":"
                            + size + "}}"));
        }
    }

    @Test
    void namesThatExistKeepTheMergeBaseSummaryAndNoKey() throws Exception {
        for (String query : List.of("MybatisStorageDao", "acmePropertyService", "CUSTODY_TXN")) {
            JsonNode page = search(query);

            assertThat(page.has("noExactMatch")).as(query).isFalse();
            assertThat(page.path("summary").asText()).as(query).isEqualTo(rows(page).size() + " ranked result(s)");
            assertThat(page.path("responseConfidence").has("excludedGraphRows")).as(query).isFalse();
            assertThat(page.path("responseConfidence").path("highest").asText()).as(query).isEqualTo("EXACT");
        }
    }

    @Test
    void theTextFormPrintsTheMarkedSummary() {
        String text = cli("search", "MybatisStorageDaoV2", "--format", "plain");

        assertThat(text.lines().findFirst().orElseThrow()).endsWith(SUFFIX);
    }
}
