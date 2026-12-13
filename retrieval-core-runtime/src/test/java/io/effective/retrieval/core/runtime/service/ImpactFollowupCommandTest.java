package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ControlDefaultDivergences;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 412 (FR-002–FR-004): the follow-up an impact page advertises is {@code er}'s own
 * {@code impact} subcommand, carrying the controls page one ran with that differ from the record
 * defaults, with the origin id quoted for a POSIX shell.
 */
class ImpactFollowupCommandTest {
    private static final String ID = "java.method:p.T#run()";
    private static final RetrievalControls DEFAULTS = RetrievalControls.defaults();

    @Test
    void allDefaultControlsGiveTheBareCommand() {
        assertThat(ImpactFollowupCommand.render(ID, DEFAULTS, "Mw=="))
                .isEqualTo("impact 'java.method:p.T#run()' --cursor Mw==");
    }

    @Test
    void eachNonDefaultControlIsCarriedAlone() {
        assertThat(ImpactFollowupCommand.render(ID, controls(3, 20, 32768, Set.of(), false, false, false), "Mw=="))
                .isEqualTo("impact '" + ID + "' --max-depth 3 --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 5, 32768, Set.of(), false, false, false), "Mw=="))
                .isEqualTo("impact '" + ID + "' --max-results 5 --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 4096, Set.of(), false, false, false), "Mw=="))
                .isEqualTo("impact '" + ID + "' --max-response-size 4096 --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of("calls"), false, false, false),
                "Mw==")).isEqualTo("impact '" + ID + "' --link-types 'calls' --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of(), true, false, false), "Mw=="))
                .isEqualTo("impact '" + ID + "' --include-lexical --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of(), false, true, false), "Mw=="))
                .isEqualTo("impact '" + ID + "' --include-mentions --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of(), false, false, true), "Mw=="))
                .isEqualTo("impact '" + ID + "' --include-may --cursor Mw==");
        // Feature 490: the import-only widen is echoed last, after the calls-facet widens.
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of(), false, false, false)
                .withIncludeImportOnly(true), "Mw=="))
                .isEqualTo("impact '" + ID + "' --include-import-only --cursor Mw==");
        assertThat(ImpactFollowupCommand.render(ID, controls(8, 20, 32768, Set.of(), false, false, true)
                .withIncludeImportOnly(true), "Mw=="))
                .isEqualTo("impact '" + ID + "' --include-may --include-import-only --cursor Mw==");
    }

    @Test
    void everyControlAtOnceComesInTheFixedOrderWithLinkTypesSorted() {
        Set<String> linkTypes = new LinkedHashSet<>(List.of("overrides", "calls", "extends"));
        assertThat(ImpactFollowupCommand.render(ID, controls(2, 7, 9000, linkTypes, true, true, true), "MTQ="))
                .isEqualTo("impact '" + ID + "' --max-depth 2 --max-results 7 --max-response-size 9000"
                        + " --link-types 'calls,extends,overrides' --include-lexical --include-mentions --include-may"
                        + " --cursor MTQ=");
    }

    @Test
    void controlsTheImpactPathNeverReadsAreNotCarried() {
        // intermediateKinds is parsed by the CLI and never read by ImpactReadModel; minScore is dropped by
        // ImpactCommand.toQuery() and by MCP. Carrying either would claim an effect neither has.
        RetrievalControls inert = new RetrievalControls(0.9, DEFAULTS.maxResults(), DEFAULTS.maxResponseSize(),
                DEFAULTS.maxHops(), DEFAULTS.maxDepth(), DEFAULTS.bm25MaxCandidates(), DEFAULTS.includeLowConfidence(),
                Set.of(), Set.of("java.class"));
        assertThat(ImpactFollowupCommand.render(ID, inert, "Mw==")).isEqualTo("impact '" + ID + "' --cursor Mw==");
    }

    @Test
    void aSingleQuoteInTheIdIsClosedEscapedAndReopened() {
        assertThat(ImpactFollowupCommand.render("java.class:p.It's", DEFAULTS, "Mw=="))
                .isEqualTo("impact 'java.class:p.It'\\''s' --cursor Mw==");
    }

    @Test
    void shellMetacharactersStayInsideTheQuotes() {
        assertThat(ImpactFollowupCommand.render("java.class:p.Outer$Inner", DEFAULTS, "Mw=="))
                .isEqualTo("impact 'java.class:p.Outer$Inner' --cursor Mw==");
        assertThat(ImpactFollowupCommand.render("java.method:p.T#m(java.lang.String, int)", DEFAULTS, "Mw=="))
                .isEqualTo("impact 'java.method:p.T#m(java.lang.String, int)' --cursor Mw==");
    }

    @Test
    void omittingADefaultIsSafeOnlyBecauseNoImpactSurfaceDivergesFromTheRecord() {
        // The omission rule re-reads the record default on whichever surface runs the follow-up. Feature
        // 401's guard enforces that the CLI and MCP no-flag controls equal the record unless a divergence
        // is registered; a registered one for impact on a carried control would make an omitted flag page
        // a different list, so this fails first.
        Set<String> carried = Set.of("maxDepth", "maxResults", "maxResponseSize", "allowedLinkTypes",
                "includeLexical", "includeMentions", "includeMay");
        assertThat(ControlDefaultDivergences.INTENDED)
                .noneMatch(d -> "impact".equals(d.tool()) && carried.contains(d.control()));
    }

    @Test
    void theFollowupsByteCostIsBoundedAgainstHeads() {
        // FR-012, in serialized UTF-8 JSON bytes (the gateway's unit). HEAD served "retrieve impact <id>
        // --cursor <c>" beside the three-hint list; the continuation carries both, so both are measured.
        String cursor = "MTIzNDU=";
        List<String> headHints = List.of("lower max_depth", "filter link types", "raise max_results");
        List<String> newHints = List.of("lower max_depth", "raise max_results");
        String tenQuotes = "java.class:p." + "a'".repeat(10);
        for (String id : List.of(ID, "java.class:p.It's", "java.class:a'b'c'd", tenQuotes)) {
            int head = jsonBytes("retrieve impact " + id + " --cursor " + cursor, headHints);
            int atDefaults = jsonBytes(ImpactFollowupCommand.render(id, DEFAULTS, cursor), newHints);
            int quotes = (int) id.chars().filter(c -> c == '\'').count();
            // -9 for "retrieve ", -20 for the dropped hint with its quotes and comma, +2 for the wrapping
            // quotes, +4 per apostrophe: '\'' adds three characters, and JSON doubles the backslash.
            assertThat(atDefaults - head).as(id).isEqualTo(4 * quotes - 27);
        }
        assertThat(jsonBytes(ImpactFollowupCommand.render(tenQuotes, DEFAULTS, cursor), newHints)
                - jsonBytes("retrieve impact " + tenQuotes + " --cursor " + cursor, headHints)).isEqualTo(13);
        String everything = ImpactFollowupCommand.render(ID, controls(2, 7, 9000, Set.of("calls"), true, true, true),
                cursor);
        String flags = " --max-depth 2 --max-results 7 --max-response-size 9000 --link-types 'calls'"
                + " --include-lexical --include-mentions --include-may";
        assertThat(jsonBytes(everything, newHints) - jsonBytes(ImpactFollowupCommand.render(ID, DEFAULTS, cursor),
                newHints)).isEqualTo(flags.length());
    }

    private static int jsonBytes(String followup, List<String> hints) {
        java.util.Map<String, Object> continuation = new java.util.LinkedHashMap<>();
        continuation.put("followupQuery", followup);
        continuation.put("narrowingHints", hints);
        return io.effective.retrieval.core.runtime.output.ResponseJson.toJson(continuation)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static RetrievalControls controls(int maxDepth, int maxResults, int maxResponseSize, Set<String> linkTypes,
            boolean lexical, boolean mentions, boolean may) {
        return new RetrievalControls(DEFAULTS.minScore(), maxResults, maxResponseSize, DEFAULTS.maxHops(), maxDepth,
                DEFAULTS.bm25MaxCandidates(), DEFAULTS.includeLowConfidence(), linkTypes, Set.of())
                .withIncludeLexical(lexical).withIncludeMentions(mentions).withIncludeMay(may);
    }
}
