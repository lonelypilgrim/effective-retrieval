package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;

/**
 * Feature 532 (T010, FR-013): a reindex child that dies right after it opened a publication, the state a real child
 * leaves when it is killed while writing the new generation. It writes the same pending receipt the indexer writes
 * through the package-private {@link GenerationPublication#begin}, then halts without cleanup. Test-only, and in this
 * package only to reach that method.
 */
public final class HaltAfterPublicationBeginMain {
    private HaltAfterPublicationBeginMain() {
    }

    public static void main(String[] args) {
        Path root = Path.of(value(args, "--project-root"));
        GenerationPublication.State prior = GenerationPublication.inspect(root);
        GenerationPublication.begin(IndexingCoordinator.workspacePath(root), "gen-never-published",
                prior.generation());
        Runtime.getRuntime().halt(1);
    }

    private static String value(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        throw new IllegalArgumentException("missing " + name);
    }
}
