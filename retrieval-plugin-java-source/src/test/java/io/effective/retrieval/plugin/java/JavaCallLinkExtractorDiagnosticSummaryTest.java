package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaCallLinkExtractorDiagnosticSummaryTest {
    @TempDir
    Path project;

    @Test
    void samplesFallbackDiagnosticsAndRecordsOmittedCount() throws IOException {
        writeFallbackFixture(120);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK))
                .hasSize(10)
                .extracting(Diagnostic::sourceLocation)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, 10)
                        .mapToObj(index -> "src/main/java/com/acme/NoisyCaller.java")
                        .toList());
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK, 10, 110, 120));
        assertThat(links).filteredOn(link -> link.targetId().equals("java.class:com.acme.Helper"))
                .hasSize(120);
    }

    @Test
    void retainsAllFallbackDiagnosticsWhenVolumeIsBelowSampleLimit() throws IOException {
        writeFallbackFixture(3);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK))
                .extracting(diagnostic -> diagnostic.details().get("call"))
                .containsExactly("missing0()", "missing1()", "missing2()");
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK, 3, 0, 3));
        assertThat(links).filteredOn(link -> link.targetId().equals("java.class:com.acme.Helper"))
                .hasSize(3);
    }

    @Test
    void preservesParseDiagnosticsAlongsideSampledFallbackDiagnostics() throws IOException {
        writeFallbackFixture(12);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Broken.java", """
                package com.acme;

                public class Broken {
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.PARSE_FAILURE))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/Broken.java");
                    assertThat(diagnostic.producer()).isEqualTo("java-source");
                });
        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK))
                .hasSize(10);
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK, 10, 2, 12));
    }

    @Test
    void samplesAmbiguousCallDiagnosticsAndRecordsOmittedCount() throws IOException {
        writeAmbiguousFixture(25);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE))
                .hasSize(10)
                .extracting(diagnostic -> diagnostic.details().get("call"))
                .containsExactlyElementsOf(IntStream.rangeClosed(0, 9)
                        .mapToObj(index -> "missing" + index + "()")
                        .toList());
        assertThat(context.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE, 10, 15, 25));
        assertThat(links).isEmpty();
    }

    @Test
    void samplesReceiverUnresolvedDiagnosticsAndRecordsOmittedCount() throws IOException {
        writeReceiverUnresolvedFixture(15);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .hasSize(10);
        assertThat(context.diagnosticSummaries()).contains(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED, 10, 5, 15));
        assertThat(links).filteredOn(link -> link.targetId().contains("consume")).isEmpty();
    }

    @Test
    void retainsAllExternalDependencyTargetDiagnosticsBelowSampleLimit() throws IOException {
        writeExternalFixture(4);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());

        new JavaCallLinkExtractor().extract(context);

        assertThat(context.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .hasSize(4)
                .allSatisfy(diagnostic -> assertThat(diagnostic.details()).containsEntry("classification", "external"));
        assertThat(context.diagnosticSummaries()).contains(
                new DiagnosticSummary(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET, 4, 0, 4));
    }

    private void writeReceiverUnresolvedFixture(int callCount) throws IOException {
        StringBuilder calls = new StringBuilder();
        for (int index = 0; index < callCount; index++) {
            calls.append("        produce").append(index).append("().consume();\n");
            calls.append("        Object o").append(index).append(" = produce").append(index).append("();\n");
        }
        StringBuilder producers = new StringBuilder();
        for (int index = 0; index < callCount; index++) {
            producers.append("    Object produce").append(index).append("() { return null; }\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/NoisyCaller.java", """
                package com.acme;

                public class NoisyCaller {
                    public void run() {
                """ + calls + """
                    }
                """ + producers + """
                }
                """);
    }

    private void writeExternalFixture(int callCount) throws IOException {
        StringBuilder calls = new StringBuilder();
        for (int index = 0; index < callCount; index++) {
            calls.append("        java.util.Collections.emptyList();\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/ExternalCaller.java", """
                package com.acme;

                public class ExternalCaller {
                    public void run() {
                """ + calls + """
                    }
                }
                """);
    }

    private void writeFallbackFixture(int callCount) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Helper.java", """
                package com.acme;

                public class Helper {
                    public Helper() {}
                }
                """);
        StringBuilder calls = new StringBuilder();
        for (int index = 0; index < callCount; index++) {
            calls.append("        helper.missing").append(index).append("();\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/NoisyCaller.java", """
                package com.acme;

                public class NoisyCaller {
                    private final Helper helper = new Helper();
                    public void run() {
                """ + calls + """
                    }
                }
                """);
    }

    private void writeAmbiguousFixture(int callCount) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/alpha/Shared.java", """
                package com.acme.alpha;

                public class Shared {
                    public void existing() {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/beta/Shared.java", """
                package com.acme.beta;

                public class Shared {
                    public void existing() {}
                }
                """);
        StringBuilder calls = new StringBuilder();
        for (int index = 0; index < callCount; index++) {
            calls.append("        shared.missing").append(index).append("();\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/AmbiguousCaller.java", """
                package com.acme;

                import com.acme.alpha.*;
                import com.acme.beta.*;

                public class AmbiguousCaller {
                    private Shared shared;
                    public void run() {
                """ + calls + """
                    }
                }
                """);
    }
}
