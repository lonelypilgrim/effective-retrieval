package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.Generation;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.Request;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReceiptPublicationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Object> UNAVAILABLE = Map.of(
            "status", "RECEIPTS_UNAVAILABLE", "reason", "publication_unavailable");

    @TempDir Path root;
    private Path publication;
    private String generation;

    @BeforeEach
    void publish() {
        ReceiptFixtures.tree(root);
        generation = ReceiptFixtures.index(root, true).artifactGenerationId();
        publication = IndexingCoordinator.workspacePath(root).resolve("index-publication.json");
        assertThat(GenerationPublication.inspect(root).generation()).isEqualTo(generation);
    }

    private void transition(String phase, String epoch) {
        try {
            var receipt = (ObjectNode) JSON.readTree(publication.toFile());
            receipt.put("phase", phase);
            receipt.put("servingEpoch", epoch);
            receipt.put("attemptId", "new-attempt");
            JSON.writeValue(publication.toFile(), receipt);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private SkipReceiptQuery.Reader crossing(Runnable afterRead) {
        return new SkipReceiptQuery.Reader() {
            @Override
            public Optional<Generation> generation() {
                return Optional.of(new Generation(generation, ReceiptFixtures.summary(root)));
            }

            @Override
            public boolean sidecarExists() {
                return Files.isRegularFile(SkipReceiptSidecar.path(publication.getParent()));
            }

            @Override
            public Optional<ReceiptSet> sidecar(String sha256) {
                var result = SkipReceiptSidecar.read(publication.getParent(), sha256);
                assertThat(result).isPresent();
                afterRead.run();
                return result;
            }
        };
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aNewEpochInvalidatesAnOtherwiseIdenticalAnswer(boolean lookup) {
        var request = lookup ? Request.lookup("src/big.alpha") : Request.listing();
        var original = SkipReceiptQuery.run(root, request);
        assertThat(original.get("status")).isEqualTo(lookup ? "IN_SCOPE" : "OK");
        var reader = crossing(() -> transition("COMPLETE", "different-serving-epoch"));

        assertThat(SkipReceiptQuery.queryVerified(root, request, reader)).isEqualTo(UNAVAILABLE);
        var current = GenerationPublication.inspect(root);
        assertThat(current.generation()).isEqualTo(generation);
        assertThat(current.servingEpoch()).isEqualTo("different-serving-epoch");
        assertThat(SkipReceiptQuery.run(root, request)).isEqualTo(original);
    }

    @Test
    void anAttemptOnlyTransitionPreservesTheAnswer() {
        String epoch = GenerationPublication.inspect(root).servingEpoch();
        var request = Request.lookup("src/bad1.alpha");
        var original = SkipReceiptQuery.run(root, request);
        assertThat(original.get("status")).isEqualTo("IN_SCOPE");
        var reader = crossing(() -> transition("CHECKING", epoch));

        assertThat(SkipReceiptQuery.queryVerified(root, request, reader)).isEqualTo(original);
        assertThat(GenerationPublication.inspect(root).checking()).isTrue();
        assertThat(SkipReceiptQuery.run(root, request)).isEqualTo(original);
        transition("COMPLETE", epoch);
        assertThat(SkipReceiptQuery.run(root, request)).isEqualTo(original);
    }

    @Test
    void corruptPublicationIsUnavailableEvenWithAnIntactDigest() throws IOException {
        Files.writeString(publication, "{broken");
        assertThat(SkipReceiptQuery.run(root, Request.listing())).isEqualTo(UNAVAILABLE);
    }

    @Test
    void readableGenerationDoesNotExcuseAnUnreadableReceiptSummary() throws IOException {
        Path manifest = IndexingCoordinator.manifestPath(root);
        var damaged = (ObjectNode) JSON.readTree(manifest.toFile());
        assertThat(damaged.path("generationId").asText()).isEqualTo(generation);
        ((ObjectNode) damaged.get("coverageCensus")).put("receiptSummary", "invalid");
        JSON.writeValue(manifest.toFile(), damaged);
        assertThat(SkipReceiptQuery.run(root, Request.listing())).isEqualTo(UNAVAILABLE);
    }

    @Test
    void aMissingGraphInvalidatesAnOtherwiseValidManifestAndSidecar() throws IOException {
        Files.delete(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(SkipReceiptQuery.run(root, Request.lookup("src/bad1.alpha"))).isEqualTo(UNAVAILABLE);
    }

    @Test
    void coherentLegacyAndNeverIndexedRemainDistinct() throws IOException {
        var request = Request.listing();
        var original = SkipReceiptQuery.run(root, request);
        Files.delete(publication);
        assertThat(SkipReceiptQuery.run(root, request)).isEqualTo(original);
        assertThat(SkipReceiptQuery.run(root.resolve("absent"), request)).isEqualTo(
                Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "not_indexed"));
    }

    @Test
    void crossingAStorageLossCannotExposeItsEarlierReason() {
        generation = io.effective.retrieval.core.runtime.index.ReceiptWriteFault.publish(root).artifactGenerationId();
        var reader = new SkipReceiptQuery.Reader() {
            @Override
            public Optional<Generation> generation() {
                var summary = ReceiptFixtures.summary(root);
                assertThat(summary.unavailableReason()).isEqualTo("sidecar_write_failed");
                transition("COMPLETE", "different-serving-epoch");
                return Optional.of(new Generation(generation, summary));
            }

            @Override
            public boolean sidecarExists() {
                throw new AssertionError("no verified sidecar");
            }

            @Override
            public Optional<ReceiptSet> sidecar(String sha256) {
                throw new AssertionError("cannot use the orphan");
            }
        };
        assertThat(SkipReceiptQuery.queryVerified(root, Request.listing(), reader)).isEqualTo(UNAVAILABLE);
    }
}
