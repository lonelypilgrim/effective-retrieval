package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 526 (FR-003 member-seed scope; T005b, the S8 killer): with {@code memberSeed=true}, a class search seeds the
 * class's members ranked by their in-scope incoming degree. The handler method {@code zeta()} sorts after forty
 * {@code stepNN()} siblings, lies outside the fifteen lexical seeds, and has no incoming link but its route's, so it
 * is among the ten member seeds only when the member-seed ranking reads the declared follows; its route is then a
 * GRAPH row reached from it. The route's own text names the class, so it is a lexical match too, but forty siblings
 * put that copy below the served page of 30 rows. With {@code memberSeed} at its served default (off) the route is
 * not on the page.
 */
class AppendixFollowMemberSeedTest {

    static final String ROUTE = "entrypoint.profile:config/routes.xml#vaultTally";
    static final String ZETA = "java.method:com.acme.vault.Ledger#zeta()";
    static final int SIBLINGS = 40;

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
        StringBuilder ledger = new StringBuilder("package com.acme.vault;\npublic class Ledger {\n");
        for (int i = 0; i < SIBLINGS; i++) {
            ledger.append(String.format("  public void step%02d() {\n  }\n", i));
        }
        ledger.append("  public void zeta() {\n  }\n}\n");
        write("src/main/java/com/acme/vault/Ledger.java", ledger.toString());
        write("config/routes.xml",
                "<routes>\n"
                        + "  <route name=\"vaultTally\" handler=\"com.acme.vault.Ledger\" method=\"zeta\"/>\n"
                        + "</routes>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - files: [\"**/routes.xml\"]\n"
                        + "        element: route\n"
                        + "        idAttributes: [name]\n"
                        + "        handler:\n"
                        + "          classAttribute: handler\n"
                        + "          methodAttribute: method\n");
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(new String[] {"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true,
                        StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).as(err.toString(StandardCharsets.UTF_8)).isZero();
    }

    private List<RankedResult> search(Map<String, Object> controls) {
        Map<String, Object> input = new LinkedHashMap<>(controls);
        input.put("query", "Ledger");
        input.put("detailLevel", "full");
        return new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input).data();
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    @Test
    void theHandlerMethodLiesOutsideTheLexicalSeedWindow() {
        List<String> lexical = ids(search(Map.of("graphExpand", false, "maxResults", 60)));

        assertThat(lexical).contains(ZETA);
        assertThat(lexical.indexOf(ZETA)).isGreaterThanOrEqualTo(15);
        assertThat(ids(search(Map.of("graphExpand", false)))).doesNotContain(ROUTE);
    }

    @Test
    void aMemberSeededHandlerServesItsRouteAsAGraphRow() {
        List<RankedResult> rows = search(Map.of("memberSeed", true));

        assertThat(rows).filteredOn(r -> r.artifactId().equals(ROUTE)).singleElement().satisfies(row -> {
            assertThat(row.matchPhase()).isEqualTo(MatchPhase.GRAPH);
            assertThat(row.explanation())
                    .isEqualTo("graph-expanded from " + ZETA + " via entrypoint.profile.handled_by (INFERRED)");
        });
    }

    @Test
    void atTheServedMemberSeedDefaultTheRouteIsNotOnThePage() {
        assertThat(ids(search(Map.of()))).doesNotContain(ROUTE);
    }
}
