package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 312 (FR-022/FR-023) — {@code search_artifacts} already had the largest parameter list on the
 * surface and this feature added nine more, which is in direct tension with feature 177's goal of
 * shrinking what {@code tools/list} serves.
 *
 * <p>The reconciliation is 177's own mechanism: the serve-time projection strips {@code description}
 * ANNOTATIONS while preserving every validation-bearing keyword, and {@code get_tool_docs} exists to
 * recover the prose. So descriptions can be written for a human reader without inflating the listing.
 *
 * <p>This test asserts that by <b>observing the served bytes</b> — not by inspecting the code that is
 * supposed to produce them. The measured before/after delta is recorded in {@code evidence.md}; no
 * budget is asserted here, because the spec asks what the growth <i>is</i>, not that it sits under a
 * threshold nobody has justified.
 */
class ToolsListFootprintTest {

    private static final List<String> NEW_CONTROLS = List.of(
            "graphExpand", "implExpand", "subjectSeed", "memberSeed", "subjectAnchor", "recallFloor", "roleDemote",
            "appendixPlacement", "tieBreak", "maxDepth");

    private static String servedToolsList() {
        return new String(McpServerMain.serializedToolsList(McpServerMain.gatewayForTier(true)),
                StandardCharsets.UTF_8);
    }

    @Test
    void everyNewControlIsDiscoverableInTheServedToolListing() {
        // FR-001 at the surface an agent actually reads first. get_tool_docs carries the prose, but a
        // parameter absent from tools/list is a parameter most agents will never look for.
        String served = servedToolsList();
        NEW_CONTROLS.forEach(name ->
                assertThat(served).as("tools/list must name '%s'", name).contains("\"" + name + "\""));
    }

    @Test
    void theServedListingCarriesTypesAndDefaultsButNotTheProse() {
        // FR-023: feature 177's projection still applies to the newly declared properties. Observed on
        // the served bytes: the validation-bearing keywords survive, the descriptions do not.
        String served = servedToolsList();

        assertThat(served)
                .as("the projection preserves validation-bearing keywords")
                .contains("\"graphExpand\":{\"type\":\"boolean\",\"default\":true}")
                .contains("\"roleDemote\":{\"type\":\"boolean\",\"default\":true}")
                .contains("\"appendixPlacement\":{\"type\":\"string\"}")
                .contains("\"tieBreak\":{\"type\":\"string\"}");

        assertThat(served)
                .as("and drops the prose, which is what keeps the listing lean (177)")
                .doesNotContain("--no-graph-expand turns it off")
                .doesNotContain("--no-role-demote")
                .doesNotContain("reserved-budget")
                .doesNotContain("subject-coupling");
    }

    @Test
    void theSiblingDeclarationsProseIsStrippedToo() {
        // The nine on search_artifacts are not the only long descriptions this feature added — the six
        // sibling declarations carry the FR-011b rationale in prose. FR-023 applies to them equally, and
        // asserting it only for the nine would leave the larger half of the added text unmeasured.
        String served = servedToolsList();
        assertThat(served)
                .as("the sibling parameters are named in tools/list")
                .contains("\"deliveryPolicy\"")
                .contains("\"projectRoot\"");
        assertThat(served)
                .as("but their prose is stripped like everything else")
                .doesNotContain("FR-010/FR-011b")
                .doesNotContain("matched case-insensitively")
                .doesNotContain("ROADMAP #102");
    }

    @Test
    void theProseIsStillRecoverableFromTheDocumentationTool() {
        // The other half of 177's bargain: nothing is lost, it moves. Without this, the assertion above
        // would be satisfied by descriptions that were never written.
        String docs = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                io.effective.retrieval.mcp.tools.ToolDocsService.docs("search_artifacts", "params"));
        assertThat(docs)
                .contains("--no-graph-expand turns it off")
                .contains("--no-role-demote")
                .contains("reserved-budget")
                .contains("subject-coupling");
    }

    @Test
    void theServedListingStaysWellUnderTheSingleFrameBudget() {
        // Not a tuned threshold: 64 KiB is the per-tool response bound this surface already declares
        // (PluginToolDescriptor maxResponseSize), so it is the one number that was not invented for
        // this test. Recorded so an unbounded future growth in tools/list fails somewhere.
        int bytes = servedToolsList().length();
        assertThat(bytes)
                .as("served tools/list is %d bytes; the declared per-response bound is 65536", bytes)
                .isLessThan(65_536);
    }
}
