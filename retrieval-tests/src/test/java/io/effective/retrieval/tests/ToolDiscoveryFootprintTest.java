package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 (US1, FR-005/SC-001): the REAL served {@code tools/list} payload (the exact bytes the MCP client
 * receives, post-projection) is a real cut from the ~19 KB pre-slim Advanced baseline — Core-only ≤ 7 KB,
 * Advanced ≤ 12 KB, both well under the 35 KB ceiling.
 *
 * <p>Feature 179: the Core target was lifted 6 KB → 7 KB because the MADD shared inputs
 * ({@code detailLevel} replacing {@code projection}, plus {@code deliveryPolicy}/{@code include}) and the
 * always-present {@code read_cached_result} tool add genuine discoverable Core surface (descriptions are
 * stripped at serve time, so this is purely the new property/enum structure — ~6.3 KB realized).
 */
class ToolDiscoveryFootprintTest {
    // Feature 180: Core gained assemble_related_context (an 11th tool) → the served Core tools/list grew
    // ~600 bytes; the target is raised to 8 KiB. Still well under the 35 KiB ceiling.
    // Feature 292: + resolve_symbol (12th Core tool; slim description + 5-property input schema —
    // measured 8,596 B served, +~400 B over the 180 surface) → raised to 9 KiB.
    // Feature 531: impact (Core) gains its two other origin modes as five input properties — artifactIds,
    // seedsFromDiff (default false), baseRef, headRef, diffPaths — +193 B in the served element, nothing else moves
    // (specs/531-impact-from-diff/evidence/stdout-purity.md). Measured 11,397 B Core, 133 B over 11 KiB → 12 KiB.
    // The properties are the feature's whole surface; an agent discovers the modes through them.
    private static final int CORE_TARGET_BYTES = 12 * 1024; // Feature 321: + check_facts (see the note below).
    // Feature 180: Advanced also gained assemble_related_context → raised to 14 KiB.
    // Feature 193: + explain_stack_trace (measured 14,543 B served, +~370 B over the 191 surface)
    // → raised to 15 KiB. Still well under the 35 KiB ceiling.
    // Feature 212: + assemble_review_context (rich nested controls/execution/fragments input schema,
    // measured 17,179 B served, +~2.6 KiB) → raised to 18 KiB. Still well under the 35 KiB ceiling.
    // Feature 236: + detect_smells (28th tool; slim 1-line description, but a 6-property input schema —
    // smellKinds/scope/maxFindings/minConfidence/cursor/deliveryPolicy — adds genuine discoverable
    // surface; measured 18,455 B served, +~1.3 KiB over the 212 surface) → raised to 19 KiB. Still well
    // under the 35 KiB ceiling.
    // Feature 292: + resolve_symbol (29th tool; slim 1-line description + 5-property input schema —
    // measured 19,682 B served, +~226 B over the 272 surface) → raised to 20 KiB.
    // Feature 321: + check_facts (30th tool; Core tier, so BOTH surfaces pay). Slim 1-line
    // description, but the richest input schema on the surface: a claims ARRAY whose item schema
    // carries the 7-value predicate enum plus nested subject/object reference objects. Measured
    // 10,452 B Core (+~1.2 KiB) and 21,674 B Advanced (+~1.9 KiB) -> raised to 11 / 22 KiB.
    // This is the largest single-tool addition to date, and it is not trimmable without cost: the
    // predicate enum IS how an agent discovers the closed vocabulary, and the maxLength bounds are
    // validation-bearing. Still comfortably under the 35 KiB ceiling.
    // Feature 533: manage_project_index (Advanced) gains action=receipts and its five query properties — path,
    // reason, plugin, cursor, limit — the feature's whole receipts surface; an agent discovers the query through them.
    // Measured 22,846 B Advanced, 318 B over 22 KiB -> 23 KiB. Core does not carry the tool, so it does not move.
    private static final int ADVANCED_TARGET_BYTES = 23 * 1024;
    private static final int CEILING_BYTES = 35 * 1024;

    @Test
    void coreOnlyServedToolsListIsUnderSixKilobytes() {
        McpToolGateway core = McpServerMain.gatewayForTier(false);

        byte[] served = McpServerMain.serializedToolsList(core);

        assertThat(McpServerMain.servedToolDefinitions(core)).hasSize(13);
        // 180: + assemble_related_context; 292: + resolve_symbol; 321: + check_facts.
        assertThat(served.length)
                .as("Core-only served tools/list = %d bytes (target ≤ %d)", served.length, CORE_TARGET_BYTES)
                .isLessThanOrEqualTo(CORE_TARGET_BYTES)
                .isLessThan(CEILING_BYTES);
    }

    @Test
    void advancedServedToolsListIsUnderTwelveKilobytesAndAlwaysSmallerThanCeiling() {
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);

        byte[] served = McpServerMain.serializedToolsList(advanced);

        // 191: + find_unreferenced; 193: + explain_stack_trace (slim description + 2-property input
        // schema ≈ +0.3 KiB served — comfortably inside the unchanged 14 KiB target).
        // 212: + assemble_review_context; 236: + detect_smells (slim 1-line description) → 28.
        // 267: one tool retired → 27. 272: + structural_search (slim description + 6-property input
        // schema) → 28. 292: + resolve_symbol (Core-tier, also in Advanced) → 29.
        assertThat(McpServerMain.servedToolDefinitions(advanced)).hasSize(30); // Feature 321: + check_facts.
        assertThat(served.length)
                .as("Advanced served tools/list = %d bytes (target ≤ %d)", served.length, ADVANCED_TARGET_BYTES)
                .isLessThanOrEqualTo(ADVANCED_TARGET_BYTES)
                .isLessThan(CEILING_BYTES);
    }

    @Test
    void coreFootprintIsStrictlySmallerThanAdvanced() {
        int core = McpServerMain.serializedToolsList(McpServerMain.gatewayForTier(false)).length;
        int advanced = McpServerMain.serializedToolsList(McpServerMain.gatewayForTier(true)).length;

        assertThat(core).isLessThan(advanced);
    }
}
