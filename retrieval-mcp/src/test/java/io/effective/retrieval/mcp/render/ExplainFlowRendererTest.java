package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExplainFlowRendererTest {

    @Test
    void markdownRendersEntrySummaryAndStepChain() {
        FlowStep step = new FlowStep(1, 1, "java.class:Controller", "java.class:Service", "java.class",
                "Service", "com.example.Service", "service", "link-1", "calls",
                Confidence.EXACT, 0.9, "Service called from Controller", "test", "g1",
                "src/Service.java:L1-L5", List.of(), null);
        FlowExplanationResult result = new FlowExplanationResult("java.class:Controller", "g1",
                GenerationFreshnessState.CURRENT, "Controller drives Service", List.of(step),
                null, List.of(), ResponseConfidence.neutral());

        String md = new ExplainFlowRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("# explain_flow — entry=java.class:Controller — freshness=CURRENT — 1 step(s)");
        assertThat(md).contains("> Controller drives Service");
        assertThat(md).contains("## Step 1: 🟢 java.class:Service");
        // FlowStep's compact constructor pins confidenceWeight to confidence.weight(),
        // ignoring any user-supplied weight, so EXACT always renders as 1.00.
        assertThat(md).contains("- distance=1 weight=1.00");
        assertThat(md).contains("- kind: java.class");
        assertThat(md).contains("- role: service");
        assertThat(md).contains("- via: → [calls] from java.class:Controller");
    }

    @Test
    void plainSubstitutesAsciiArrowsAndLabels() {
        FlowStep step = new FlowStep(1, 1, "a:1", "a:2", "a", "n", "qn", "r", "l", "lt",
                Confidence.INFERRED, 0.5, "r", "p", "g", "loc", List.of(), null);
        FlowExplanationResult result = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "summary", List.of(step), null, List.of(),
                ResponseConfidence.neutral());

        String plain = new ExplainFlowRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(plain).contains("[MEDIUM]");
        assertThat(plain).contains("-> [lt] from a:1");
        assertThat(plain).doesNotContain("→").doesNotContain("🟡");
    }

    @Test
    void rendersDataStoresReachedSectionWithAccessMode() {
        FlowStep step = new FlowStep(1, 1, "struts.action:A", "spring.bean:b", "spring.bean", "b", "b",
                "service", "l", "calls", Confidence.EXACT, 1.0, "r", "p", "g", "loc", List.of(), null);
        FlowExplanationResult result = new FlowExplanationResult("struts.action:A", "g1",
                GenerationFreshnessState.CURRENT, "summary", List.of(step), null, List.of(),
                ResponseConfidence.neutral(),
                List.of(new FlowDataStore("db.table:EVENT", "EVENT", "db.table", "both"),
                        new FlowDataStore("db.table:OSP", "OSP", "db.table", null)));

        String md = new ExplainFlowRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("## Data stores reached (2)");
        assertThat(md).contains("- db.table:EVENT — EVENT (db.table, access=both)");
        assertThat(md).contains("- db.table:OSP — OSP (db.table)"); // null access mode omitted
        assertThat(md).doesNotContain("OSP (db.table, access=");
    }

    @Test
    void omitsDataStoresSectionWhenEmpty() {
        FlowStep step = new FlowStep(1, 1, "a:1", "a:2", "a", "n", "qn", "r", "l", "lt",
                Confidence.EXACT, 1.0, "r", "p", "g", "loc", List.of(), null);
        FlowExplanationResult result = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "summary", List.of(step), null, List.of(),
                ResponseConfidence.neutral());

        String md = new ExplainFlowRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).doesNotContain("Data stores reached");
    }

    @Test
    void emptyStepsEmitsNoFlowBanner() {
        FlowExplanationResult result = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "", List.of(), null,
                List.of(), ResponseConfidence.neutral());

        String md = new ExplainFlowRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("🔴 No flow steps found");
    }
}
