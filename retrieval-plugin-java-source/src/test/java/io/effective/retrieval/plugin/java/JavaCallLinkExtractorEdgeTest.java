package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaCallLinkExtractorEdgeTest {
    @TempDir
    Path project;

    @Test
    void ignoresCommentsStringsImportsDeclarationsVariablesJdkAndExternalCalls() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target {
                    public String load(String id) { return id; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Noise.java", """
                package com.acme;
                import java.util.List;
                import org.slf4j.Logger;
                public class Noise {
                    private String load = "target.load(id)";
                    public void noProjectCall(String id, Logger logger) {
                        // target.load(id)
                        List.of(id).toString();
                        logger.info(id);
                        String variableNameLooksLikeCall = "Target.load";
                    }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile,
                JavaCallLinkTestFixtures.artifacts(project, profile).artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK);
    }

    @Test
    void isolatesParseFailuresAndStillExtractsValidFiles() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target {
                    public void ping() {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() {
                        target.ping();
                    }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Broken.java", """
                package com.acme;
                class Broken {
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult artifacts = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, artifacts.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(links).extracting(Link::targetId).containsExactly(
                "java.method:com.acme.Target#ping()");
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JavaExtractionDiagnosticCodes.PARSE_FAILURE);
        assertThat(context.diagnostics().getFirst().details())
                .containsEntry("legacyCode", "java.parse_failure");
    }

    @Test
    void respectsNonStandardSourceRootsAndEmptyProjects() throws IOException {
        ProjectProfile emptyProfile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("legacy/src")));

        JavaSourceExtractionResult emptyArtifacts = JavaCallLinkTestFixtures.artifacts(project, emptyProfile);
        LinkContext emptyContext = JavaCallLinkTestFixtures.linkContext(emptyProfile, emptyArtifacts.artifacts());

        assertThat(new JavaCallLinkExtractor().extract(emptyContext)).isEmpty();
        assertThat(emptyContext.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(emptyContext.diagnostics().getFirst().details())
                .containsEntry("legacyCode", "java.source_root_missing");

        JavaCallLinkTestFixtures.write(project, "legacy/src/com/acme/Target.java", """
                package com.acme;
                public class Target { public void ping() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "legacy/src/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.ping(); }
                }
                """);
        JavaSourceExtractionResult customArtifacts = JavaCallLinkTestFixtures.artifacts(project, emptyProfile);
        LinkContext customContext = JavaCallLinkTestFixtures.linkContext(emptyProfile, customArtifacts.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(customContext);

        assertThat(customContext.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::targetId).containsExactly(
                "java.method:com.acme.Target#ping()");
        assertThat(links.getFirst().evidence().getFirst().sourcePath()).isEqualTo("legacy/src/com/acme/Caller.java");
    }
}
