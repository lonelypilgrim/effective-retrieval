package io.effective.retrieval.distribution;

import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the shipped launcher for both runtime tests and private documentation checks. */
final class DistributionTestRepository {

    private DistributionTestRepository() {
    }

    static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("index.sh"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new AssertionError("repository root not found: no ancestor of " + Path.of("").toAbsolutePath()
                    + " contains index.sh (repository-dependent tests cannot be skipped)");
        }
        return dir;
    }

}
