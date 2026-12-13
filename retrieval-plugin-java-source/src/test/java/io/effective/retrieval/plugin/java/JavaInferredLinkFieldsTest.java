package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaInferredLinkFieldsTest {
    @TempDir
    Path project;

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    @Test
    void exactMemberLinkCarriesUniformHonestyFields() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target { public void ping() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.ping(); }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Target#ping()");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "exact-member")
                .containsEntry("targetPrecision", "exact-member")
                .containsEntry("resolutionReason", "unique project-local method")
                .containsEntry("candidateCount", 1)
                .containsEntry("candidateIds", List.of("java.method:com.acme.Target#ping()"));
    }

    @Test
    void constructorExactMemberLinkCarriesUniformHonestyFields() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target { public Target() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void make() { new Target(); }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#make()", "java.constructor:com.acme.Target#<init>()");

        assertThat(link.fields())
                .containsEntry("callKind", "constructor")
                .containsEntry("resolutionStrategy", "exact-member")
                .containsEntry("candidateCount", 1)
                .containsEntry("candidateIds", List.of("java.constructor:com.acme.Target#<init>()"));
    }

    @Test
    void singleImplementorInterfaceLinkCarriesUniformHonestyFields() throws IOException {
        // CG2 (Feature 274, FR-004): the single-implementor redirect is retired, so the `calls` edge now
        // attaches to the INTERFACE method (static target = `java.method:com.acme.Foo#bar()`) rather than
        // the implementor's method. The uniform-honesty-fields contract still holds on the static-target
        // edge; the `single-implementor-interface` strategy marker is replaced by the ordinary
        // `exact-member` strategy (the interface method is the unique member on the receiver type).
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Foo.java", """
                package com.acme;
                public interface Foo { void bar(); }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/FooImpl.java", """
                package com.acme;
                public class FooImpl implements Foo {
                    public void bar() {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Foo foo;
                    public void call() { foo.bar(); }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Foo#bar()");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "exact-member")
                .containsEntry("candidateCount", 1)
                .containsEntry("candidateIds", List.of("java.method:com.acme.Foo#bar()"));
    }

    @Test
    void declaringClassFallbackWithAmbiguousMembersReportsCandidateCountAndIds() throws IOException {
        // Two same-name same-arity overloads -> ambiguous member -> declaring-class fallback.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target {
                    public void same(String a) {}
                    public void same(Integer a) {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.same(value()); }
                    Object value() { return null; }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.class:com.acme.Target");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "declaring-class-fallback")
                .containsEntry("candidateCount", 2)
                .containsEntry("candidateIds", List.of(
                        "java.method:com.acme.Target#same(Integer)",
                        "java.method:com.acme.Target#same(String)"));
    }

    @Test
    void declaringClassFallbackWithNoMemberCandidatesReportsZeroCount() throws IOException {
        // Method name does not exist on the project-local type -> fallback to declaring class, 0 candidates.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java", """
                package com.acme;
                public class Target { public void ping() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.missing(); }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.class:com.acme.Target");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "declaring-class-fallback")
                .containsEntry("candidateCount", 0)
                .containsEntry("candidateIds", List.of());
    }

    @Test
    void candidateIdsOmittedWhenCandidateCountExceedsCap() throws IOException {
        // 9 same-name same-arity overloads -> ambiguous fallback, count=9 > cap(8) -> ids empty.
        StringBuilder members = new StringBuilder();
        String[] paramTypes = {"String", "Integer", "Long", "Double", "Float", "Short", "Byte", "Character", "Boolean"};
        for (String t : paramTypes) {
            members.append("    public void same(").append(t).append(" a) {}\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java",
                "package com.acme;\npublic class Target {\n" + members + "}\n");
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.same(value()); }
                    Object value() { return null; }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.class:com.acme.Target");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "declaring-class-fallback")
                .containsEntry("candidateCount", 9)
                .containsEntry("candidateIds", List.of());
    }

    @Test
    void candidateIdsPresentAtExactlyCapBoundary() throws IOException {
        // Exactly 8 same-name same-arity overloads -> count=8 == cap -> ids present (8).
        String[] paramTypes = {"String", "Integer", "Long", "Double", "Float", "Short", "Byte", "Character"};
        StringBuilder members = new StringBuilder();
        for (String t : paramTypes) {
            members.append("    public void same(").append(t).append(" a) {}\n");
        }
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Target.java",
                "package com.acme;\npublic class Target {\n" + members + "}\n");
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Target target;
                    public void call() { target.same(value()); }
                    Object value() { return null; }
                }
                """);

        Link link = JavaCallLinkTestFixtures.link(run(),
                "java.method:com.acme.Caller#call()", "java.class:com.acme.Target");

        assertThat(link.fields())
                .containsEntry("resolutionStrategy", "declaring-class-fallback")
                .containsEntry("candidateCount", 8);
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) link.fields().get("candidateIds");
        assertThat(ids).hasSize(8)
                .contains("java.method:com.acme.Target#same(String)",
                        "java.method:com.acme.Target#same(Byte)")
                .isSorted();
    }

    @Test
    void descriptorDeclaresNewHonestyDiagnosticCodes() {
        assertThat(new JavaSourceRetrievalPlugin().descriptor().diagnostics())
                .contains(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                        JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET);
    }
}
