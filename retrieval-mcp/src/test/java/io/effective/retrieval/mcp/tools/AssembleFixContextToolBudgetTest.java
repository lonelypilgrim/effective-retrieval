package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 (C-BUDGET-BOUNDARY / T033) — the MCP {@code assemble_fix_context} tool parses {@code tokenBudget}/
 * {@code token_budget}/{@code intent}, routes to the budget overload, and rejects zero/negative budgets at
 * EXACTLY 0 AND a negative value with {@code validation.invalid_token_budget} (no partial packet).
 */
class AssembleFixContextToolBudgetTest {

    /** A facade double that records the budget/intent the tool routes with (returns a minimal ok packet). */
    private static final class RecordingFacade extends McpRetrievalFacade {
        Integer budget = -999;
        Intent intent;
        boolean called;

        RecordingFacade() {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId, Integer tokenBudget, Intent intent) {
            this.called = true;
            this.budget = tokenBudget;
            this.intent = intent;
            return new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                    new FixContextPacket.NeighborList(java.util.List.of(), false, 0, null),
                    new FixContextPacket.NeighborList(java.util.List.of(), false, 0, null),
                    null, false, new FixContextPacket.FileList(java.util.List.of(), false, 0, null),
                    new FixContextPacket.FileList(java.util.List.of(), false, 0, null),
                    new FixContextPacket.Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                    FixContextPacket.CrossModule.EMPTY, null, null);
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId, Integer tokenBudget, Intent intent,
                                                   Path projectRoot) {
            return assembleFixContext(subjectId, tokenBudget, intent);
        }
    }

    @Test
    void zeroBudgetIsRejectedWithInvalidTokenBudgetAndNoPartialPacket() {
        RecordingFacade facade = new RecordingFacade();
        AssembleFixContextTool tool = new AssembleFixContextTool(facade);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("artifactId", "java.method:a.S#m()");
        input.put("tokenBudget", 0);
        Map<String, Object> out = tool.handle(input);

        assertThat(out.get("status")).isEqualTo(AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET);
        assertThat(out.get("recoveryHint")).isEqualTo(AssembleFixContextTool.INVALID_TOKEN_BUDGET_HINT);
        assertThat(out).doesNotContainKey("subject");
        assertThat(facade.called).as("no facade call on a rejected budget").isFalse();
    }

    @Test
    void negativeBudgetIsRejectedWithInvalidTokenBudget() {
        RecordingFacade facade = new RecordingFacade();
        AssembleFixContextTool tool = new AssembleFixContextTool(facade);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("artifactId", "java.method:a.S#m()");
        input.put("tokenBudget", -1); // Feature 176: canonical camelCase (snake alias removed)
        Map<String, Object> out = tool.handle(input);

        assertThat(out.get("status")).isEqualTo(AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET);
        assertThat(facade.called).isFalse();
    }

    @Test
    void snakeCaseTokenBudgetAliasIsNoLongerHonored() {
        // Feature 176 (FR-014): the removed token_budget snake alias is ignored → no budget applied
        // (the negative value is not read), so the call proceeds to the no-budget overload.
        RecordingFacade facade = new RecordingFacade();
        AssembleFixContextTool tool = new AssembleFixContextTool(facade);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("artifactId", "java.method:a.S#m()");
        input.put("token_budget", -1); // snake — ignored
        Map<String, Object> out = tool.handle(input);

        assertThat(out.get("status")).isNotEqualTo(AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET);
        assertThat(facade.called).isTrue();
    }

    @Test
    void positiveBudgetAndIntentRouteToTheBudgetOverload() {
        RecordingFacade facade = new RecordingFacade();
        AssembleFixContextTool tool = new AssembleFixContextTool(facade);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("artifactId", "java.method:a.S#m()");
        input.put("tokenBudget", 6000);
        input.put("intent", "add-test");
        tool.handle(input);

        assertThat(facade.called).isTrue();
        assertThat(facade.budget).isEqualTo(6000);
        assertThat(facade.intent).isEqualTo(Intent.ADD_TEST);
    }

    @Test
    void absentBudgetRoutesWithNullBudgetAndNeutralIntent() {
        RecordingFacade facade = new RecordingFacade();
        AssembleFixContextTool tool = new AssembleFixContextTool(facade);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("artifactId", "java.method:a.S#m()");
        tool.handle(input);

        assertThat(facade.called).isTrue();
        assertThat(facade.budget).isNull();
        assertThat(facade.intent).isEqualTo(Intent.NEUTRAL);
    }
}
