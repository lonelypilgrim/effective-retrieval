package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 507 Amendment A1 (spec FR-001b, plan D8, T021): the name arm. On a corpus that names methods after
 * common words, as every real Java index does, 369's token-level grounding is silent on a mistyped class name, so
 * the brief's case is marked only by asking the resolver {@code resolve_symbol} serves. Each silence is a request
 * that DID match an identifier, in one of the forms the arm must not misread.
 */
class HonestNegativeNameArmTest {

    private static final String KEY = HonestNegativeDelta.KEY;
    private static final String HINT = HonestNegativeDelta.HINT;

    @TempDir
    Path projectRoot;

    private static JsonNode search(MaddSeamTestSupport seam, String query, Map<String, Object> extra)
            throws Exception {
        return seam.call("search_artifacts", HonestNegativeFixture.search(query, extra));
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            keys.add(it.next());
        }
        return keys;
    }

    private static List<JsonNode> pointers(JsonNode response) {
        List<JsonNode> out = new ArrayList<>();
        response.path("refinementHints").forEach(h -> {
            if (HINT.equals(h.path("reason").asText())) {
                out.add(h);
            }
        });
        return out;
    }

    /** The arm's mark: no grounding, the key where grounding would stand, the pointer last, the rows served. */
    private static void assertNameArmFired(JsonNode response, String name) {
        assertThat(response.has("queryGrounding")).as("%s: 369 is silent (a constituent is an indexed name)", name)
                .isFalse();
        assertThat(response.path(KEY).isBoolean() && response.path(KEY).booleanValue()).as("%s: marked", name)
                .isTrue();
        List<String> keys = keys(response);
        assertThat(keys.get(keys.indexOf(KEY) - 1)).as("%s: where queryGrounding would stand (FR-002)", name)
                .isEqualTo("tokenizationMode");
        List<JsonNode> pointers = pointers(response);
        assertThat(pointers).as("%s: the arm always emits its pointer", name).hasSize(1);
        assertThat(pointers.getFirst().path("suggestedPatch").path("name").asText()).isEqualTo(name.strip());
        JsonNode all = response.path("refinementHints");
        assertThat(all.get(all.size() - 1).path("reason").asText()).as("%s: pointer last", name).isEqualTo(HINT);
        List<JsonNode> rows = new ArrayList<>();
        OutputClosureReplyTest.restore(response).path("data").forEach(rows::add);
        assertThat(rows).as("%s: nothing is emptied", name).isNotEmpty();
        rows.forEach(row -> assertThat(row.path("matchPhase").asText()).isNotIn("EXACT", "PROBE"));
    }

    private static void assertUnmarked(JsonNode response, String what) {
        assertThat(response.has(KEY)).as("%s: no marker", what).isFalse();
        assertThat(pointers(response)).as("%s: no pointer", what).isEmpty();
    }

    @Test
    void theBriefsMistypedClassNameIsMarkedWhenGroundingCannotBe() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.wordSeam(projectRoot);
        for (String name : List.of("orderExportV2Action", "  orderExportV2Action ", "SubmitOrderActionV9q",
                "OrderRepositoryV9q", "SubmitOrderAction.InnerV9q", "SubmitOrderActoin")) {
            assertNameArmFired(search(seam, name, Map.of()), name);
        }
        // The same name under a kind filter: the resolver is asked with no kind, so the claim is "no artifact of
        // any kind carries this name", never "none of this kind".
        assertNameArmFired(search(seam, "orderExportV2Action", Map.of("kindFilter", "java.class")),
                "orderExportV2Action");
        // Resolve agrees on the same name, by construction.
        JsonNode resolved = seam.call("resolve_symbol", HonestNegativeFixture.resolve("orderExportV2Action", Map.of()));
        assertThat(resolved.path(KEY).booleanValue()).isTrue();
    }

    @Test
    void everyRequestThatMatchedAnIdentifierStaysUnmarked() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.wordSeam(projectRoot);
        Map<String, String> matched = new java.util.LinkedHashMap<>();
        matched.put("a class", "SubmitOrderAction");
        matched.put("a word-named method", "export");
        matched.put("a member form", "SubmitOrderAction#execute");
        matched.put("a qualified name", "com.acme.order.SubmitOrderAction");
        matched.put("an artifact id", "java.class:com.acme.order.SubmitOrderAction");
        matched.put("an existing struts path", "/acme/order/submit");
        matched.put("a table", "ACME_ORDERS");
        matched.put("a bean", "acmeOrderService");
        matched.put("a colliding simple name", "OrderStatus");
        matched.put("a config key", "acme.order.timeout");
        matched.put("a package", "com.acme.order");
        // A1.1 (final diff gate, Opus): names the resolver parses as some other name. The arm must not read
        // its NONE as an absence of what the caller typed.
        matched.put("a source file name", "SubmitOrderAction.java");
        matched.put("a source path", "src/main/java/com/acme/order/SubmitOrderAction.java");
        matched.put("a source path suffix", "com/acme/order/SubmitOrderAction.java");
        matched.put("a dotted call", "SubmitOrderAction.execute()");
        matched.put("a method reference", "SubmitOrderAction::execute");
        matched.put("a bare call", "execute()");
        // Opus r2: ER stores a nested type as Outer.Inner; the binary spelling names the same type.
        matched.put("a nested type, binary spelling", "SubmitOrderAction$Inner");
        matched.put("a nested type", "com.acme.order.SubmitOrderAction.Inner");
        for (Map.Entry<String, String> e : matched.entrySet()) {
            assertUnmarked(search(seam, e.getValue(), Map.of()), e.getKey());
        }
        // The file guard asks the index, not the page: a filter that leaves none of the file's rows is still silent.
        assertUnmarked(search(seam, "SubmitOrderAction.java", Map.of("kindFilter", "db.table")),
                "a source file name under a kind filter that excludes its artifacts");
        // The identity guard reads the result before the caller's phase and confidence filters remove rows.
        for (Map<String, Object> filter : List.<Map<String, Object>>of(
                Map.of("phaseFilter", List.of("EXACT", "PROBE")), Map.of("minConfidence", "EXACT"))) {
            for (String name : List.of("com.acme.order", "acme.order.timeout")) {
                assertUnmarked(search(seam, name, filter), name + " under " + filter);
            }
        }
        // A table under a kind filter that excludes it: the name exists, so the arm (kind-blind) stays silent.
        assertUnmarked(search(seam, "ACME_ORDERS", Map.of("kindFilter", "java.class")), "a kind-filtered table");
    }

    @Test
    void theArmTakesOneNameOnlyAndNeedsABoundIndex() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.wordSeam(projectRoot);
        // Two tokens: resolve takes one symbol name, and 369 is silent here too, so nothing marks it.
        assertUnmarked(search(seam, "orderExportV2Action export", Map.of()), "multi-token");
        assertUnmarked(search(seam, "", Map.of()), "blank");
        MaddSeamTestSupport unbound = HonestNegativeFixture.unboundSeam(
                java.nio.file.Files.createDirectories(projectRoot.resolve("unbound")));
        assertUnmarked(search(unbound, "orderExportV2Action", Map.of()), "unbound");
    }

    @Test
    void theMarkerIsOnEveryPageAndTheReplyValidates() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.wordSeam(projectRoot);
        JsonNode first = search(seam, "orderExportV2Action", Map.of("maxResults", 1));
        assertNameArmFired(first, "orderExportV2Action");
        String cursor = first.path("pageInfo").path("cursor").asText();
        assertThat(cursor).as("the first page has a successor").isNotBlank();
        JsonNode second = search(seam, "orderExportV2Action", Map.of("maxResults", 1, "cursor", cursor));
        assertNameArmFired(second, "orderExportV2Action");
        assertNameArmFired(search(seam, "orderExportV2Action", Map.of("maxResponseSize", 4096)), "orderExportV2Action");
        assertThat(SchemaValidator.validate(ServedSchemas.served().outputSchema("search_artifacts"),
                OutputClosureReplyTest.restore(first))).as("served search schema").isEmpty();
        // The shared strip treats an arm-fired page as a well-formed 507 delta.
        assertThat(HonestNegativeDelta.strip(first.toString())).doesNotContain(KEY).doesNotContain(HINT);
    }
}
