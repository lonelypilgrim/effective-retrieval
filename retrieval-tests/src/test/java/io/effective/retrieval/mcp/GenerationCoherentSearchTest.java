package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Kind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GenerationCoherentSearchTest {
    @TempDir Path dir;

    // Pause exactly after the real service returns rows. The writer uses a different service and thread,
    // so neither the service binding nor the verified-read nesting guard can mask the publication.
    private static final class Interleaved extends RetrievalService {
        final RetrievalService reader;
        Runnable beforeStructural = () -> {};
        Runnable publish = () -> {};
        Runnable afterStatus = () -> {};

        Interleaved(RetrievalService reader) {
            this.reader = reader;
        }

        @Override
        public <T> T readVerified(Supplier<T> body) {
            return reader.readVerified(body);
        }

        @Override
        public RetrievalStatus status() {
            RetrievalStatus status = reader.status();
            afterStatus.run();
            return status;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(String query, String kind,
                String module, RetrievalControls controls, String cursor, boolean badScope,
                boolean badConfidence, boolean badPhase) {
            var page = reader.searchArtifactsForAgent(query, kind, module, controls, cursor,
                    badScope, badConfidence, badPhase);
            publish.run();
            return page;
        }

        @Override
        public StructuralSearchOutcome structuralSearchOutcome(StructuralSearchRequest request) {
            beforeStructural.run();
            var page = reader.structuralSearchOutcome(request);
            publish.run();
            return page;
        }
    }

    private static Map<String, Object> args(String tool) {
        return tool.equals("search_artifacts") ? Map.of("query", "Alpha")
                : Map.of("match", Map.of("kind", "java.class"));
    }

    private static void assertRows(com.fasterxml.jackson.databind.JsonNode page, String tool, Kind kind) {
        var rows = page.path("data");
        if (kind == Kind.COVERAGE_VIOLATION) {
            assertThat(rows.size()).isZero();
            if ("search_artifacts".equals(tool)) {
                assertThat(page.path("summary").asText()).startsWith("0 ranked result(s)");
            } else {
                assertThat(page.path("summary").asText()).isEqualTo("0 structural match(es)");
            }
            return;
        }
        var ids = new java.util.ArrayList<String>();
        rows.forEach(row -> ids.add(row.path("id").asText()));
        if ("search_artifacts".equals(tool)) {
            assertThat(ids).containsExactly("java.class:app.Alpha");
        } else {
            assertThat(ids).containsExactly("java.class:app.Alpha", "java.class:app.Beta");
        }
    }

    private static void rejectsCrossing(McpToolGateway gateway, String tool) {
        assertThatThrownBy(() -> gateway.invoke(tool, args(tool)))
                .isExactlyInstanceOf(IndexAttemptFailure.class)
                .satisfies(error -> {
                    var diagnostic = ((IndexAttemptFailure) error).diagnostic();
                    assertThat(diagnostic.code()).isEqualTo("index.publication_incomplete");
                    assertThat(diagnostic.details()).containsEntry("stage", "read_generation_changed");
                });
    }

    @ParameterizedTest
    @CsvSource({"search_artifacts,CLEAN,COVERAGE_VIOLATION", "structural_search,CLEAN,COVERAGE_VIOLATION",
            "search_artifacts,COVERAGE_VIOLATION,CLEAN", "structural_search,COVERAGE_VIOLATION,CLEAN"})
    void publicationBetweenRowsAndHealthRejectsTheWholePage(String tool, Kind from, Kind to) throws Exception {
        var project = DegradedIndexFixtures.prepare(from, dir);
        var replacement = DegradedIndexFixtures.prepareForIndex(to, dir.resolve("writer"));
        var service = new Interleaved(project.bind());
        var writer = replacement.factory().create(project.root());
        try {
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            var first = ServedReplyFixture.call(gateway, tool, args(tool)).wire();
            assertThat(first.path("generationId").asText()).isEqualTo(project.producing().artifactGenerationId());
            assertThat(first.has("freshness")).isEqualTo(from.degraded());
            assertRows(first, tool, from);

            service.publish = () -> {
                var published = CompletableFuture.supplyAsync(() -> writer.indexProjectForced(project.root()))
                        .orTimeout(30, TimeUnit.SECONDS).join();
                assertThat(published.freshness()).isEqualTo(to.producing());
                assertThat(published.artifactGenerationId()).isNotEqualTo(project.producing().artifactGenerationId());
            };
            rejectsCrossing(gateway, tool);

            service.publish = () -> {};
            var next = ServedReplyFixture.call(gateway, tool, args(tool)).wire();
            assertThat(next.path("generationId").asText()).isEqualTo(writer.status().artifactGenerationId());
            assertThat(next.has("freshness")).isEqualTo(to.degraded());
            assertThat(next.has("degradedCauses")).isEqualTo(to.degraded());
            assertRows(next, tool, to);
            if (to.degraded()) {
                assertThat(next.path("freshness").asText()).isEqualTo("INVALID");
                assertThat(next.path("degradedCauses").toString()).isEqualTo("[\"index.coverage_violation\"]");
            }
        } finally {
            writer.release();
            service.reader.release();
        }
    }

    @Test
    void restoredGenerationWithANewServingEpochStillInvalidatesTheRead() {
        var project = DegradedIndexFixtures.prepare(Kind.CLEAN, dir);
        var service = new Interleaved(project.bind());
        var publication = IndexingCoordinator.workspacePath(project.root()).resolve("index-publication.json");
        try {
            service.publish = () -> {
                try {
                    var json = new ObjectMapper();
                    ObjectNode node = (ObjectNode) json.readTree(publication.toFile());
                    node.put("servingEpoch", "another-epoch");
                    json.writeValue(publication.toFile(), node);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            };
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            rejectsCrossing(gateway, "search_artifacts");
            assertThat(service.status().freshness()).isEqualTo("FRESH");
            assertThat(service.status().artifactGenerationId()).isEqualTo(project.producing().artifactGenerationId());
        } finally {
            service.reader.release();
        }
    }

    @ParameterizedTest
    @CsvSource({"search_artifacts,false", "structural_search,false", "structural_search,true"})
    void unavailableHealthCannotStripTheWarningEvenWhenTheOuterEpochIsStable(String tool, boolean duringRows)
            throws Exception {
        Kind kind = duringRows ? Kind.EXTRACTION_INCOMPLETE : Kind.COVERAGE_VIOLATION;
        var project = DegradedIndexFixtures.prepare(kind, dir);
        var service = new Interleaved(project.bind());
        try {
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            var file = IndexingCoordinator.workspacePath(project.root()).resolve("index-publication.json");
            byte[] original = Files.readAllBytes(file);
            var json = new ObjectMapper();
            byte[] pending = json.writeValueAsBytes(((ObjectNode) json.readTree(original)).put("phase", "PENDING"));
            var first = ServedReplyFixture.call(gateway, tool, args(tool)).wire();
            assertThat(first.path("freshness").asText()).isEqualTo(kind.served());
            assertRows(first, tool, kind);
            if (duringRows) {
                service.beforeStructural = () -> replaceReceipt(file, pending);
                service.publish = () -> replaceReceipt(file, original);
            } else {
                service.publish = () -> replaceReceipt(file, pending);
                service.afterStatus = () -> replaceReceipt(file, original);
            }
            assertThatThrownBy(() -> gateway.invoke(tool, args(tool)))
                    .isExactlyInstanceOf(IndexAttemptFailure.class)
                    .satisfies(error -> assertThat(((IndexAttemptFailure) error).diagnostic().code())
                            .isEqualTo("index.publication_incomplete"));
            assertThat(Files.readAllBytes(file)).isEqualTo(original);
            service.beforeStructural = () -> {};
            service.publish = () -> {};
            service.afterStatus = () -> {};
            var recovered = ServedReplyFixture.call(gateway, tool, args(tool)).wire();
            assertThat(recovered.get("generationId")).isEqualTo(first.get("generationId"));
            assertThat(recovered.get("freshness")).isEqualTo(first.get("freshness"));
            assertThat(recovered.path("degradedCauses")).isEqualTo(json.valueToTree(kind.causes()));
            assertRows(recovered, tool, kind);
        } finally {
            service.reader.release();
        }
    }

    private static void replaceReceipt(Path file, byte[] bytes) {
        try {
            Files.write(file, bytes);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"markdown", "plain"})
    void textDisclosesDegradationEvenForEmptySearches(String format) throws Exception {
        for (var kind : List.of(Kind.CLEAN, Kind.COVERAGE_VIOLATION, Kind.EXTRACTION_INCOMPLETE)) {
            var reader = DegradedIndexFixtures.prepare(kind, dir.resolve(kind.name())).bind();
            try {
                var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(reader), null);
                var rendered = ServedReplyFixture.call(gateway, "search_artifacts",
                        Map.of("query", "Alpha", "responseFormat", format)).wire();
                assertThat(rendered.path("responseFormat").asText()).isEqualTo(format);
                String text = rendered.path("rendered").asText();
                if (kind.degraded()) {
                    assertThat(text).startsWith("Index " + kind.served() + " (" + kind.causes().getFirst() + ")\n");
                } else {
                    var page = new io.effective.retrieval.mcp.tools.SearchArtifactsTool(new McpRetrievalFacade(reader))
                            .handle(Map.of("query", "Alpha"));
                    var expected = new io.effective.retrieval.mcp.render.SearchResultsRenderer(
                            io.effective.retrieval.mcp.render.ResponseFormat.parse(format, null)).render(page);
                    assertThat(text).isEqualTo(expected);
                }
            } finally {
                reader.release();
            }
        }
    }
}
