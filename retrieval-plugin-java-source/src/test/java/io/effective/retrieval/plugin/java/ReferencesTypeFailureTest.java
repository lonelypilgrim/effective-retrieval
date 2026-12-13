package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (diff gate): a file whose extraction throws loses its resolution keys, and its links when the throw
 * comes before they are kept, so the run reports it as one WARN rather than indexing silently.
 */
class ReferencesTypeFailureTest {

    private static final String GOOD = "package u;\n\nimport t.Target;\n\npublic class Good {\n    Target held;\n}\n";

    private static final String BAD = "package u;\n\nimport t.Target;\n\npublic class Bad {\n    Target held;\n}\n";

    @Test
    void aFileWhoseExtractionThrowsIsReportedAsOneWarning(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.onWithContext(project,
                (profile, artifacts) -> new LinkContext(profile, query -> null, artifacts,
                        LinkExtractionScope.PROJECT_WIDE) {
                    @Override
                    public void recordResolutionKeys(String file, Set<String> keys) {
                        if (file.endsWith("u/Bad.java")) {
                            throw new IllegalStateException("injected");
                        }
                        super.recordResolutionKeys(file, keys);
                    }
                },
                "u/Good.java", GOOD,
                "u/Bad.java", BAD);

        Diagnostic diagnostic = result.diagnostic(JavaTypeReferenceLinkExtractor.EXTRACTION_FAILURE).orElseThrow();
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.details()).containsOnlyKeys("count", "samples")
                .containsEntry("count", 1)
                .containsEntry("samples", List.of(Map.of("path", "src/main/java/u/Bad.java",
                        "error", "IllegalStateException")));
        assertThat(result.keys("u/Good.java")).contains("type:t.Target");
        assertThat(result.keys("u/Bad.java")).isEmpty();
    }

    @Test
    void aCleanRunEmitsNoFailureDiagnostic(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project, "u/Good.java", GOOD);

        assertThat(result.lines()).containsExactly("java.class:u.Good -> java.class:t.Target "
                + "[field, import-used] n=2 EXACT @6 m=[java.field:u.Good#held] leaf");
        assertThat(result.diagnostic(JavaTypeReferenceLinkExtractor.EXTRACTION_FAILURE)).isEmpty();
    }
}
