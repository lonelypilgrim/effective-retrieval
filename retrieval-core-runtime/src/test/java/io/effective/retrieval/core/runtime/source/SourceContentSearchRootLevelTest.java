package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 456 (FR-002, US1): {@link SourceContentSearchService#search} is documented "Never throws", but a
 * project whose only Java file is a default-package {@code Only.java} at the root failed inside source-root
 * detection with "path is required" (queue row 18, observed during 434's RED run). Its candidates come from
 * the include/exclude selection, not from source roots, so the file is searchable once detection stops
 * deriving a blank root.
 */
class SourceContentSearchRootLevelTest {

    @TempDir
    Path projectRoot;

    @Test
    void aRootLevelDefaultPackageFileIsSearchable() throws Exception {
        Files.writeString(projectRoot.resolve("Only.java"), "public class Only { void needle() {} }\n");

        SourceSearchResult result = new SourceContentSearchService()
                .search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::path, SourceHit::line)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Only.java", 1));
    }

    @Test
    void aRootLevelFileBesideAPackagedTreeIsSearchableToo() throws Exception {
        Files.writeString(projectRoot.resolve("Only.java"), "public class Only { void needle() {} }\n");
        Path nested = projectRoot.resolve("src/core/demo/Tool.java");
        Files.createDirectories(nested.getParent());
        Files.writeString(nested, "package demo;\npublic class Tool { void needle() {} }\n");

        SourceSearchResult result = new SourceContentSearchService()
                .search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::path)
                .containsExactly("Only.java", "src/core/demo/Tool.java");
    }
}
