package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 483 Stage 2 (482 FR-008, FR-010, TQ-002): {@code search_artifacts} serves {@code subjectAnchor}
 * ON when the argument is absent, through the real registration, the real subject resolver and a real
 * index ({@link AnchorServedFixture}).
 *
 * <p><b>The oracle for "explicit false equals the pre-flip default" is a capture, not this build.</b>
 * {@code src/test/resources/483/preflip-pages.json} holds the absent-control pages a PRE-flip tree served
 * for the same corpus and requests, cursors included. It was written by this class's capture mode on a
 * tree whose served default was still off, and the capture mode refuses to write one if the absent page
 * already carries a {@code subject_anchor.*} hint, which would mean it ran on a flipped tree. Comparing
 * explicit {@code false} against a page this build serves for absent would be comparing the flip with
 * itself.
 *
 * <p>Capture: {@code ./mvnw -o -pl retrieval-mcp -am test -Dtest=SubjectAnchorDefaultFlipTest
 * -Dflip483.capture=<commit>} on the pre-flip commit.
 */
class SubjectAnchorDefaultFlipTest {

    private static final Path CAPTURE = Path.of("src", "test", "resources", "483", "preflip-pages.json");
    /** The step applies: the query names {@code Orchestrator}, a type the resolver resolves. */
    static final String APPLIED = "lost confirms channel Orchestrator";
    /** The resolver resolves a member only: {@code unnamed_subject}, nothing moves. */
    static final String UNNAMED = "lost confirms channel Gamma#run";
    /** No identifier-shaped token: {@code no_subject}, nothing moves. */
    static final String NONE = "lost confirms channel";
    static final List<String> QUERIES = List.of(APPLIED, UNNAMED, NONE);
    /** Small enough that every query mints a cursor, so each comparison covers the cursor too. */
    private static final int PAGE = 3;

    @TempDir
    Path projectRoot;

    private AnchorServedFixture.Served served;

    @BeforeEach
    void seam() {
        List<Artifact> corpus = new ArrayList<>(AnchorServedFixture.fillerMethods(12, "orchestrator gamma run"));
        corpus.add(AnchorServedFixture.type("Orchestrator"));
        corpus.add(AnchorServedFixture.method("Gamma", "run", "run coordinates the gamma pipeline", 5));
        served = AnchorServedFixture.seam(projectRoot, corpus);
    }

    static Map<String, Object> request(String query, Boolean anchor, String cursor) {
        Map<String, Object> request = AnchorServedFixture.request(query, anchor);
        request.put("maxResults", PAGE);
        if (cursor != null) {
            request.put("cursor", cursor);
        }
        return request;
    }

    private String page(String query, Boolean anchor, String cursor) throws Exception {
        return served.text(request(query, anchor, cursor));
    }

    private static JsonNode json(String text) throws Exception {
        return McpEntrypointFixture.JSON.readTree(text);
    }

    private static String cursorOf(String text) throws Exception {
        JsonNode cursor = json(text).path("pageInfo").path("cursor");
        return cursor.isTextual() ? cursor.asText() : null;
    }

