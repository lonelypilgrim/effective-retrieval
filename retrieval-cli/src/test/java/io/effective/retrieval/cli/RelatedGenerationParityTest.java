package io.effective.retrieval.cli;

import static io.effective.retrieval.mcp.RelatedGenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.RelatedGenerationFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Real CLI dispatch versus the JSON-RPC tool gateway, including unavailable index states. */
class RelatedGenerationParityTest {
    @TempDir Path root;

    @ParameterizedTest
    @CsvSource({"UNBOUND,false", "UNBOUND,true", "UNINDEXED,false", "UNINDEXED,true",
            "INDEXED,false", "INDEXED,true"})
    void unavailableAndKnownGenerationsRemainIdenticalAcrossTransports(State state, boolean refused) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, state)) {
            String request = prompt(refused);
            String mcp = fixture.call(request);
            var cli = CliTestFixture.run(new RetrievalCliFacade(fixture.service()),
                    "related-context", request, "--format", "json");
            assertThat(cli.exitCode()).as(cli.stderr()).isZero();
            assertThat(cli.stderr()).isEmpty();
            JsonNode packet = ResponseJson.mapper().readTree(cli.stdout());
            assertThat(packet.has("generationId")).isTrue();
            assertThat(packet.get("generationId"))
                    .isEqualTo(ResponseJson.mapper().valueToTree(state == State.INDEXED ? GEN : null));
            assertThat(packet.path("snapshotId").asText())
                    .isEqualTo(state == State.INDEXED ? "index:gen-433:gen-433" : "index:null:null");
            assertThat(packet.path("freshness").asText()).isEqualTo(state == State.INDEXED ? "FRESH" : "NOT_INDEXED");
            List<String> ids = new ArrayList<>();
            packet.path("rankedResources").forEach(row -> ids.add(row.path("artifactId").asText()));
            assertThat(ids).containsExactlyElementsOf(state == State.INDEXED && !refused ? List.of(ID) : List.of());
            List<String> codes = new ArrayList<>();
            packet.path("diagnostics").forEach(row -> codes.add(row.path("code").asText()));
            assertThat(codes).containsExactlyElementsOf(refused ? List.of("related.prompt_ceiling_exceeded")
                    : state == State.INDEXED ? List.of() : List.of("related.low_signal"));
            assertThat(cli.stdout().getBytes(StandardCharsets.UTF_8))
                    .isEqualTo((mcp + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Detail.class, names = {"SPARSE", "ANNOTATED"})
    void seededSparseAndPopulatedMetadataRemainIdentical(Detail detail) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED, detail)) {
            String mcp = fixture.call(Map.of("prompt", prompt(false), "seedArtifactIds", List.of(ID)));
            var cli = CliTestFixture.run(new RetrievalCliFacade(fixture.service()),
                    "related-context", prompt(false), "--seeds", ID, "--format", "json");
            assertThat(cli.exitCode()).as(cli.stderr()).isZero();
            assertThat(cli.stderr()).isEmpty();
            JsonNode packet = ResponseJson.mapper().readTree(cli.stdout());
            assertThat(packet.path("generationId").asText()).isEqualTo(GEN);
            assertThat(packet.path("snapshotId").asText()).isEqualTo("index:gen-433:gen-433");
            assertThat(packet.path("freshness").asText()).isEqualTo("FRESH");
            assertThat(packet.path("rankedResources").size()).isEqualTo(1);
            assertThat(packet.at("/rankedResources/0/artifactId").asText()).isEqualTo(ID);
            assertThat(packet.path("diagnostics").size()).isZero();
            boolean sparse = detail == Detail.SPARSE;
            for (String pointer : List.of("/rankedResources/0/qualifiedName", "/rankedResources/0/role",
                    "/evidencePacket/0/sourcePath", "/evidencePacket/0/lineStart", "/evidencePacket/0/lineEnd")) {
                // Feature 498 (ROADMAP #303): an unavailable value is ABSENT, never an explicit null —
                // identically on both transports, which the byte comparison below still proves.
                assertThat(packet.at(pointer).isMissingNode()).as(pointer).isEqualTo(sparse);
                assertThat(packet.at(pointer).isNull()).as(pointer).isFalse();
            }
            assertThat(packet.at("/evidencePacket/0/snippet").isMissingNode()).isTrue();
            assertThat(packet.at("/rankedResources/0/rankEvidence").isArray()).isTrue();
            assertThat(cli.stdout().getBytes(StandardCharsets.UTF_8))
                    .isEqualTo((mcp + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }
}
