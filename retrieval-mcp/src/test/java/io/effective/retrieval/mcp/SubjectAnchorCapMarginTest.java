package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 483 (T015, plan D6): the N1 margin {@code M} in {@code rules483.json} bounds what an
 * {@code anchor_cap_exceeded} decline adds to a served envelope. The same request is served through the real
 * registration and {@code tools/call} seam twice, with {@code subjectAnchor} absent (control-off) and with it on,
 * where four named types in four files exceed the cap of 3; the query carries enough terms that the hint's
 * bounded query reference is at its maximum (the term budget is full and terms are omitted).
 *
 * <p>The rows must be identical, and the envelope byte difference must be positive and at most {@code M}. A
 * difference above {@code M} means the analytic derivation missed a field, so N1 would treat near-budget pairs
 * as exact when a served cap-1 arm might have truncated them.
 */
class SubjectAnchorCapMarginTest {

    private static final List<String> TYPES = List.of("Alpha", "Beta", "Gamma", "Delta");

    @TempDir
    Path projectRoot;

    @Test
    void anAnchorCapExceededDeclineAddsAtMostTheMarginToTheEnvelope() throws Exception {
        List<Artifact> corpus = new ArrayList<>(AnchorServedFixture.fillerMethods(12, "alpha beta gamma delta"));
        TYPES.forEach(name -> corpus.add(AnchorServedFixture.type(name)));
        AnchorServedFixture.Served served = AnchorServedFixture.seam(projectRoot, corpus);
        StringBuilder query = new StringBuilder("lost confirms channel ").append(String.join(" ", TYPES));
        for (int i = 1; i <= 50; i++) {
            query.append(String.format(" qualifier%02d", i));
        }

        // 483 Stage 2: absent is ON now, so the control arm states its false explicitly (as the Bench4BL arm does).
        String off = served.text(AnchorServedFixture.request(query.toString(), false));
        String on = served.text(AnchorServedFixture.request(query.toString(), true));

        JsonNode offPage = McpEntrypointFixture.JSON.readTree(off);
        JsonNode onPage = McpEntrypointFixture.JSON.readTree(on);
        JsonNode patch = anchorPatch(onPage);
        assertThat(patch.path("reason").asText()).as("%s", patch).isEqualTo("anchor_cap_exceeded");
        assertThat(patch.path("anchoredFileCount").asInt()).isEqualTo(TYPES.size());
        assertThat(patch.path("queryTermsOmitted").asInt()).as("the query reference is at its bound").isPositive();
        assertThat(onPage.path("data")).as("a decline serves control-off's rows").isEqualTo(offPage.path("data"));
        assertThat(onPage.path("pageInfo")).isEqualTo(offPage.path("pageInfo"));
        assertThat(offPage.has("truncation") || onPage.has("truncation")).isFalse();

        int difference = on.getBytes(StandardCharsets.UTF_8).length - off.getBytes(StandardCharsets.UTF_8).length;
        int margin;
        try (InputStream rules = getClass().getResourceAsStream("/fixtures/subject-anchor-margin.json")) {
            assertThat(rules).as("the recorded anchor margin must exist on the test classpath").isNotNull();
            margin = McpEntrypointFixture.JSON.readTree(rules).path("n1").path("margin_bytes").asInt();
        }
        assertThat(margin).isPositive();
        assertThat(difference).as("on - off envelope bytes vs M=%d", margin).isPositive().isLessThanOrEqualTo(margin);
    }

    private static JsonNode anchorPatch(JsonNode page) {
        for (JsonNode hint : page.path("refinementHints")) {
            if ("subject_anchor.not_applied".equals(hint.path("reason").asText())) {
                return hint.path("suggestedPatch");
            }
        }
        throw new AssertionError("no subject_anchor.not_applied hint: " + page.path("refinementHints"));
    }
}
