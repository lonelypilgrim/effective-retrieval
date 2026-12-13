package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RefinementHint;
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
 * Feature 507 (gap G6; SC-001, FR-001..FR-007, TQ-001/TQ-002): {@code noExactMatch} through the REAL
 * {@code search_artifacts} and {@code resolve_symbol} registrations over the synthetic fixture.
 *
 * <p>Negatives cover a class, a method, a bean id, a table (with and without {@code kindFilter}), an action
 * path, a typo and a multi-token query. Positives are the names the corpus holds. The silences are the spec's
 * edge cases. Row equality against control-off lives in {@link HonestNegativeMergeBaseBytesTest}, which
 * compares with bytes the merge base served.
 */
class HonestNegativeServedTest {

    private static final String KEY = "noExactMatch";
    private static final String HINT = "search.no_exact_match";

    @TempDir
    Path projectRoot;

    private static JsonNode search(MaddSeamTestSupport seam, String query, Map<String, Object> extra)
            throws Exception {
        return seam.call("search_artifacts", HonestNegativeFixture.search(query, extra));
    }

    private static JsonNode resolve(MaddSeamTestSupport seam, String name, Map<String, Object> extra)
            throws Exception {
        return seam.call("resolve_symbol", HonestNegativeFixture.resolve(name, extra));
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            keys.add(it.next());
        }
        return keys;
    }

    private static List<JsonNode> hints(JsonNode response) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode hint : response.path("refinementHints")) {
            if (HINT.equals(hint.path("reason").asText())) {
                out.add(hint);
            }
        }
        return out;
    }

    private static void assertSearchNegative(JsonNode response, String query, boolean expectHint) {
        assertSearchNegative(response, query, expectHint, true);
    }

    private static void assertSearchNegative(JsonNode response, String query, boolean expectHint,
            boolean expectRows) {
        assertThat(response.path(KEY).isBoolean() && response.path(KEY).booleanValue())
                .as("%s: noExactMatch is the boolean true", query).isTrue();
        List<String> keys = keys(response);
        assertThat(keys.indexOf(KEY)).as("%s: the key sits right after queryGrounding (FR-002)", query)
                .isEqualTo(keys.indexOf("queryGrounding") + 1).isPositive();
        // Rows are read after *Defaults restoration: a hoisted matchPhase would otherwise read as missing and
        // pass this check vacuously.
        JsonNode restored = OutputClosureReplyTest.restore(response);
        List<JsonNode> rows = new ArrayList<>();
        restored.path("data").forEach(rows::add);
        // The grouped shape carries rows under files[].artifacts; read them too, or the check is vacuous there.
        for (JsonNode file : restored.path("files")) {
            file.path("artifacts").forEach(rows::add);
        }
        if (expectRows) {
            assertThat(rows).as("%s: the negative page still serves its rows", query).isNotEmpty();
        }
        for (JsonNode row : rows) {
            assertThat(row.path("matchPhase").asText()).as("%s: every row carries a phase", query).isNotBlank();
            assertThat(row.path("matchPhase").asText()).as("%s: no identity row on a negative page", query)
                    .isNotIn("EXACT", "PROBE");
        }
        List<JsonNode> hints = hints(response);
        if (!expectHint) {
            assertThat(hints).as("%s: a multi-token query gets no resolve pointer", query).isEmpty();
            return;
        }
        assertThat(hints).as("%s: exactly one resolve pointer", query).hasSize(1);
        JsonNode patch = hints.getFirst().path("suggestedPatch");
        assertThat(keys(patch)).as("%s: the patch keys, in order", query).containsExactly("tool", "name");
        assertThat(patch.path("tool").asText()).isEqualTo("resolve_symbol");
        assertThat(patch.path("name").asText()).isEqualTo(query.strip());
        assertThat(hints.getFirst().path("expectedEffect").asText()).contains("nearMisses");
        JsonNode all = response.path("refinementHints");
        assertThat(all.get(all.size() - 1).path("reason").asText())
                .as("%s: the pointer is appended after every merge-base hint", query).isEqualTo(HINT);
    }

    private static void assertSilent(JsonNode response, String what) {
        assertThat(response.has(KEY)).as("%s: no noExactMatch key (absent, not false or null)", what).isFalse();
        assertThat(hints(response)).as("%s: no resolve pointer without the marker", what).isEmpty();
    }

    @Test
    void everyNonexistentNameCarriesTheMarkerOnSearch() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        for (String query : List.of("orderExportV2Action", "cancelOrderV2", "acmeOrderServiceV2", "ACME_ORDERS_V2",
                "/acme/order/exportV2", "SubmitOrderActoin")) {
            JsonNode response = search(seam, query, Map.of());
            assertThat(response.has("queryGrounding")).as("%s: 369's signal fired", query).isTrue();
            assertSearchNegative(response, query, true);
        }
        // The brief's second repro: a table that does not exist, under a table kind filter.
        assertSearchNegative(search(seam, "ACME_ORDERS_V2", Map.of("kindFilter", "db.table")), "ACME_ORDERS_V2", true);
        // Leading and trailing whitespace is trimmed off the pointer's name.
        assertSearchNegative(search(seam, "  orderExportV2Action ", Map.of()), "orderExportV2Action", true);
        // A query with whitespace inside it gets the marker but no pointer: resolve takes one symbol name.
        assertSearchNegative(search(seam, "orderExportV2Action ledgerV9q", Map.of()), "multi-token", false);
    }

    @Test
    void theGroupedShapeCarriesTheMarkerTooAndTheBriefsLeadingRowIsStillServed() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        JsonNode flat = search(seam, "orderExportV2Action", Map.of());
        // Nothing is emptied or split (spec Background): the merge-base leading near miss still leads.
        assertThat(flat.path("data").get(0).path("id").asText())
                .isEqualTo(HonestNegativeMergeBaseBytesTest.capturedJson("neg-class").path("data").get(0).path("id").asText())
                .isEqualTo("struts.action:/acme/order/submit");
        assertThat(flat.path("data").get(0).path("matchPhase").asText()).isEqualTo("BM25");
        assertSearchNegative(search(seam, "orderExportV2Action", Map.of("groupBy", "file")), "orderExportV2Action", true);
    }

    @Test
    void theTypoPointerLeadsToItsNearMissOnResolve() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        JsonNode patch = hints(search(seam, "SubmitOrderActoin", Map.of())).getFirst().path("suggestedPatch");

        JsonNode none = resolve(seam, patch.path("name").asText(), Map.of());

        assertThat(none.path(KEY).booleanValue()).isTrue();
        JsonNode first = none.path("nearMisses").get(0);
        assertThat(first.path("name").asText()).isEqualTo("SubmitOrderAction");
        assertThat(first.path("distance").asInt()).isEqualTo(1);
    }

    @Test
    void everyNonexistentNameCarriesTheMarkerOnResolve() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        for (Map.Entry<String, Map<String, Object>> e : HonestNegativeFixture.resolvePanel().entrySet()) {
            if (!e.getKey().startsWith("neg-")) {
                continue;
            }
            JsonNode response = seam.call("resolve_symbol", e.getValue());
            assertThat(response.path(KEY).isBoolean() && response.path(KEY).booleanValue())
                    .as("%s: noExactMatch on the NONE reply", e.getKey()).isTrue();
            assertThat(keys(response).getFirst()).as("%s: noExactMatch is the first key (FR-003)", e.getKey())
                    .isEqualTo(KEY);
            assertThat(response.has("unique") || response.has("candidates")).as(e.getKey()).isFalse();
            assertThat(response.path("diagnostics").toString()).as(e.getKey()).contains("resolve.no_match");
        }
    }

    @Test
    void namesThatExistGetNoMarkerAndLeadOnBothTools() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        Map<String, String> expected = Map.of(
                "SubmitOrderAction", "java.class:com.acme.order.SubmitOrderAction",
                "ACME_ORDERS", "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDERS",
                "acmeOrderService", "spring.bean:acmeOrderService");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            JsonNode found = search(seam, e.getKey(), Map.of());
            assertSilent(found, "search " + e.getKey());
            assertThat(found.path("data").get(0).path("id").asText()).as(e.getKey()).isEqualTo(e.getValue());
            JsonNode resolved = resolve(seam, e.getKey(), Map.of());
            assertSilent(resolved, "resolve " + e.getKey());
            assertThat(resolved.path("unique").path("artifactId").asText()).as(e.getKey()).isEqualTo(e.getValue());
        }
        JsonNode method = resolve(seam, "SubmitOrderAction#execute", Map.of());
        assertSilent(method, "resolve a method");
        assertThat(method.path("unique").path("artifactId").asText())
                .isEqualTo("java.method:com.acme.order.SubmitOrderAction#execute()");
    }

    @Test
    void theSpecsEdgeCasesAreSilent() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        // The subject token exists, so 369's existential predicate is silent.
        assertSilent(search(seam, "SubmitOrderAction cancel", Map.of()), "existing subject");
        // The name exists under another kind: one-directional, so absent means "not established".
        JsonNode otherKind = search(seam, "ACME_ORDERS", Map.of("kindFilter", "java.class"));
        assertSilent(otherKind, "existing name, other kind filter");
        // A blank query has no distinctive tokens.
        assertSilent(search(seam, "", Map.of()), "blank");
        // A refused query computes no grounding.
        JsonNode refused = search(seam, "orderExportV2Action ".repeat(QueryGuardBounds.CEILING / 10), Map.of());
        assertThat(refused.path("diagnostics").toString()).contains("query_ceiling");
        assertSilent(refused, "query-ceiling refusal");
        // Several exact matches are a collision, not an absence.
        JsonNode collision = resolve(seam, "OrderStatus", Map.of());
        assertThat(collision.path("candidates").size()).isEqualTo(2);
        assertSilent(collision, "CANDIDATES");
    }

    @Test
    void anUnboundIndexClaimsNoAbsenceOnEitherTool() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.unboundSeam(projectRoot);

        assertSilent(search(seam, "orderExportV2Action", Map.of()), "unbound search");
        JsonNode unbound = resolve(seam, "orderExportV2Action", Map.of());
        assertThat(unbound.path("diagnostics").toString()).contains("resolve.index_unavailable");
        assertSilent(unbound, "unbound resolve");
        // FR-004 (UNAVAILABLE branch): the served unbound reply validates, where at the merge base it matched
        // no branch (the old NONE branch required the stripped `none`).
        assertThat(SchemaValidator.validate(ServedSchemas.served().outputSchema("resolve_symbol"),
                OutputClosureReplyTest.restore(unbound))).as("unbound reply against the served schema").isEmpty();
    }

    @Test
    void aWhitespaceFreeNegativeOverThePatchBoundKeepsTheMarkerAndDropsThePointer() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        // 4,097 UTF-8 bytes, one token, below the query ceiling: a pointer would trip RefinementHint's guard.
        String token = "orderExportV2Action" + "q".repeat(RefinementHint.MAX_PATCH_STRING_BYTES + 1 - 19);
        assertThat(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(RefinementHint.MAX_PATCH_STRING_BYTES + 1);

        JsonNode response = search(seam, token, Map.of("queryMode", "verbatim"));

        // A 4 KB token matches nothing in the corpus: the page is legitimately empty, and still marked.
        assertSearchNegative(response, "over-bound token", false, false);
        // At exactly the bound the pointer is still emitted.
        String atBound = token.substring(1);
        assertSearchNegative(search(seam, atBound, Map.of("queryMode", "verbatim")), atBound, true, false);
    }

    @Test
    void theMarkerIsOnEveryPageAndSurvivesASmallResponseBudget() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        JsonNode first = search(seam, "orderExportV2Action", Map.of("maxResults", 1));
        assertSearchNegative(first, "orderExportV2Action", true);
        String cursor = first.path("pageInfo").path("cursor").asText();
        assertThat(cursor).as("the first page has a successor").isNotBlank();

        JsonNode second = search(seam, "orderExportV2Action", Map.of("maxResults", 1, "cursor", cursor));

        assertSearchNegative(second, "orderExportV2Action", true);
        assertSearchNegative(search(seam, "orderExportV2Action", Map.of("maxResponseSize", 4096)),
                "orderExportV2Action", true);
    }
}
