package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T026, research RK-1): the serialized order of the expansion hint's two patch keys is
 * measured, not assumed.
 *
 * <p>{@code RefinementHint}'s canonical constructor runs {@code Map.copyOf}, whose iteration order
 * is reseeded from {@code ImmutableCollections.SALT32L} on every JVM launch. With one key in the
 * patch that never mattered; adding {@code omittedCount} makes it reachable.
 *
 * <p>Two explanations were offered for why this is safe and MEASUREMENT REFUTED BOTH. My own comment
 * said the order was "hash-determined and therefore stable across JVMs" — it is not, that is what the
 * salt does. The final review said {@code MapOrderCanonicalizer} sorts these maps by key, which would
 * make it deterministic — but the emitted order is {@code querySearched} then {@code omittedCount},
 * which is not sorted, so that does not apply on this path either.
 *
 * <p>So the honest position is: <strong>cross-JVM key order here is not guaranteed by anything.</strong>
 * What makes that harmless is that nothing depends on it — no byte-identity oracle ever compares a
 * CLIPPED patch across runs, because every identity pole is unclipped and carries a single key. That
 * is not an assumption; it is asserted below, so that adding a clipped pole to the identity set goes
 * red here and says why rather than flaking in a distant baseline months later.
 */
class EnvelopeHintKeyOrderTest {

    @TempDir
    Path projectRoot;

    @Test
    void theClippedPatchSerializesItsTwoKeysInAStableOrder() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(4000);

        String first = patchJson(service, query);
        assertThat(first)
                .as("this query must actually be clipped, or there is only one key and nothing to pin")
                .contains("omittedCount");

        // Stable WITHIN a run, which is all the salt allows anyone to claim.
        for (int i = 0; i < 5; i++) {
            assertThat(patchJson(service, query)).isEqualTo(first);
        }
    }

    @Test
    void noByteIdentityBaselineDependsOnTheOrderOfATwoKeyPatch() {
        // The load-bearing assertion, and the reason the paragraph above can stop worrying. Every
        // captured identity pole must carry an UNCLIPPED patch -- one key, no order to depend on.
        // If someone adds a clipped query to the identity set, its bytes would become sensitive to a
        // per-JVM reseed and the baseline would flake for a reason nobody would connect to this.
        Path dir = Path.of("retrieval-tests", "src", "test", "resources", "386", "baseline");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("src", "test", "resources", "386", "baseline");
        }
        assertThat(dir).as("the captured baselines must be findable").isDirectory();

        try (var files = Files.list(dir)) {
            List<String> clipped = files
                    .filter(f -> f.toString().endsWith(".json"))
                    .filter(f -> {
                        try {
                            // PARSED, not string-matched. `pageInfo` carries an `omittedCount` of its
                            // own, so a substring search reported every baseline as clipped -- a
                            // guard that fires on everything is no better than one that never fires.
                            JsonNode hint = expansionHintOf(MAPPER.readTree(Files.readString(f)));
                            JsonNode patch = hint == null ? null : hint.get("suggestedPatch");
                            return patch != null && patch.has("omittedCount");
                        } catch (IOException ex) {
                            throw new IllegalStateException(ex);
                        }
                    })
                    .map(f -> f.getFileName().toString())
                    .toList();
            assertThat(clipped)
                    .as("no identity baseline may contain a clipped patch; its key order is not "
                            + "stable across JVM launches and nothing else relies on it")
                    .isEmpty();
        } catch (IOException ex) {
            throw new IllegalStateException("could not scan the captured baselines", ex);
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static JsonNode expansionHintOf(JsonNode payload) {
        JsonNode hints = payload.get("refinementHints");
        if (hints == null || !hints.isArray()) {
            return null;
        }
        for (JsonNode hint : hints) {
            JsonNode reason = hint.get("reason");
            if (reason != null && "search.query_expanded".equals(reason.asText())) {
                return hint;
            }
        }
        return null;
    }

    private static String patchJson(RetrievalService service, String query) {
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service, query, "verbatim");
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).isNotNull();
        return ResponseJson.toJson(hint.get("suggestedPatch"));
    }
}
