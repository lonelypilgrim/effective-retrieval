package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 526 (US1 AS1-AS3, AS5; US2 AS1; T005, T005c): over a real tree indexed by the shipped plugin set, a search
 * that finds a handler serves the XML entries it handles as GRAPH rows, after the lexical rows, with the canonical
 * rationale, on MCP and CLI alike. Each query shares no token with the entry it reaches (since 511 an entry's text
 * carries its handler value, so the handler's own name would find the entry lexically): the bean is found by its
 * class, and each method by its parameter type. Synthetic {@code com.acme} only.
 */
class AppendixFollowServedFixtureTest {

    static final String NIGHTLY = "entrypoint.profile:config/routes.xml#nightlyClose";
    static final String QUARTER = "entrypoint.profile:config/routes.xml#quarterEnd";
    static final String POSTING = "entrypoint.profile.service:config/services.xml#postJournal";
    static final String BEAN = "spring.bean:sweepTarget";
    static final String SETTLE = "java.method:com.acme.ledger.Closer#settle(Voucher)";
    static final String BOOK = "java.method:com.acme.posting.Booker#book(Receipt)";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void indexTheFixture() throws Exception {
        write("src/main/java/com/acme/billing/ArchiveJob.java",
                "package com.acme.billing;\npublic class ArchiveJob {\n}\n");
        write("src/main/java/com/acme/ledger/Voucher.java", "package com.acme.ledger;\npublic class Voucher {\n}\n");
        write("src/main/java/com/acme/ledger/Closer.java",
                "package com.acme.ledger;\npublic class Closer {\n  public void settle(Voucher v) {\n  }\n}\n");
        write("src/main/java/com/acme/posting/Receipt.java", "package com.acme.posting;\npublic class Receipt {\n}\n");
        write("src/main/java/com/acme/posting/Booker.java",
                "package com.acme.posting;\npublic class Booker {\n  public void book(Receipt r) {\n  }\n}\n");
        write("src/main/resources/beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"sweepTarget\" class=\"com.acme.billing.ArchiveJob\"/>\n"
                        + "</beans>\n");
        write("config/routes.xml",
                "<routes>\n"
                        + "  <route name=\"nightlyClose\" handler=\"sweepTarget\"/>\n"
                        + "  <route name=\"quarterEnd\" handler=\"com.acme.ledger.Closer\" method=\"settle\"/>\n"
                        + "</routes>\n");
        write("config/services.xml",
                "<services>\n"
                        + "  <service name=\"postJournal\" engine=\"java\" location=\"com.acme.posting.Booker\""
                        + " invoke=\"book\"/>\n"
                        + "</services>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - files: [\"**/routes.xml\"]\n"
                        + "        element: route\n"
                        + "        idAttributes: [name]\n"
                        + "        handler:\n"
                        + "          classAttribute: handler\n"
                        + "          methodAttribute: method\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        name: acme.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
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

    private AgentNavigationResponse<RankedResult> mcp(String query, boolean graphExpand) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("detailLevel", "full");
        input.put("graphExpand", graphExpand);
        return new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input);
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static List<RankedResult> graphRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).toList();
    }

    /**
     * The served page is the lexical page followed by exactly {@code entry}, a GRAPH row reached from {@code seed}
     * over {@code linkType}; the lexical page, which already holds the seed, is the {@code graphExpand=false} page.
     */
    private void assertServedAfterTheLexicalRows(String query, String seed, String entry, String linkType) {
        List<RankedResult> off = mcp(query, false).data();
        List<RankedResult> on = mcp(query, true).data();

        assertThat(ids(off)).as("precondition: the seed is lexical").contains(seed);
        assertThat(ids(off)).as("precondition: the entry is not lexical").doesNotContain(entry);
        List<String> expected = new ArrayList<>(ids(off));
        expected.add(entry);
        assertThat(ids(on)).containsExactlyElementsOf(expected);
        assertThat(graphRows(on)).singleElement().satisfies(row -> {
            assertThat(row.artifactId()).isEqualTo(entry);
            assertThat(row.explanation())
                    .isEqualTo("graph-expanded from " + seed + " via " + linkType + " (INFERRED)");
        });
    }

    @Test
    void aBeanHandledRouteFollowsTheBeansClassSearch() {
        assertServedAfterTheLexicalRows("ArchiveJob", BEAN, NIGHTLY, "entrypoint.profile.handler_bean");
    }

    @Test
    void aMethodHandledRouteFollowsTheMethodsSearch() {
        assertServedAfterTheLexicalRows("Voucher", SETTLE, QUARTER, "entrypoint.profile.handled_by");
    }

    @Test
    void aJavaServiceFollowsItsMethodsSearch() {
        assertServedAfterTheLexicalRows("Receipt", BOOK, POSTING, "entrypoint.profile.service.handled_by");
    }

    @Test
    void graphExpandOffServesNoGraphRow() {
        for (String query : List.of("ArchiveJob", "Voucher", "Receipt")) {
            assertThat(graphRows(mcp(query, false).data())).as(query).isEmpty();
        }
    }

    @Test
    void cliAndMcpServeTheSameBytesWithTheAppendixAndWithout() {
        String on = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp("ArchiveJob", true), DetailLevel.FULL));
        String off = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp("ArchiveJob", false), DetailLevel.FULL));

        Invocation cliOn = cli("search", "ArchiveJob", "--detailLevel", "full", "--format", "json");
        Invocation cliOff = cli("search", "ArchiveJob", "--detailLevel", "full", "--format", "json",
                "--no-graph-expand");

        assertThat(cliOn.exit()).as(cliOn.err()).isZero();
        assertThat(cliOff.exit()).as(cliOff.err()).isZero();
        assertThat(cliOn.out().stripTrailing()).isEqualTo(on).contains(NIGHTLY);
        assertThat(cliOff.out().stripTrailing()).isEqualTo(off).doesNotContain(NIGHTLY);
    }

    @Test
    void theShippedFactoryAcceptsExactlyTheSixHandlerLinksWithoutALine() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();

        // Feature 526's three, and feature 527's one each from jaxrs, scheduling and web-xml.
        assertThat(factory.appendixFollows()).containsExactlyInAnyOrderElementsOf(Set.of(
                "entrypoint.profile.handled_by", "entrypoint.profile.service.handled_by",
                "entrypoint.profile.handler_bean",
                "jaxrs.endpoint.handled_by", "scheduling.runs", "web.routes_to"));
        assertThat(factory.appendixFollowDiagnostics()).isEmpty();
    }

    @Test
    void aFactoryWithoutTheOwningPluginRefusesEachDeclarationWithItsLine() {
        // The declarations come from the classpath's contributions; ownership comes from the factory's plugins.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of());

        assertThat(factory.appendixFollows()).isEmpty();
        // Plugin-id order, then each plugin's declarations in sorted order (the registry's single scan).
        assertThat(factory.appendixFollowDiagnostics()).containsExactly(
                unowned("entrypoint-xml", "entrypoint.profile.handled_by"),
                unowned("entrypoint-xml", "entrypoint.profile.handler_bean"),
                unowned("entrypoint-xml", "entrypoint.profile.service.handled_by"),
                unowned("jaxrs", "jaxrs.endpoint.handled_by"),
                unowned("scheduling", "scheduling.runs"),
                unowned("web-xml", "web.routes_to"));
    }

    private static String unowned(String plugin, String type) {
        return "linktype.appendix.unowned: plugin '" + plugin + "' declared an appendix follow for link type '"
                + type + "' it does not own; ignored";
    }
}
