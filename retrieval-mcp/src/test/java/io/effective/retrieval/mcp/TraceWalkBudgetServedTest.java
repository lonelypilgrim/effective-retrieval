package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 524 — served through the real gateway on 523's BOUNDARY fixture.
 *
 * <ul>
 *   <li>US1/FR-001: the resolved route's handler {@code OwnerController#find} calls 24 {@code OwnerSteps} helpers
 *       and {@code OwnerMapper#findById}; read to its last page, the trace lists all 25 calls (before 524: the
 *       first 20 accepted links).</li>
 *   <li>US2/FR-004..FR-006: at a {@code maxResponseSize} budget every page's served text fits the budget, unless
 *       its single row alone does not, and then it carries the WARN; the cursor chain yields the default row
 *       sequence; {@code responseFormat} markdown and plain serve the same rows as JSON on the same page.</li>
 * </ul>
 */
class TraceWalkBudgetServedTest {

    private static final String TOOL = "trace_boundary_flow";
    private static ServedReplyBoundaryFixture fixture;

    @BeforeAll
    static void open() throws Exception {
        fixture = new ServedReplyBoundaryFixture(Files.createTempDirectory("served-reply-524-budget"));
    }

    @AfterAll
    static void close() throws Exception {
        fixture.close();
    }

    private record Page(ServedReplyFixture.Reply reply, List<String> rows, int bytes, List<String> codes) {
    }

    private static Map<String, Object> forward() {
        return Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET");
    }

    private static Map<String, Object> reverse() {
        return Map.of("tableName", ServedReplyBoundaryFixture.TABLE);
    }

