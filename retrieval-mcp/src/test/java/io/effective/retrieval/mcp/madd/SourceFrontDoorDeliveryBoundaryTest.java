package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.source.QueryShapeFrontDoor;
import io.effective.retrieval.core.runtime.source.SourceHit;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import io.effective.retrieval.mcp.McpResponseTruncator;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 397 contract C18 (FR-004a, spec Finding 9) — the residual this feature publishes rather
 * than closes.
 *
 * <p>{@code search_source} is a MADD tool. Its effective direct-delivery threshold is
 * {@code min(262144 / 2, 32768) = 32768} bytes, and a payload above it is not served: the caller
 * gets a {@code resultHandle} and must call {@code read_cached_result}. The hint is a constant 500
 * bytes, so a page whose serialized size lands in the 500-byte band below the threshold is flipped
 * from direct delivery to a handle <b>by the advisory alone</b>.
 *
 * <p><b>This test asserts the flip.</b> Asserting "delivery is unchanged" would assert away a
 * residual the spec has measured (1 page in 600 real pages across two corpora) and would force the
 * second delivery mechanism FR-004a forbids. A MADD-aware shed belongs to the machinery features 387
 * and 394 own, not to an advisory.
 */
class SourceFrontDoorDeliveryBoundaryTest {

    private static final PluginToolDescriptor SEARCH_SOURCE = new SearchSourceTool().descriptor();

    private static MaddDeliveryDecision decision() {
        MaddConfig config = MaddConfig.defaults();
        MaddContext context = new MaddContext(new McpResultCache(config), config,
                () -> "generation-a", () -> "generation-a", () -> "binding");
        return new MaddDeliveryDecision(context, new McpResponseTruncator());
    }

    /**
     * The SHIPPED advisory, taken from the production class through its public entry point rather
     * than restated here. A copy would let `HINT` drift while the 501-byte and delivery-flip oracles
     * below went on passing against yesterday's bytes — which is exactly the failure this test
     * exists to prevent one level up.
     */
    private static Diagnostic hint() {
        return QueryShapeFrontDoor.hintFor(new SourceSearchRequest("PatientService")).getFirst();
    }

    /**
     * The padding that makes a page carrying NO diagnostics serialize to exactly {@code targetBytes}.
     * Returned as the hit, so the SAME page can then be built with and without the hint and the
     * difference is the hint alone.
     */
    private static SourceHit hitSizedTo(int targetBytes) {
        int padding = targetBytes;
        for (int attempt = 0; attempt < 64; attempt++) {
            SourceHit hit = new SourceHit("src/Padded.java", 1, 1, "x".repeat(Math.max(1, padding)));
            int actual = ResponseJson.toJson(payloadOf(hit, List.of()))
                    .getBytes(StandardCharsets.UTF_8).length;
            if (actual == targetBytes) {
                return hit;
            }
            padding += targetBytes - actual;
        }
        throw new IllegalStateException("could not size the page to " + targetBytes + " bytes");
    }

    private static Map<String, Object> payloadOf(SourceHit hit, List<Diagnostic> diagnostics) {
        return SearchSourceTool.toPayload(new SourceSearchResult(
                List.of(hit), 1, 1, false, List.of(hit.handle()), diagnostics));
    }

    private static int bytesOf(Map<String, Object> payload) {
        return ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    @DisplayName("the effective threshold for search_source is 32768 bytes")
    void theThresholdIsWhatTheSpecSays() {
        assertThat(SEARCH_SOURCE.maxResponseSize())
                .isEqualTo(SourceSearchRequest.MAX_RESPONSE_SIZE_CEILING);
        assertThat(MaddConfig.defaults().directThresholdBytes(SEARCH_SOURCE.maxResponseSize()))
                .isEqualTo(32768);
    }

    @Test
    @DisplayName("the hint costs a constant 500 bytes on a page, whatever that page holds")
    void theHintsCostOnAServedPageIsTheSameConstant() {
        for (int target : new int[] {2000, 20000, 32700}) {
            SourceHit hit = hitSizedTo(target);

            int without = bytesOf(payloadOf(hit, List.of()));
            int with = bytesOf(payloadOf(hit, List.of(hint())));

            assertThat(without).as("the control page sizes to its target").isEqualTo(target);
            // 501, not 500: the diagnostic object serializes to 500 bytes INCLUDING its
            // "diagnostics":[...] wrapper, and appearing on a page that previously had no such key
            // -- Rule 1 strips an empty array -- costs one more byte for the separating comma.
            assertThat(with - without).as("the hint's cost on a %d-byte page", target).isEqualTo(501);
        }
    }

    @Test
    @DisplayName("C18: one page, served inline without the hint and DEFERRED with it")
    void theHintAloneFlipsTheDeliveryDecision() {
        // 32,700 bytes: inside the threshold, and inside the hint's own 500-byte band below it.
        SourceHit hit = hitSizedTo(32700);
        Map<String, Object> withoutHint = payloadOf(hit, List.of());
        Map<String, Object> withHint = payloadOf(hit, List.of(hint()));

        assertThat(bytesOf(withoutHint)).isEqualTo(32700).isLessThanOrEqualTo(32768);
        assertThat(bytesOf(withHint)).isEqualTo(33201).isGreaterThan(32768);

        Map<String, Object> served =
                asMap(decision().deliver("search_source", withoutHint, SEARCH_SOURCE, DeliveryPolicy.AUTO));
        Map<String, Object> deferred =
                asMap(decision().deliver("search_source", withHint, SEARCH_SOURCE, DeliveryPolicy.AUTO));

        assertThat(served).containsKey("hits").doesNotContainKey("resultHandle");
        assertThat(deferred).containsEntry("status", "deferred").containsKey("resultHandle")
                .doesNotContainKey("hits");
    }

    @Test
    @DisplayName("a page comfortably under the threshold is unaffected by the hint")
    void theOverwhelmingMajorityOfPagesAreUnaffected() {
        // The residual is 1 real page in 600 (spec Finding 9). This is what the other 599 do.
        SourceHit hit = hitSizedTo(20000);

        Map<String, Object> served =
                asMap(decision().deliver("search_source", payloadOf(hit, List.of(hint())),
                        SEARCH_SOURCE, DeliveryPolicy.AUTO));

        assertThat(served).containsKey("hits").doesNotContainKey("resultHandle");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object delivered) {
        return (Map<String, Object>) delivered;
    }
}
