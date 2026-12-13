package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 072 — the CLI {@code explain} output renders the data-stores-reached list with the same
 * content as the MCP surface (FR-007), and omits the section when empty.
 */
class ExplainCommandRenderTest {

    private static final ExplainCommand CMD = new ExplainCommand("a:1", 8, 0.0, 20, 32768);

    @Test
    void rendersDataStoresReachedWithAccessMode() {
        FlowExplanationResult result = new FlowExplanationResult("struts.action:A", "g1",
                GenerationFreshnessState.CURRENT, "summary", List.of(step()), null, List.of(),
                ResponseConfidence.neutral(),
                List.of(new FlowDataStore("db.table:EVENT", "EVENT", "db.table", "both"),
                        new FlowDataStore("db.table:OSP", "OSP", "db.table", null)));

        String out = CMD.render(result);

        assertThat(out).contains("Data stores reached (2):");
        assertThat(out).contains("- db.table:EVENT — EVENT (db.table, access=both)");
        assertThat(out).contains("- db.table:OSP — OSP (db.table)");
        assertThat(out).doesNotContain("OSP (db.table, access=");
    }

    @Test
    void omitsDataStoresSectionWhenEmpty() {
        FlowExplanationResult result = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "summary", List.of(step()), null, List.of(),
                ResponseConfidence.neutral());

        assertThat(CMD.render(result)).doesNotContain("Data stores reached");
    }

    private static FlowStep step() {
        return new FlowStep(1, 1, "a:1", "a:2", "a", "n", "qn", "r", "l", "calls",
                Confidence.EXACT, 1.0, "r", "p", "g", "loc", List.of(), null);
    }
}