    private static List<Page> readAll(Map<String, Object> request, Integer budget) throws Exception {
        List<Page> pages = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> args = new LinkedHashMap<>(request);
            if (budget != null) {
                args.put("maxResponseSize", budget);
            }
            if (cursor != null) {
                args.put("cursor", cursor);
            }
            ServedReplyFixture.Reply reply = ServedReplyFixture.call(fixture.gateway, TOOL, args);
            pages.add(new Page(reply, rows(reply.restored()), reply.raw().getBytes(StandardCharsets.UTF_8).length,
                    codes(reply.restored())));
            cursor = reply.restored().path("continuation").path("cursor").asText(null);
        } while (cursor != null && pages.size() < 60);
        return pages;
    }

    private static List<String> rows(JsonNode reply) {
        List<String> rows = new ArrayList<>();
        reply.path("candidates").forEach(c -> rows.add("CAND:" + c.path("artifactId").asText()));
        reply.path("downstreamCalls").forEach(h -> rows.add("DOWN:" + h.path("artifactId").asText()));
        reply.path("tables").forEach(h -> rows.add("TAB:" + h.path("artifactId").asText()));
        reply.path("statementReadersWriters").forEach(r -> rows.add("STMT:"
                + r.path("statement").path("artifactId").asText()));
        reply.path("entityRepositoryMappers").forEach(r -> rows.add("ENT:"
                + r.path("entity").path("artifactId").asText()));
        reply.path("tests").forEach(h -> rows.add("TEST:" + h.path("artifactId").asText()));
        return rows;
    }

    private static List<String> codes(JsonNode reply) {
        List<String> codes = new ArrayList<>();
        reply.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        return codes;
    }

    private static List<String> concat(List<Page> pages) {
        List<String> all = new ArrayList<>();
        pages.forEach(p -> all.addAll(p.rows()));
        return all;
    }

    private static List<String> downstream(List<Page> pages) {
        return concat(pages).stream().filter(r -> r.startsWith("DOWN:")).map(r -> r.substring(5)).toList();
    }

    private static List<String> expectedDownstream() {
        List<String> ids = new ArrayList<>();
        // Hop distance 1 for all 25, so the order is by id: the mapper's package sorts before the controller's.
        ids.add("java.method:example.persistence.OwnerMapper#findById(long)");
        for (int i = 1; i <= ServedReplyBoundaryFixture.STEPS; i++) {
            ids.add(String.format("java.method:example.web.OwnerSteps#step%02d()", i));
        }
        return ids;
    }

    @Test
    void theResolvedRouteListsEveryCallItsHandlerMakes() throws Exception {
        List<Page> pages = readAll(forward(), null);

        assertThat(downstream(pages)).containsExactlyElementsOf(expectedDownstream());
        int total = pages.get(0).reply().restored().path("pageInfo").path("total").asInt();
        assertThat(total).isEqualTo(concat(pages).size());
        assertThat(pages).allSatisfy(p -> assertThat(p.reply().restored().path("pageInfo").path("total").asInt())
                .isEqualTo(total));
    }

    private static void assertBudgetHonoured(List<Page> pages, int budget, String warnCode) {
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.get(i);
            boolean warned = page.codes().contains(warnCode);
            if (page.bytes() > budget) {
                assertThat(page.rows()).as("page %d over %d bytes", i, budget).hasSize(1);
                assertThat(warned).as("page %d over budget carries %s", i, warnCode).isTrue();
            } else {
                assertThat(warned).as("page %d within budget carries no %s", i, warnCode).isFalse();
            }
        }
        JsonNode last = pages.get(pages.size() - 1).reply().restored();
        assertThat(last.path("truncated").asBoolean()).isFalse();
        assertThat(last.has("continuation")).isFalse();
    }

    @Test
    void aForwardBudgetBoundsEveryPageAndKeepsTheDefaultSequence() throws Exception {
        List<Page> defaults = readAll(forward(), null);

        for (int budget : new int[] {3_000, 2_500, 1_500, 600, 200}) {
            List<Page> pages = readAll(forward(), budget);

            assertThat(concat(pages)).as("budget %d", budget).containsExactlyElementsOf(concat(defaults));
            assertBudgetHonoured(pages, budget, "entrypoint.page_budget_exceeded");
        }
    }

    @Test
    void aBudgetBelowOneRowServesOneRowPagesEachWarnedAtItsGlobalOffset() throws Exception {
        List<Page> pages = readAll(forward(), 200);

        assertThat(pages).allSatisfy(p -> assertThat(p.rows()).hasSize(1));
        for (int i = 0; i < pages.size(); i++) {
            JsonNode warn = null;
            for (JsonNode d : pages.get(i).reply().restored().path("diagnostics")) {
                if (d.path("code").asText().equals("entrypoint.page_budget_exceeded")) {
                    warn = d;
                }
            }
            assertThat(warn).as("page %d", i).isNotNull();
            assertThat(warn.path("severity").asText()).isEqualTo("WARN");
            assertThat(warn.path("details").path("maxResponseSize").asInt()).isEqualTo(200);
            assertThat(warn.path("details").path("offset").asInt()).isEqualTo(i);
        }
    }

    @Test
    void aReverseBudgetBoundsEveryPageAndKeepsTheDefaultSequence() throws Exception {
        List<Page> defaults = readAll(reverse(), null);

        for (int budget : new int[] {1_500, 600, 200}) {
            List<Page> pages = readAll(reverse(), budget);

            assertThat(concat(pages)).as("budget %d", budget).containsExactlyElementsOf(concat(defaults));
            assertBudgetHonoured(pages, budget, "table.page_budget_exceeded");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"markdown", "plain"})
    void aTextFormatServesTheSameRowsOnTheSamePageAsJson(String format) throws Exception {
        Map<String, Object> text = new LinkedHashMap<>(forward());
        text.put("maxResponseSize", 2_500);
        text.put("responseFormat", format);

        List<Page> jsonPages = readAll(forward(), 2_500);
        String served = ServedReplyFixture.callText(fixture.gateway, TOOL, text);

        assertThat(jsonPages.size()).isGreaterThan(1);
        assertThat(jsonPages.get(0).rows()).hasSizeGreaterThan(1);
        for (String row : jsonPages.get(0).rows()) {
            assertThat(served).contains(row.substring(row.indexOf(':') + 1));
        }
        String nextPageFirst = jsonPages.get(1).rows().get(0);
        assertThat(served).doesNotContain(nextPageFirst.substring(nextPageFirst.indexOf(':') + 1));
    }
}
