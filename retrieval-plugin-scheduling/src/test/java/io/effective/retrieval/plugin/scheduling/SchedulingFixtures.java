package io.effective.retrieval.plugin.scheduling;

import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the on-disk {@code src/test/resources/fixtures/<name>} root for the plugin's fixture tests. */
final class SchedulingFixtures {

    private SchedulingFixtures() {
    }

    static Path root(String name) {
        Path current = Path.of("").toAbsolutePath();
        while (current != null
                && !Files.exists(current.resolve("retrieval-plugin-scheduling/pom.xml"))
                && !Files.exists(current.resolve("src/test/resources/fixtures"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate the scheduling plugin module root");
        }
        Path moduleRoot = Files.exists(current.resolve("retrieval-plugin-scheduling/pom.xml"))
                ? current.resolve("retrieval-plugin-scheduling")
                : current;
        Path fixture = moduleRoot.resolve("src/test/resources/fixtures").resolve(name);
        if (!Files.exists(fixture)) {
            throw new IllegalStateException("Missing fixture: " + fixture);
        }
        return fixture;
    }
}
