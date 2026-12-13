package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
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

class JavaCallReceiverHonestyTest {
    @TempDir
    Path project;

    private List<Diagnostic> honesty(LinkContext context) {
        return context.diagnostics().stream()
                .filter(diagnostic -> diagnostic.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED)
                        || diagnostic.code().equals(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .toList();
    }

    private LinkContext run(List<Link> sink) {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        sink.addAll(new JavaCallLinkExtractor().extract(context));
        return context;
    }

    @Test
    void chainedNonNameReceiverEmitsProjectLocalReceiverUnresolvedDiagnosticAndNoLink() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run() {
                        produce().consume();
                    }
                    Object produce() { return null; }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        // produce() resolves against the enclosing type (no scope) -> a link; consume() has a
        // chained non-NameExpr receiver -> honesty diagnostic, no link.
        assertThat(links).extracting(Link::targetId)
                .containsExactly("java.method:com.acme.Caller#produce()");
        assertThat(honesty(context)).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(diagnostic.producer()).isEqualTo("java-source");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/Caller.java");
            assertThat(diagnostic.details()).containsEntry("classification", "project-local");
            assertThat(diagnostic.details()).containsEntry("receiver", "produce()");
            assertThat(diagnostic.details()).containsEntry("call", "consume()");
            assertThat(diagnostic.details()).containsEntry("candidates", List.of());
            assertThat(diagnostic.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.lineStart()).isEqualTo(4);
                assertThat(evidence.lineEnd()).isEqualTo(4);
            });
            assertThat(diagnostic.recommendedAction()).isNotBlank();
        });
    }

    @Test
    void castReceiverThatCannotBeInferredEmitsProjectLocalReceiverUnresolvedAndNoLink() throws IOException {
        // A cast/enclosed receiver is a non-NameExpr expression the extractor cannot type -> early-drop
        // point -> honesty diagnostic. (Note: a `var`-typed local does NOT reach this point because the
        // extractor records its declared type text "var" as a non-empty scopeType; that path is the
        // resolver's ignoredExternal, out of scope per FR-011.)
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run(Object obj) {
                        ((Helper) obj).go();
                    }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).isEmpty();
        assertThat(honesty(context)).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
            assertThat(diagnostic.details()).containsEntry("classification", "project-local");
            assertThat(diagnostic.details()).containsEntry("receiver", "((Helper) obj)");
            assertThat(diagnostic.details()).containsEntry("call", "go()");
        });
    }

    @Test
    void fullyQualifiedExternalReceiverEmitsExternalDependencyTargetNotReceiverUnresolved() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run() {
                        java.util.Collections.emptyList();
                    }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).isEmpty();
        assertThat(honesty(context)).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET);
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(diagnostic.details()).containsEntry("classification", "external");
            assertThat(diagnostic.details()).containsEntry("receiver", "java.util.Collections");
            assertThat(diagnostic.details()).containsEntry("call", "emptyList()");
        });
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
    }

    @Test
    void importedExternalSimpleNameReceiverClassifiesExternalViaImportMap() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                import java.util.List;
                public class Caller {
                    public void run(String id) {
                        List.of(id).toString();
                    }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).isEmpty();
        // List.of(id) -> static receiver `List` imported as java.util.List (external);
        // .toString() on the chained result -> project-local default. Both are now honest, not silent.
        assertThat(honesty(context)).extracting(Diagnostic::code).containsExactlyInAnyOrder(
                JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET,
                JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
    }

    @Test
    void bareUnknownReceiverDefaultsToProjectLocalReceiverUnresolved() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run() {
                        mystery.go();
                    }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).isEmpty();
        assertThat(honesty(context)).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
            assertThat(diagnostic.details()).containsEntry("classification", "project-local");
            assertThat(diagnostic.details()).containsEntry("receiver", "mystery");
        });
    }

    @Test
    void unqualifiedCallStillResolvesAgainstEnclosingTypeWithoutHonestyDiagnostic() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run() {
                        helper();
                    }
                    void helper() {}
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).extracting(Link::targetId)
                .containsExactly("java.method:com.acme.Caller#helper()");
        assertThat(honesty(context)).isEmpty();
    }

    @Test
    void fieldParameterAndLocalVarTypedReceiversResolveWithoutHonestyDiagnostic() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target {
                    public void ping() {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target fieldTarget;
                    public void viaField() { fieldTarget.ping(); }
                    public void viaParam(Target paramTarget) { paramTarget.ping(); }
                    public void viaLocal(Target localTarget) {
                        localTarget.ping();
                    }
                }
                """);

        List<Link> links = new java.util.ArrayList<>();
        LinkContext context = run(links);

        assertThat(links).extracting(Link::targetId)
                .containsExactly("java.method:com.acme.Target#ping()",
                        "java.method:com.acme.Target#ping()",
                        "java.method:com.acme.Target#ping()");
        assertThat(honesty(context)).isEmpty();
    }

    @Test
    void receiverUnresolvedDiagnosticsAreDeterministicAcrossRuns() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void run() {
                        produce().consume();
                        mystery.go();
                    }
                    Object produce() { return null; }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);

        LinkContext first = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        new JavaCallLinkExtractor().extract(first);
        LinkContext second = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        new JavaCallLinkExtractor().extract(second);

        assertThat(honesty(first).stream().map(d -> d.code() + "|" + d.details()).toList())
                .isEqualTo(honesty(second).stream().map(d -> d.code() + "|" + d.details()).toList());
        assertThat(honesty(first)).extracting(Diagnostic::code).containsExactly(
                JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED);
    }
}
