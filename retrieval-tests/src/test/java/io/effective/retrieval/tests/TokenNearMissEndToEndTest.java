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
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 515 (SC-001, US1–US3, TQ-006): the brief's synthetic Acme shapes (an SQL schema under {@code db/},
 * a Spring XML bean, a Struts 2 {@code struts.xml}, Java classes) indexed by the shipped plugin set through
 * the CLI {@code index} verb, then resolved on both served surfaces. CLI JSON equals the MCP payload byte for
 * byte, and each payload is asserted whole. Artifact ids are read from the positive control's own reply, so
 * the assertion is "the row names the table", not a guess at an id format.
 */
class TokenNearMissEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HINT = "resolve_symbol on this name returns nearMisses (up to 5 indexed names "
            + "within edit distance 2, each with its distance) and tokenNearMisses (up to 5 indexed names built "
            + "from pieces of this name, each with the pieces it adds).";

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("db/schema.sql", """
                CREATE TABLE CUSTODY_TXN (
                    ID BIGINT PRIMARY KEY,
                    AMOUNT DECIMAL(18, 2)
                );

                CREATE TABLE SETTLEMENT_TXN (
                    ID BIGINT PRIMARY KEY,
                    AMOUNT DECIMAL(18, 2)
                );
                """);
        write("src/main/resources/applicationContext.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans">
                    <bean id="acmePropertyService" class="com.acme.config.AcmePropertyService"/>
                </beans>
                """);
        write("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE struts PUBLIC "-//Apache Software Foundation//DTD Struts Configuration 2.5//EN"
                        "http://struts.apache.org/dtds/struts-2.5.dtd">
                <struts>
                    <package name="ledger" extends="struts-default">
                        <action name="ledger" class="com.acme.web.LedgerAction">
                            <result>/ledger.jsp</result>
                        </action>
                    </package>
                </struts>
                """);
        write("src/main/java/com/acme/config/AcmePropertyService.java", """
                package com.acme.config;

                public class AcmePropertyService {
                }
                """);
        write("src/main/java/com/acme/web/LedgerAction.java", """
                package com.acme.web;

                public class LedgerAction {
                    public String execute() {
                        return "success";
                    }
                }
                """);
        write("src/main/java/com/acme/storage/MybatisStorageDao.java", """
                package com.acme.storage;

                public class MybatisStorageDao {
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

    private static String mcp(String name) {
        return ResponseJson.toJson(new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(Map.of("name", name)));
    }

    /** Both surfaces, asserted byte-equal, then parsed. */
    private static JsonNode resolve(String name) throws Exception {
        String cli = cli("resolve", "--format", "json", "--name", name);
        assertThat(cli).as("CLI JSON equals the MCP payload for " + name).isEqualTo(mcp(name));
        return JSON.readTree(cli);
    }

    private static String uniqueId(String name) throws Exception {
        JsonNode reply = resolve(name);
        assertThat(reply.has("unique")).as(name + " is a positive control and resolves unique").isTrue();
        assertThat(reply.has("tokenNearMisses")).isFalse();
        return reply.path("unique").path("artifactId").asText();
    }

    private static JsonNode rows(String json) throws Exception {
        return JSON.readTree(json);
    }

    @Test
    void aVersionSuffixedTableNameNamesTheTableAndThePiecesItAdds() throws Exception {
        String table = uniqueId("CUSTODY_TXN");

        JsonNode reply = resolve("CUSTODY_TXN_V2");

        assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
        assertThat(reply.has("nearMisses")).as("CUSTODY_TXN is three edits away").isFalse();
        assertThat(reply.path("tokenNearMisses")).isEqualTo(rows(
                "[{\"name\":\"CUSTODY_TXN\",\"artifactId\":\"" + table + "\",\"extraTokens\":[\"v\",\"2\"]}]"));
    }

    @Test
    void aProjectPrefixedTableNameNamesTheTable() throws Exception {
        String table = uniqueId("SETTLEMENT_TXN");

        assertThat(resolve("ACME_SETTLEMENT_TXN").path("tokenNearMisses")).isEqualTo(rows(
                "[{\"name\":\"SETTLEMENT_TXN\",\"artifactId\":\"" + table + "\",\"extraTokens\":[\"acme\"]}]"));
    }

    @Test
    void aVersionSuffixedClassNameCarriesBothLists() throws Exception {
        String dao = uniqueId("MybatisStorageDao");

        JsonNode reply = resolve("MybatisStorageDaoV2");

        assertThat(reply.path("nearMisses")).isEqualTo(rows(
                "[{\"name\":\"MybatisStorageDao\",\"distance\":2,\"artifactId\":\"" + dao + "\"}]"));
        assertThat(reply.path("tokenNearMisses")).isEqualTo(rows(
                "[{\"name\":\"MybatisStorageDao\",\"artifactId\":\"" + dao + "\",\"extraTokens\":[\"v\",\"2\"]}]"));
    }

    @Test
    void aNameNothingIsBuiltFromKeepsTheHonestNegativeAlone() throws Exception {
        JsonNode reply = resolve("custodyTransactionAction");

        assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
        assertThat(reply.has("tokenNearMisses")).isFalse();
    }

    @Test
    void theSamePiecesReorderedNameTheTableWithNoAddedPieces() throws Exception {
        String table = uniqueId("CUSTODY_TXN");

        assertThat(resolve("TxnCustody").path("tokenNearMisses")).isEqualTo(rows(
                "[{\"name\":\"CUSTODY_TXN\",\"artifactId\":\"" + table + "\"}]"));
    }

    @Test
    void positiveControlsResolveWithoutTokenRows() throws Exception {
        uniqueId("SETTLEMENT_TXN");
        uniqueId("MybatisStorageDao");
        JsonNode bean = resolve("acmePropertyService");
        assertThat(bean.has("noExactMatch")).isFalse();
        assertThat(bean.has("tokenNearMisses")).isFalse();
    }

    @Test
    void aSearchForTheMissingNameCarriesTheTwoListPointer() throws Exception {
        JsonNode page = JSON.readTree(cli("search", "CUSTODY_TXN_V2", "--format", "json"));

        assertThat(page.findValuesAsText("expectedEffect")).contains(HINT);
        assertThat(page.toString()).doesNotContain("tokenNearMisses\":[");
    }
}
