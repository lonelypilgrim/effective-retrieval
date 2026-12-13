package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 (T034) — the CLI {@code fix-context} command parses {@code --token-budget}/{@code --intent},
 * routes to the budget overload, and rejects zero/negative budgets at EXACTLY 0 AND a negative value with
 * {@code validation.invalid_token_budget} (no facade call, no partial packet).
 */
class FixContextCommandBudgetTest {

    private static final String SUBJECT = "java.method:com.acme.OrderService#save(Order)";

    /** A facade double that records the budget/intent the CLI routes with. */
    private static final class CapturingFacade extends RetrievalCliFacade {
        Integer budget = -999;
        Intent intent;
        int calls;

        CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId, Integer tokenBudget, Intent intent) {
            this.calls++;
            this.budget = tokenBudget;
            this.intent = intent;
            return new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                    new FixContextPacket.NeighborList(List.of(), false, 0, null),
                    new FixContextPacket.NeighborList(List.of(), false, 0, null),
                    null, false, new FixContextPacket.FileList(List.of(), false, 0, null),
                    new FixContextPacket.FileList(List.of(), false, 0, null),
                    new FixContextPacket.Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                    FixContextPacket.CrossModule.EMPTY, null, null);
        }
    }

    @Test
    void zeroBudgetPrintsInvalidTokenBudgetWithoutCallingTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "fix-context", SUBJECT, "--token-budget", "0");

        assertThat(inv.stdout()).contains(AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET);
        assertThat(facade.calls).isZero();
    }

    @Test
    void negativeBudgetPrintsInvalidTokenBudgetWithoutCallingTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "fix-context", SUBJECT, "--token-budget", "-5");

        assertThat(inv.stdout()).contains(AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET);
        assertThat(facade.calls).isZero();
    }

    @Test
    void positiveBudgetAndIntentRouteToTheBudgetOverload() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "fix-context", SUBJECT, "--token-budget", "6000", "--intent", "add-test");

        assertThat(facade.calls).isEqualTo(1);
        assertThat(facade.budget).isEqualTo(6000);
        assertThat(facade.intent).isEqualTo(Intent.ADD_TEST);
    }

    @Test
    void absentBudgetRoutesWithNullBudgetAndNeutralIntent() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "fix-context", SUBJECT);

        assertThat(facade.calls).isEqualTo(1);
        assertThat(facade.budget).isNull();
        assertThat(facade.intent).isEqualTo(Intent.NEUTRAL);
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
