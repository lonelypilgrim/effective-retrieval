package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.mcp.index.ChildFixtureMains;
import io.effective.retrieval.mcp.index.IndexChildMain;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.List;

/** Feature 532: separate-JVM fixtures for the parent-death (T020), one-writer (T021) and stdout (T023) tests. */
final class ChildProcessFixtureMains {
    private ChildProcessFixtureMains() {
    }

    /**
     * A "server": the real facade in child mode reindexes {@code args[0]} with the production {@link IndexChildMain}
     * under {@code -Xint} (slow on purpose), prints {@code child <pid>} once the child starts, then exits when its
     * stdin reaches EOF.
     */
    static final class ParentDeathServerMain {
        public static void main(String[] args) throws Exception {
            McpRetrievalFacade facade = McpRetrievalFacade.withChildLauncher(ChildTestSupport.FACTORY,
                    ChildTestSupport.launcher(IndexChildMain.class, 600, List.of("-Xint"), handle -> {
                        System.out.println("child " + handle.pid());
                        System.out.flush();
                    }));
            facade.indexProject(Path.of(args[0]), false, 300);
            System.in.transferTo(OutputStream.nullOutputStream());
            System.exit(0);
        }
    }

    /** A third writer taking the CLI path: prints {@code busy} or {@code free}. */
    static final class WriterProbeMain {
        public static void main(String[] args) {
            try (IndexWriterLock.LockHandle handle =
                    new IndexWriterLock().tryAcquireForIndex(Path.of(args[0])).orElse(null)) {
                System.out.println(handle == null ? "busy" : "free");
            }
        }
    }

    /** A real {@code serve} over this JVM's stdio, child mode, whose child writes 10 KiB to stdout and stderr. */
    static final class NoisyChildServeMain {
        public static void main(String[] args) {
            McpRetrievalFacade facade = McpRetrievalFacade.withChildLauncher(ChildTestSupport.FACTORY,
                    ChildTestSupport.launcher(ChildFixtureMains.NoisyMain.class, 60, List.of(), handle -> { }));
            System.exit(McpServerMain.serve(System.in, System.out, System.err,
                    McpServerMain.gatewayForTier(true, facade, ChildTestSupport.FACTORY)));
        }
    }
}
