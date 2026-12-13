package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 270 (C4 T1/T2/T6/T7/T11): the full-rebuild path persisted via {@code fromArtifact}
 * ({@link LuceneArtifactSearch#indexFullRebuildToWorkspace}) is SEARCH-RESULT and STORED-FIELD
 * equivalent to the legacy persist path ({@code index()} in-memory + {@code save()} via
 * {@code fromStoredFields}). This is the FR-004 parity oracle: if {@code fromArtifact} and
 * {@code fromStoredFields} diverged for any field shape in the corpus, a battery query or the
 * stored-artifact round-trip would differ. Also pins determinism (T6) and generation metadata (T7).
 *
 * <p>The corpus deliberately exercises diverse field shapes — plain java.class/method, multiple
 * modules, and the multi-valued {@code searchContentTokens}/{@code searchDefiningContentTokens} +
 * {@code architecturalRole} stored fields (the 144/146 round-trip branches most at risk of loss).
 * Real-corpus exhaustiveness over every shape is covered by the T21 drift check on OpenMRS/OFBiz.
 */
class IndexFullRebuildParityTest {

    private static final String GEN = "generation-006";

    private static final String[] BATTERY = {
        "OrderService listAll", "RefundService refund", "InvoiceService billing",
        "PaymentGateway charge token", "token-alpha", "token-beta", "ShippingService",
    };

    private static Artifact rich(String id, String kind, String module, String name, String qn,
            String text, String path, String role, List<String> tokens, List<String> defining) {
        Evidence evidence = new Evidence("test-fixture", path, 1, 1, name, "fixture", Confidence.EXACT);
        Map<String, Object> fields = Map.of(
                ArchitecturalRole.FIELD, role,
                SearchContentTokens.FIELD, tokens,
                SearchContentTokens.DEFINING_FIELD, defining);
        return new Artifact(id, kind, module, name, qn, "summary for " + name, text, path, fields,
                "test-fixture", GEN, List.of(evidence));
    }

    private static List<Artifact> corpus() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.method:com.example.RefundService#refund()", "java.method", "payments",
                        "refund", "com.example.RefundService#refund()", "RefundService refund payments",
                        "src/main/java/com/example/RefundService.java"),
                artifact("java.class:com.example.InvoiceService", "java.class", "billing", "InvoiceService",
                        "com.example.InvoiceService", "InvoiceService invoices billing",
                        "src/main/java/com/example/InvoiceService.java"),
                rich("java.class:com.example.PaymentGateway", "java.class", "payments", "PaymentGateway",
                        "com.example.PaymentGateway", "PaymentGateway charge token alpha",
                        "src/main/java/com/example/PaymentGateway.java", "SERVICE",
                        List.of("token-alpha", "token-beta"), List.of("token-alpha")),
                rich("java.class:com.example.ShippingService", "java.class", "logistics", "ShippingService",
                        "com.example.ShippingService", "ShippingService shipping token beta",
                        "src/main/java/com/example/ShippingService.java", "COMPONENT",
                        List.of("token-beta"), List.of()));
    }

    /** Legacy persist: in-memory CREATE index + save() (fromStoredFields) + load() to serve on-disk. */
    private static LuceneArtifactSearch legacyPersisted(Path workspace, List<Artifact> corpus) {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(corpus, GEN);
        search.save(workspace);
        search.load(workspace);
        return search;
    }

    /** New persist: indexFullRebuildToWorkspace (fromArtifact straight to disk). */
    private static LuceneArtifactSearch directPersisted(Path workspace, List<Artifact> corpus) {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.indexFullRebuildToWorkspace(workspace, corpus, GEN);
        return search;
    }

    private static List<String> ids(List<RankedResult> results) {
        return results.stream().map(RankedResult::artifactId).toList();
    }

    @Test
    void directBuildSearchResultsEqualLegacyPersistForEveryQuery(@TempDir Path legacyWs,
            @TempDir Path directWs) {
        LuceneArtifactSearch legacy = legacyPersisted(legacyWs, corpus());
        LuceneArtifactSearch direct = directPersisted(directWs, corpus());

        for (String query : BATTERY) {
            List<RankedResult> legacyHits = legacy.searchCandidates(query, null, null, DEFAULT_CONTROLS);
            List<RankedResult> directHits = direct.searchCandidates(query, null, null, DEFAULT_CONTROLS);
            // Exact id order parity (the ranking contract).
            assertThat(ids(directHits))
                    .as("ranked ids for query '%s'", query)
                    .containsExactlyElementsOf(ids(legacyHits));
            // Score parity (T11 — same analyzer/codec/config => identical BM25 scores).
            assertThat(directHits).hasSameSizeAs(legacyHits);
            for (int i = 0; i < directHits.size(); i++) {
                assertThat(directHits.get(i).score())
                        .as("score for '%s' rank %d (%s)", query, i, directHits.get(i).artifactId())
                        .isEqualTo(legacyHits.get(i).score(), within(1e-9));
            }
        }
    }

    @Test
    void directBuildStoredArtifactsRoundTripEqualLegacyPersist(@TempDir Path legacyWs,
            @TempDir Path directWs) {
        LuceneArtifactSearch legacy = legacyPersisted(legacyWs, corpus());
        LuceneArtifactSearch direct = directPersisted(directWs, corpus());

        for (Artifact source : corpus()) {
            Artifact fromLegacy = legacy.getById(source.id()).orElseThrow();
            Artifact fromDirect = direct.getById(source.id()).orElseThrow();
            // Stored-field parity across the two persist paths (FR-004): identity, text, location,
            // and the reconstructed field map (incl. architecturalRole + content tokens) all match.
            assertThat(fromDirect.id()).isEqualTo(fromLegacy.id());
            assertThat(fromDirect.kind()).isEqualTo(fromLegacy.kind());
            assertThat(fromDirect.module()).isEqualTo(fromLegacy.module());
            assertThat(fromDirect.name()).isEqualTo(fromLegacy.name());
            assertThat(fromDirect.qualifiedName()).isEqualTo(fromLegacy.qualifiedName());
            assertThat(fromDirect.searchableText()).isEqualTo(fromLegacy.searchableText());
            assertThat(fromDirect.sourceLocation()).isEqualTo(fromLegacy.sourceLocation());
            assertThat(fromDirect.fields()).isEqualTo(fromLegacy.fields());
            assertThat(fromDirect.generationId()).isEqualTo(fromLegacy.generationId());
        }
    }

    @Test
    void directBuildIsDeterministicAcrossRepeatedRebuilds(@TempDir Path wsOne, @TempDir Path wsTwo) {
        LuceneArtifactSearch first = directPersisted(wsOne, corpus());
        LuceneArtifactSearch second = directPersisted(wsTwo, corpus());
        for (String query : BATTERY) {
            assertThat(ids(second.searchCandidates(query, null, null, DEFAULT_CONTROLS)))
                    .as("determinism for query '%s'", query)
                    .containsExactlyElementsOf(ids(first.searchCandidates(query, null, null, DEFAULT_CONTROLS)));
        }
    }

    @Test
    void directBuildCommitsTheRunGenerationId(@TempDir Path workspace) {
        LuceneArtifactSearch direct = directPersisted(workspace, corpus());
        // T7: the committed generation id is recoverable from the on-disk commit metadata.
        assertThat(direct.currentGenerationId()).contains(GEN);
        // And survives a fresh load() of the persisted directory.
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        reloaded.load(workspace);
        assertThat(reloaded.currentGenerationId()).contains(GEN);
    }
}
