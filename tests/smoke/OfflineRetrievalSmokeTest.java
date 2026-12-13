package smoke;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OfflineRetrievalSmokeTest {
    @Test
    void runtimeSourcesDoNotRequireHttpNetworkCalls() throws Exception {
        Path root = root();
        String service = Files.readString(root.resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java"));
        assertThat(service).doesNotContain("http://").doesNotContain("https://");
    }

    private Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-runtime/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
