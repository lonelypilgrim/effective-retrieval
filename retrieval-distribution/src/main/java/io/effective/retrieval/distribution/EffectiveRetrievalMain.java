package io.effective.retrieval.distribution;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpServerMain;

/**
 * Feature 368 (FR-004) — a thin delegator. It supplies the process streams and the production backends,
 * calls {@link LaunchDispatch}, and propagates the exit code. It carries no gate logic and no dispatch
 * logic of its own; this is the {@code main}/{@code execute} split {@code JavaRetrievalCli} already uses.
 *
 * <p>The {@code Arrays.copyOfRange(args, 1, args.length)} this method performed before is gone, and that
 * is behaviour-identical rather than a regression: {@code McpServerMain.main} never read those arguments,
 * so the slice was a no-op (research D2).
 */
public final class EffectiveRetrievalMain {
    private EffectiveRetrievalMain() {
    }

    public static void main(String[] args) {
        int exitCode = LaunchDispatch.run(args, System.in, System.out, System.err,
                VmOptionSource.platform(), JvmAdvisoryRenderer.standard(), System.getenv("ER_JVM_GATE"),
                McpServerMain::defaultGateway,
                () -> RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()));
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }
}
