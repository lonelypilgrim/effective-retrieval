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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 520 (SC-001, US1-1, TQ-004): real {@code com.acme} sources indexed through the shipped plugin set and the
 * CLI {@code index} verb. Five other {@code Builder} classes have ids that sort before {@code Outer.Builder}'s, so 317's
 * (distance, name, id) order would fill the five near-miss rows without it. For the wrong-package spelling, both served
 * surfaces list {@code Outer.Builder} first, in the unchanged three-key row shape.
 */
class DottedNearMissEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OUTER_BUILDER = "java.class:com.acme.ledger.Outer.Builder";
    private static final List<String> DECOYS = List.of(
            "java.class:com.acme.alpha.Builder",
            "java.class:com.acme.apps.Kit.Builder",
            "java.class:com.acme.beta.Builder",
            "java.class:com.acme.gamma.Builder",
            "java.class:com.acme.kappa.Builder");

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("src/main/java/com/acme/ledger/Outer.java", """
                package com.acme.ledger;

                public class Outer {
                    public static final class Builder {
                        public Builder() {
                        }
                    }

                    public Builder builder() {
                        return new Builder();
                    }
                }
                """);
        write("src/main/java/com/acme/apps/Kit.java", """
                package com.acme.apps;

                public class Kit {
                    public static class Builder {
                    }
                }
                """);
        for (String pkg : List.of("alpha", "beta", "gamma", "kappa")) {
            write("src/main/java/com/acme/" + pkg + "/Builder.java",
                    "package com.acme." + pkg + ";\n\npublic class Builder {\n}\n");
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
        assertThat(resolve("com.acme.ledger.Outer.Builder").path("unique").path("artifactId").asText())
                .isEqualTo(OUTER_BUILDER);
        for (String decoy : DECOYS) {
            String qualified = decoy.substring("java.class:".length());
            assertThat(resolve(qualified).path("unique").path("artifactId").asText()).as(qualified).isEqualTo(decoy);
            assertThat(decoy).as("each decoy's id sorts before the class's under 317").isLessThan(OUTER_BUILDER);
        }
    }

    @Test
    void aWrongPackageNameListsTheClassItNamedFirstOnBothSurfaces() throws Exception {
        JsonNode reply = resolve("com.acme.zz.Outer.Builder");

        assertThat(reply.has("unique")).isFalse();
        assertThat(reply.has("candidates")).isFalse();
        assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
        assertThat(reply.path("diagnostics").findValuesAsText("code")).contains("resolve.no_match");
        List<String> ids = nearMissIds(reply);
        assertThat(ids).hasSize(5);
        assertThat(ids.getFirst()).isEqualTo(OUTER_BUILDER);
        JsonNode first = reply.path("nearMisses").get(0);
        List<String> keys = new ArrayList<>();
        first.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).as("the row shape is unchanged").containsExactly("name", "distance", "artifactId");
        assertThat(first.path("name").asText()).isEqualTo("Builder");
        assertThat(first.path("distance").asInt()).isZero();
    }

    @Test
    void anUndottedTypoKeeps317sOrderOnTheSameTree() throws Exception {
        // "Buildr" is one edit from every Builder; 317 orders them by lowercase name and then id, so the five
        // decoys fill the list and the ledger class does not appear.
        assertThat(nearMissIds(resolve("Buildr"))).containsExactlyElementsOf(DECOYS);
    }

    @Test
    void theManualSaysHowSameDistanceRowsAreOrdered() {
        assertThat(ResolveSymbolTool.MANUAL)
                .contains("rows at the same distance are ordered by how much of the qualified name they share");
    }
}
