package io.effective.retrieval.mcp.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.AsyncIndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Feature 532 (plan D2, D5): the reindex child's entry point.
 * {@code --project-root <abs> --job-id <index-job-uuid> --result <abs> [--force]}.
 * Exit 0 = a result was written; {@value #EXIT_DELEGATION_REFUSED} = delegation refused;
 * {@value #EXIT_PARENT_GONE} = the parent is gone.
 */
public final class IndexChildMain {
    public static final int EXIT_DELEGATION_REFUSED = 70;
    public static final int EXIT_PARENT_GONE = 71;
    static final int EXIT_USAGE = 64;

    private IndexChildMain() {
    }

    public static void main(String[] args) {
        // D5: first, before the lock or any index work. The server holds our stdin open until it has reaped us, so
        // EOF means the server is gone (or closed us), and a child must never outlive its server's job.
        watchParent(System.in);
        Arguments parsed = Arguments.parse(args);
        if (parsed == null) {
            System.err.println("usage: IndexChildMain --project-root <abs> --job-id <id> --result <abs> [--force]");
            System.exit(EXIT_USAGE);
            return;
        }
        System.exit(run(parsed));
    }

    static int run(Arguments args) {
        Optional<IndexWriterLock.LockHandle> delegated = new IndexWriterLock().acquireDelegated(args.projectRoot());
        if (delegated.isEmpty()) {
            System.err.println("index child: delegation refused (no server holds the writer lock, or another child "
                    + "holds the child lock)");
            return EXIT_DELEGATION_REFUSED;
        }
        try (IndexWriterLock.LockHandle owner = delegated.get()) {
            IndexChildResult result;
            try {
                RetrievalStatus status = RetrievalRuntimeFactory.localDefault().create(args.projectRoot())
                        .indexProjectOwned(args.projectRoot(), args.force(), owner);
                AsyncIndexingCoordinator.IndexResult indexResult = McpRetrievalFacade.indexResultOf(status);
                result = new IndexChildResult(args.jobId(), IndexChildResult.Outcome.COMPLETED,
                        indexResult.artifactGenerationId(), indexResult.graphGenerationId(), indexResult.diagnostics(),
                        indexResult.validationSummary(), indexResult.refreshSucceeded());
            } catch (IndexAttemptFailure failure) {
                result = attemptFailed(args, failure.diagnostics());
            } catch (RuntimeException failure) {
                failure.printStackTrace(System.err);
                result = attemptFailed(args, List.of(AsyncIndexingCoordinator.jobFailedDiagnostic(failure)));
            }
            result.write(args.result());
            return 0;
        }
    }

    private static IndexChildResult attemptFailed(Arguments args,
            List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics) {
        return new IndexChildResult(args.jobId(), IndexChildResult.Outcome.ATTEMPT_FAILED, null, null, diagnostics,
                null, false);
    }

    static void watchParent(InputStream stdin) {
        Thread watcher = new Thread(() -> {
            try {
                while (stdin.read() >= 0) {
                    // the server never writes; anything read is ignored
                }
            } catch (IOException ex) {
                // a broken pipe is the same news as EOF
            }
            Runtime.getRuntime().halt(EXIT_PARENT_GONE);
        }, "index-child-parent-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    record Arguments(Path projectRoot, String jobId, Path result, boolean force) {
        static Arguments parse(String[] args) {
            Path root = null;
            String jobId = null;
            Path result = null;
            boolean force = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--project-root" -> root = i + 1 < args.length ? Path.of(args[++i]) : null;
                    case "--job-id" -> jobId = i + 1 < args.length ? args[++i] : null;
                    case "--result" -> result = i + 1 < args.length ? Path.of(args[++i]) : null;
                    case "--force" -> force = true;
                    default -> {
                        return null;
                    }
                }
            }
            return root == null || jobId == null || result == null ? null
                    : new Arguments(root.toAbsolutePath().normalize(), jobId, result, force);
        }
    }
}
