package io.effective.retrieval.mcp;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ImpactPublicationFixture;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.madd.CacheEntry;
import io.effective.retrieval.mcp.madd.MaddConfig;
import io.effective.retrieval.mcp.madd.MaddContext;
import io.effective.retrieval.mcp.madd.McpResultCache;
import io.effective.retrieval.mcp.tools.ReadCachedResultTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ImpactCacheIdentityTest {
    private static final String GENERATION = "same";
    private static final String READ = "read_cached_result";
    @TempDir Path root;
    private final AtomicReference<String> binding = new AtomicReference<>();

    private McpToolGateway gateway(RetrievalService service) {
        binding.set(root.toString());
        return McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service) {
            @Override public String bindingKey() {
                return binding.get();
            }
        }, null);
    }

    private McpToolGateway published() {
        var service = ImpactPublicationFixture.indexed(root, new GraphSnapshotStore(), GENERATION);
        return gateway(service);
    }

    private static Map<String, Object> request(String format, String policy) {
        return Map.of("artifactIds", List.of(A, B), "maxResults", 2, "maxDepth", 3,
                "responseFormat", format, "deliveryPolicy", policy);
    }

    private static String mint(McpToolGateway gateway, String format) throws Exception {
        JsonNode envelope = ServedReplyFixture.call(gateway, "impact", request(format, "defer")).wire();
        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(envelope.path("resultHandle").asText()).isNotBlank();
        return envelope.path("resultHandle").asText();
    }

    private static JsonNode read(McpToolGateway gateway, String token, String delivery) throws Exception {
        return ServedReplyFixture.call(gateway, READ, Map.of("resultHandle", token, "delivery", delivery)).wire();
    }

    private static CacheEntry entry(McpToolGateway gateway, String token) {
        return gateway.maddContext().cache().peek(token).orElseThrow();
    }

    private static void stale(McpToolGateway gateway, String handle) throws Exception {
        long expiry = entry(gateway, handle).expiryMillis();
        var result = read(gateway, handle, "full");
        assertThat(result.path("status").asText()).isEqualTo("stale");
        assertThat(result.has("impacted")).isFalse();
        assertThat(result.has("rendered")).isFalse();
        assertThat(result.has("continuation")).isFalse();
        assertThat(entry(gateway, handle).expiryMillis()).isEqualTo(expiry);
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "plain", "markdown"})
    void rebindingJustBeforeMintCannotRelabelAnyFormat(String format) throws Exception {
        var gateway = published();
        var direct = ServedReplyFixture.call(gateway, "impact", request(format, "direct")).wire();
        gateway.installAfterCallHook(() -> {
            gateway.installAfterCallHook(null);
            binding.set(root.resolve("different").toString());
        });
        String handle = mint(gateway, format);
        assertThat(entry(gateway, handle).bindingKey()).isEqualTo(root.toString());
        stale(gateway, handle);
        binding.set(root.toString());
        assertThat(read(gateway, handle, "full")).isEqualTo(direct);
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "plain", "markdown"})
    void sameGenerationReplacedBetweenDispatchAndInsertionIsStaleImmediately(String format) throws Exception {
        var gateway = published();
        String epoch = GenerationPublication.inspect(root).servingEpoch();
        gateway.installAfterCallHook(() -> {
            gateway.installAfterCallHook(null);
            ImpactPublicationFixture.publish(root, GENERATION);
        });
        String old = mint(gateway, format);
        assertThat(GenerationPublication.inspect(root).servingEpoch()).isNotEqualTo(epoch);
        assertThat(entry(gateway, old).artifactGenerationId()).isEqualTo(GENERATION);
        assertThat(entry(gateway, old).graphGenerationId()).isEqualTo(GENERATION);
        stale(gateway, old);
        String fresh = mint(gateway, format);
        assertThat(fresh).isNotEqualTo(old);
        var now = ServedReplyFixture.call(gateway, "impact", request(format, "direct")).wire();
        assertThat(read(gateway, fresh, "full")).isEqualTo(now);
    }

    @Test void normalReplayAndTtlRenewalPreserveTheOriginalIdentity() throws Exception {
        var gateway = published();
        String token = mint(gateway, "json");
        var first = read(gateway, token, "standard");
        assertThat(first.path("cursorFingerprint").asText()).matches("[0-9a-f]{64}");
        assertThat(read(gateway, token, "full")).isEqualTo(first);
        var args = new java.util.LinkedHashMap<>(request("json", "direct"));
        args.put("cursor", first.at("/continuation/cursor").asText());
        var second = ServedReplyFixture.call(gateway, "impact", args).restored();
        assertThat(second.at("/impacted/0/id").asText()).isEqualTo(C2);
        assertThat(second.at("/impacted/1/id").asText()).isEqualTo(Z);
        assertThat(second.get("cursorFingerprint")).isEqualTo(first.get("cursorFingerprint"));
        ImpactPublicationFixture.publish(root, GENERATION);
        stale(gateway, token);
        var restart = ServedReplyFixture.call(gateway, "impact", args).restored();
        assertThat(restart.path("diagnostics").toString()).contains("impact.cursor_origin_mismatch");
        assertThat(restart.at("/impacted/0/id").asText()).isEqualTo(T);
        assertThat(restart.get("cursorFingerprint")).isNotEqualTo(first.get("cursorFingerprint"));
    }

    @Test void aFirstPublicationInvalidatesAReceiptFreeHandle() throws Exception {
        var lucene = new LuceneArtifactSearch();
        var service = indexed(root, List.of(), List.of(), lucene, new GraphSnapshotStore(), GENERATION);
        lucene.save(IndexingCoordinator.workspacePath(root));
        assertThat(GenerationPublication.hasReceipt(root)).isFalse();
        var gateway = gateway(service);
        String handle = mint(gateway, "json");
        assertThat(read(gateway, handle, "full").path("impacted").size()).isEqualTo(2);
        ImpactPublicationFixture.publish(root, GENERATION);
        stale(gateway, handle);
    }

    @Test void aRefusalCannotAcquireIdentityFromWhateverIndexIsActiveLater() throws Exception {
        var gateway = published();
        var refusal = ServedReplyFixture.call(gateway, "impact",
                Map.of("artifactIds", List.of(), "deliveryPolicy", "defer")).wire();
        assertThat(refusal.path("diagnostics").toString()).contains("impact.no_origins");
        assertThat(refusal.has("resultHandle")).isFalse();
        assertThat(refusal.has("cursorFingerprint")).isFalse();
        assertThat(refusal.has("continuation")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"interrupted", "differentOwner", "bindingChanged", "epochAfterRenewal"})
    void failedValidationCannotExtendTtlEvenWhenGenerationSuppliersLag(String fault) throws Exception {
        var gateway = published();
        var handle = mint(gateway, "json");
        CacheEntry original = entry(gateway, handle);
        var config = new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, true);
        var clock = new AtomicLong(original.createdAtMillis());
        var cache = new McpResultCache(config, clock::get);
        cache.put(original);
        var calls = new AtomicInteger();
        var context = new MaddContext(cache, config, () -> GENERATION, () -> GENERATION,
                () -> calls.incrementAndGet() == 1 ? root.toString() : binding.get());
        var tool = new ReadCachedResultTool(context, gateway.truncator());
        var input = Map.<String, Object>of("resultHandle", handle, "delivery", "full");
        clock.addAndGet(1_000);
        switch (fault) {
            case "interrupted" -> ImpactPublicationFixture.interrupt(root, GENERATION);
            case "differentOwner" -> ImpactPublicationFixture.indexed(root, new GraphSnapshotStore(), "other");
            case "bindingChanged" -> binding.set("other");
            case "epochAfterRenewal" -> {
                var served = (Map<?, ?>) tool.handle(input);
                assertThat(served.containsKey("impacted")).isTrue();
                assertThat(cache.peek(handle).orElseThrow().expiryMillis()).isGreaterThan(original.expiryMillis());
                ImpactPublicationFixture.publish(root, GENERATION);
            }
            default -> throw new AssertionError(fault);
        }
        long expires = cache.peek(handle).orElseThrow().expiryMillis();
        clock.addAndGet(1_000);
        var result = (Map<?, ?>) tool.handle(input);
        assertThat(result.get("status")).isEqualTo("stale");
        assertThat(result.containsKey("impacted")).isFalse();
        assertThat(cache.peek(handle).orElseThrow().expiryMillis()).isEqualTo(expires);
    }
}
