package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.mcp.tools.AssembleRelatedContextTool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 395 (ROADMAP #297) — contracts C9 and C10.
 *
 * <p><b>Why this class exists at all.</b> The tool declared {@code "maxLength": 8192} on {@code prompt}
 * from its first commit (feature 180) and applied nothing: there is no JSON-Schema validator on the MCP
 * dispatch path (feature 312), so the keyword was documentation no test read. The measurement then
 * showed the number was not merely unenforced but WRONG — refusing at 8,192 costs measurable packet
 * recall, because five scored instances between 8,192 and 25,000 retrieve gold. So the schema moved to
 * the served value, and this guard is what stops the two drifting apart again.
 */
class PacketPromptSchemaAgreementTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SCHEMA = "mcp/tools/assemble_related_context.schema.json";

    // ===================================================== C9 — the declared limit IS the served limit

    @Test
    void theSchemaMaxLengthEqualsTheServedCeiling() throws IOException {
        assertThat(promptSchema().path("maxLength").asInt())
                .as("a caller who sizes its paste to the advertised limit must not be refused, and a "
                        + "caller who is refused must have been able to see the limit first")
                .isEqualTo(PacketPromptBounds.CEILING);
    }

    @Test
    void theSchemaMaxLengthIsNoLongerTheUnenforcedEightThousandOneHundredNinetyTwo() throws IOException {
        // Named explicitly rather than left implicit in the equality above: 8,192 is the value this
        // feature found and refuted, and a future edit that restored it while also moving the constant
        // would satisfy the equality while undoing the measurement.
        assertThat(promptSchema().path("maxLength").asInt()).isNotEqualTo(8_192);
    }

    @Test
    void theServedSentenceStatesTheLimit() {
        // Read through the DESCRIPTOR, not the constant: what a client sees in `tools/list` is the
        // descriptor's description, and a test on the field would still pass if the descriptor stopped
        // using it.
        assertThat(new AssembleRelatedContextTool().descriptor().description())
                .as("the limit is visible without triggering it")
                .contains(String.valueOf(PacketPromptBounds.CEILING))
                .contains("refused");
    }

    @Test
    void thePromptDescriptionSaysRefusedAndNotTruncated() throws IOException {
        String description = promptSchema().path("description").asText();
        assertThat(description).contains(String.valueOf(PacketPromptBounds.CEILING));
        assertThat(description).contains("REFUSED");
        assertThat(description).contains("never truncated");
        assertThat(description).contains("related.prompt_ceiling_exceeded");
    }

    // ================================================== C10 — the ranked-search path is not this path

    @Test
    void thePacketCeilingIsDeclaredIndependentlyOfTheSearchCeiling() throws IOException {
        // Separability, NOT inequality: the decision rule was free to select 25,000 and did, so the two
        // numbers coincide today. An assertion that they DIFFER would go red on a legitimate verdict.
        // What must hold is that they are two constants, each with its own derivation, so a later
        // re-decision of either cannot silently move the other.
        assertThat(PacketPromptBounds.class).isNotEqualTo(QueryGuardBounds.class);
        assertThat(PacketPromptBounds.class.getDeclaredFields())
                .anyMatch(f -> f.getName().equals("CEILING"));

        // Reflection alone cannot see the difference between a literal and an alias — both yield the
        // same int. So the SOURCE is read: `CEILING` must be initialised from a numeric literal, and
        // `PacketPromptBounds` must not reference `QueryGuardBounds` at all. Without this, writing
        // `CEILING = QueryGuardBounds.CEILING` would satisfy every other assertion in this class while
        // making FR-012 false.
        String source = Files.readString(Path.of("..").toRealPath().resolve(
                "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/"
                        + "PacketPromptBounds.java"));
        Matcher declaration = Pattern.compile(
                "public static final int CEILING\\s*=\\s*([^;]+);").matcher(source);
        assertThat(declaration.find()).as("CEILING is declared in PacketPromptBounds.java").isTrue();
        assertThat(declaration.group(1).trim())
                .as("a numeric literal, not a reference to another feature's constant")
                .matches("[0-9_]+");
        assertThat(source.replaceAll("(?s)/\\*.*?\\*/", ""))
                .as("and the class does not read QueryGuardBounds outside its javadoc")
                .doesNotContain("QueryGuardBounds");
    }

    @Test
    void theSearchSchemaKeepsItsOwnCeilingUntouched() throws IOException {
        JsonNode query = JSON.readTree(resource("mcp/tools/search_artifacts.schema.json"))
                .path("inputSchema").path("properties").path("query");
        assertThat(query.path("maxLength").asInt())
                .as("feature 392's declaration is not this feature's to move")
                .isEqualTo(QueryGuardBounds.CEILING);
    }

    @Test
    void noRankedSearchProductionFileReadsThePacketCeiling() throws IOException {
        // The ranked-search path must not learn about this constant at all. A read there would be the
        // first step toward one number serving two decisions.
        Path repo = Path.of("..").toRealPath();
        List<String> offenders = new java.util.ArrayList<>();
        for (String file : List.of(
                "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/"
                        + "AgentSearchReadModel.java",
                "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/search/"
                        + "VerboseQueryGuard.java",
                "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/"
                        + "QueryGuardBounds.java",
                "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/tools/SearchArtifactsTool.java")) {
            Path p = repo.resolve(file);
            if (Files.isRegularFile(p) && Files.readString(p).contains("PacketPromptBounds")) {
                offenders.add(file);
            }
        }
        assertThat(offenders).isEmpty();
    }

    // ---------------------------------------------------------------------------------- helpers

    private static JsonNode promptSchema() throws IOException {
        return JSON.readTree(resource(SCHEMA)).path("inputSchema").path("properties").path("prompt");
    }

    private static String resource(String ref) throws IOException {
        try (InputStream in = PacketPromptSchemaAgreementTest.class.getClassLoader()
                .getResourceAsStream(ref)) {
            assertThat(in).as("schema resource %s must exist", ref).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
