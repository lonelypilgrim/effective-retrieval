package io.effective.retrieval.distribution;

import io.effective.retrieval.cli.OwnedCliInvocation;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.distribution.JvmMemoryGate.Diagnostic;
import io.effective.retrieval.distribution.JvmMemoryGate.EntryPoint;
import io.effective.retrieval.distribution.JvmMemoryGate.Report;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.function.Supplier;

/**
 * Feature 368 (FR-004, G1) — the single "run the gate, then dispatch" unit. The gate runs EXACTLY ONCE
 * per process and is invoked from nowhere else; a second call site inside {@code McpServerMain} would
 * emit every advisory twice on the real {@code java -jar … serve} path.
 *
 * <p>Suppliers, not values, and the unused one is never invoked: {@code defaultGateway()} builds a
 * runtime factory and reads {@code ER_MCP_TOOL_TIER}, so an eager call would do both on every CLI
 * invocation that never uses a gateway. A supplied CLI facade transfers ownership to this invocation
 * and is closed before its result is returned. A null facade remains valid for facade-free commands.
 */
public final class LaunchDispatch {

    /** G1.1 — one value, however many conditions fired. 1 and 2 are already FAILURE and USAGE. */
    private static final int GATE_FAILURE = 3;

    private LaunchDispatch() {
    }

    public static int run(String[] args, InputStream in, PrintStream out, PrintStream err,
            VmOptionSource source, JvmAdvisoryRenderer renderer, String optIn,
            Supplier<McpToolGateway> gatewaySupplier, Supplier<RetrievalCliFacade> facadeSupplier) {
        // Length-safe, verbatim what main did before this feature: a bare args[0] would throw on a no-arg
        // launch, where today's behaviour is the CLI's usage path and USAGE = 2.
        boolean serve = args != null && args.length > 0 && "serve".equals(args[0]);
        EntryPoint entryPoint = serve ? EntryPoint.SERVE : EntryPoint.CLI;

        // FR-021.1: the net wraps evaluate + render ONLY. The dispatch below sits OUTSIDE it, so whatever
        // `serve` or `execute` throws propagates exactly as it does without this feature (FR-019).
        Report report = null;
        try {
            report = JvmMemoryGate.evaluate(source, entryPoint);
            for (String line : renderer.render(report)) {
                err.println(line);
            }
        } catch (RuntimeException | Error unexpected) {
            report = null;
            err.println(JvmMemoryGate.CODE_PROBE_UNAVAILABLE + ": the JVM memory gate could not be "
                    + "evaluated: " + unexpected);
        }

        if (serve) {
            // R-2, absolute: the dispatch's code, always. The gate is never an input on this branch.
            return McpServerMain.serve(in, out, err, gatewaySupplier.get());
        }
        int dispatchCode = OwnedCliInvocation.execute(args, facadeSupplier.get(), out, err);
        if (dispatchCode != 0) {
            return dispatchCode;
        }
        return JvmMemoryGate.strictOptIn(optIn) && failsUnderOptIn(report) ? GATE_FAILURE : 0;
    }

    /** G7 — an UNKNOWN never fails, on either arm. The two fail conditions are independent. */
    private static boolean failsUnderOptIn(Report report) {
        if (report == null) {
            return false;
        }
        for (Diagnostic diagnostic : report.diagnostics()) {
            if (diagnostic.code().equals(JvmMemoryGate.CODE_FLAG_ABSENT)
                    || diagnostic.code().equals(JvmMemoryGate.CODE_HEAP_BELOW_ADVISORY)) {
                return true;
            }
        }
        return false;
    }
}