    private static boolean mismatched(String text) {
        return text.contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    private static List<String> anchorCodes(String text) throws Exception {
        List<String> codes = new ArrayList<>();
        for (JsonNode hint : json(text).path("refinementHints")) {
            if (hint.path("reason").asText().startsWith("subject_anchor.")) {
                codes.add(hint.path("reason").asText());
            }
        }
        return codes;
    }

    private static Map<String, String> capture() throws Exception {
        JsonNode node = McpEntrypointFixture.JSON.readTree(Files.readString(CAPTURE, StandardCharsets.UTF_8));
        Map<String, String> pages = new LinkedHashMap<>();
        node.path("pages").fields().forEachRemaining(e -> pages.put(e.getKey(), e.getValue().asText()));
        return pages;
    }

    // ---- capture mode: run once on the pre-flip tree ----------------------------------------------

    @Test
    void captureThePreFlipPagesWhenAsked() throws Exception {
        String commit = System.getProperty("flip483.capture");
        if (commit == null || commit.isBlank()) {
            assertThat(Files.exists(CAPTURE)).as("the committed pre-flip capture").isTrue();
            return;
        }
        ObjectNode out = McpEntrypointFixture.JSON.createObjectNode();
        out.put("feature", "483");
        out.put("capturedAtCommit", commit);
        out.put("what", "absent-control search_artifacts pages served by a pre-flip tree (default off)");
        ObjectNode pages = out.putObject("pages");
        for (String query : QUERIES) {
            String text = page(query, null, null);
            assertThat(anchorCodes(text)).as("capture refused: the absent page of '%s' already carries a "
                    + "subject_anchor hint, so this tree is not pre-flip", query).isEmpty();
            assertThat(cursorOf(text)).as("each captured page mints a cursor").isNotNull();
            pages.put(query, text);
        }
        Files.createDirectories(CAPTURE.getParent());
        Files.writeString(CAPTURE, McpEntrypointFixture.JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(out) + "\n", StandardCharsets.UTF_8);
    }

    // ---- FR-008: absent = explicit true; explicit false = the pre-flip default ---------------------

    @Test
    void anAbsentControlServesExactlyWhatExplicitTrueServes() throws Exception {
        for (String query : QUERIES) {
            assertThat(page(query, null, null)).as("absent vs true for '%s'", query)
                    .isEqualTo(page(query, true, null));
        }
        assertThat(anchorCodes(page(APPLIED, null, null)))
                .as("the default is really on: the absent page reports the step applied")
                .containsExactly("subject_anchor.applied");
    }

    @Test
    void explicitFalseServesThePreFlipDefaultByteForByteCursorIncluded() throws Exception {
        Map<String, String> preFlip = capture();
        assertThat(preFlip.keySet()).containsExactlyElementsOf(QUERIES);
        for (String query : QUERIES) {
            String off = page(query, false, null);
            // Feature 507 (T013): compared through HonestNegativeDelta, never re-captured.
            assertThat(HonestNegativeDelta.strip(off)).as("explicit false vs the pre-flip absent page for '%s'", query)
                    .isEqualTo(preFlip.get(query));
            assertThat(cursorOf(off)).isNotNull();
        }
        assertThat(page(APPLIED, null, null)).as("non-vacuous: on this query the flip changes the page")
                .isNotEqualTo(preFlip.get(APPLIED));
    }

    // ---- FR-010: the cursor replay matrix -----------------------------------------------------------

    @Test
    void aPreFlipAbsentCursorIsRefusedWhereTheStepNowApplies() throws Exception {
        String preFlipCursor = cursorOf(capture().get(APPLIED));
        assertThat(mismatched(page(APPLIED, null, preFlipCursor))).isTrue();
        assertThat(mismatched(page(APPLIED, null, cursorOf(page(APPLIED, null, null)))))
                .as("positive control: today's absent cursor replays").isFalse();
    }

    @Test
    void aPreFlipAbsentCursorIsAcceptedWhereTheStepDoesNotApply() throws Exception {
        Map<String, String> preFlip = capture();
        for (String query : List.of(UNNAMED, NONE)) {
            String preFlipCursor = cursorOf(preFlip.get(query));
            assertThat(preFlipCursor).as("not applied mints no anchor token, so the cursor is unchanged")
                    .isEqualTo(cursorOf(page(query, null, null)));
            assertThat(mismatched(page(query, null, preFlipCursor))).as("'%s'", query).isFalse();
        }
    }

    @Test
    void explicitFalseAndExplicitTrueCursorsReplayUnderTheirOwnControl() throws Exception {
        String offCursor = cursorOf(page(APPLIED, false, null));
        assertThat(offCursor).as("explicit false mints the pre-flip cursor")
                .isEqualTo(cursorOf(capture().get(APPLIED)));
        assertThat(mismatched(page(APPLIED, false, offCursor))).isFalse();

        String onCursor = cursorOf(page(APPLIED, true, null));
        assertThat(mismatched(page(APPLIED, true, onCursor))).isFalse();
        assertThat(mismatched(page(APPLIED, null, onCursor)))
                .as("an explicit-true cursor replays under the new absent default").isFalse();
        assertThat(mismatched(page(APPLIED, false, onCursor)))
                .as("negative control: the same cursor under explicit false is refused").isTrue();
    }

    @Test
    void aMultiPageWalkUnderTheDefaultEqualsTheExplicitTrueWalk() throws Exception {
        List<String> absentWalk = walk(null);
        assertThat(absentWalk).isEqualTo(walk(true));
        assertThat(absentWalk).doesNotHaveDuplicates().hasSize(13);
        assertThat(absentWalk.subList(0, 2)).containsExactly(
                "java.method:com.example.Unrelated#confirmsChannel01", "java.class:Orchestrator");
        assertThat(absentWalk).as("non-vacuous: the off walk orders the anchor elsewhere").isNotEqualTo(walk(false));
    }

    private List<String> walk(Boolean anchor) throws Exception {
        List<String> ids = new ArrayList<>();
        Set<String> cursors = new LinkedHashSet<>();
        String cursor = null;
        do {
            String text = page(APPLIED, anchor, cursor);
            assertThat(mismatched(text)).as("page %d of the %s walk", cursors.size() + 1, anchor).isFalse();
            json(text).path("data").forEach(row -> ids.add(row.path("id").asText()));
            cursor = cursorOf(text);
            assertThat(cursor == null || cursors.add(cursor)).as("the walk advances").isTrue();
        } while (cursor != null);
        return ids;
    }
}
