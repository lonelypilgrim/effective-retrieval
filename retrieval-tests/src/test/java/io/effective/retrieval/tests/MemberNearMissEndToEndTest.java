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
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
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
 * Feature 521 (SC-001, US1-1, TQ-004): real {@code com.acme} sources indexed through the shipped plugin set and the
 * CLI {@code index} verb. Five other owners declare {@code build()}, and their method ids sort before
 * {@code Outer#build()}'s, so 317's (distance, name, id) order fills the five near-miss rows without it. For a typo in
 * the member under the right owner, both served surfaces list the owner's {@code build()} first, in the unchanged
 * three-key row shape.
 */
class MemberNearMissEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OUTER_BUILD = "java.method:com.acme.ledger.Outer#build()";
    private static final List<String> DECOYS = List.of(
            "java.method:com.acme.alpha.A#build()",
            "java.method:com.acme.apps.Kit#build()",
            "java.method:com.acme.beta.B#build()",
            "java.method:com.acme.gamma.G#build()",
            "java.method:com.acme.kappa.K#build()");

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("src/main/java/com/acme/ledger/Outer.java", """
                package com.acme.ledger;

                public class Outer {
                    public void build() {
                    }
                }
                """);
        for (String decoy : DECOYS) {
            String qualified = decoy.substring("java.method:".length(), decoy.indexOf('#'));
            String pkg = qualified.substring(0, qualified.lastIndexOf('.'));
            String type = qualified.substring(qualified.lastIndexOf('.') + 1);
            write("src/main/java/" + qualified.replace('.', '/') + ".java",
                    "package " + pkg + ";\n\npublic class " + type + " {\n    public void build() {\n    }\n}\n");
        }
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

    private static String cli(String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"resolve", "--format", "json", "--name", name},
                new RetrievalCliFacade(service), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static String mcp(String name) {
        return ResponseJson.toJson(new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(Map.of("name", name)));
    }

    /** Both surfaces, asserted byte-equal, then parsed. */
    private static JsonNode resolve(String name) throws Exception {
        String cli = cli(name);
        assertThat(cli).as("CLI JSON equals the MCP payload for " + name).isEqualTo(mcp(name));
        return JSON.readTree(cli);
    }

    private static List<String> nearMissIds(JsonNode reply) {
        List<String> ids = new ArrayList<>();
        reply.path("nearMisses").forEach(row -> ids.add(row.path("artifactId").asText()));
        return ids;
    }

    @Test
    void theFixtureIsIndexedAsTheTestAssumes() throws Exception {
        assertThat(resolve("com.acme.ledger.Outer#build").path("unique").path("artifactId").asText())
                .isEqualTo(OUTER_BUILD);
        for (String decoy : DECOYS) {
            String member = decoy.substring("java.method:".length(), decoy.indexOf('('));
            assertThat(resolve(member).path("unique").path("artifactId").asText()).as(member).isEqualTo(decoy);
            assertThat(decoy).as("each decoy's id sorts before the owner's member under 317").isLessThan(OUTER_BUILD);
        }
    }

    @Test
    void aMemberTypoUnderTheRightOwnerListsItsMemberFirstOnBothSurfaces() throws Exception {
        JsonNode reply = resolve("com.acme.ledger.Outer#buildr");

        assertThat(reply.has("unique")).isFalse();
        assertThat(reply.has("candidates")).isFalse();
        assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
        assertThat(reply.path("diagnostics").findValuesAsText("code")).contains("resolve.no_match");
        List<String> ids = nearMissIds(reply);
        // All six build() rows are distance 1. The owner's leads (4 trailing + leading segments); the decoys each share
        // only the com.acme head, so 317's id order follows and the fifth decoy is cut.
        assertThat(ids).containsExactly(OUTER_BUILD, DECOYS.get(0), DECOYS.get(1), DECOYS.get(2), DECOYS.get(3));
        JsonNode first = reply.path("nearMisses").get(0);
        List<String> keys = new ArrayList<>();
        first.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).as("the row shape is unchanged").containsExactly("name", "distance", "artifactId");
        assertThat(first.path("name").asText()).isEqualTo("build");
        assertThat(first.path("distance").asInt()).isEqualTo(1);
    }

    @Test
    void anOwnerlessTypoKeeps317sOrderOnTheSameTree() throws Exception {
        // "buildr" has no owner: 317 orders the six build() methods by id, so the five decoys fill the list.
        assertThat(nearMissIds(resolve("buildr"))).containsExactlyElementsOf(DECOYS);
    }

    @Test
    void theManualTheSchemaAndTheHandbookStateTheMemberOrder() throws Exception {
        assertThat(ResolveSymbolTool.MANUAL).contains(
                "A member name with an owner (Type#member, pkg.Type.member) that matches nothing lists nearMisses at "
                        + "each distance by how much of that owner they share.");
        try (InputStream in = McpServerMain.class.getClassLoader()
                .getResourceAsStream("mcp/tools/resolve_symbol.schema.json")) {
            assertThat(in).isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).contains(
                    "521: for a member name with an owner, rows at one distance are ordered first by trailing, then "
                            + "leading, segments their owner shares with the written owner");
        }
        assertThat(Files.readString(reactorRoot().resolve("tests/fixtures/public-inputs/contracts/search-techniques-handbook.md")))
                .contains("For a member name with an owner (521)");
    }

    /** {@code er.reactor.root} when set, else the parent of the module directory surefire runs in. */
    private static Path reactorRoot() throws Exception {
        String configured = System.getProperty("er.reactor.root");
        Path root = (configured == null || configured.isBlank() ? Path.of("..") : Path.of(configured)).toRealPath();
        assertThat(root.resolve("retrieval-distribution/pom.xml")).as("the reactor root").isRegularFile();
        return root;
    }
}
