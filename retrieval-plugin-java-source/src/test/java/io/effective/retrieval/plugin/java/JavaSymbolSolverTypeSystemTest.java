package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.github.javaparser.ParserConfiguration.LanguageLevel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 089 — deeper type-system coverage: multi-level inheritance, interface default methods,
 * generic methods (vs generic classes), record receivers, overload tie-break by FQN-vs-simple param
 * comparison, and method references / lambdas not producing spurious links. Plus a direct unit test of
 * the {@link JavaSymbolSolverCallResolver#parserConfiguration} factory.
 */
class JavaSymbolSolverTypeSystemTest {

    private List<Link> index(Path project) throws IOException {
        Map<String, List<String>> sourceRoots = Map.of("java", List.of("src/main/java"));
        // CG4 (Feature 276, T006/SC-003): pin java-parse.languageLevel to 17 so these existing SS-lane
        // regression fixtures provably parse at level 17 (the pre-CG4 hardcode), NOT the CI host JDK. Their
        // already-pinned expected ids/diagnostics below are the byte-identity oracle — pinning the level
        // prevents a host-JDK lift from masking resolution drift.
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-source", Map.of("symbolSolver", true),
                        "java-parse", Map.of("languageLevel", "17")),
                List.of(), sourceRoots, "gen");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(context);
    }

    private Link methodLink(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith(sourceSuffix))
                .findFirst().orElseThrow(() -> new AssertionError("No method link from " + sourceSuffix
                        + " in " + links.stream().map(Link::targetId).toList()));
    }

    @ParameterizedTest
    @EnumSource(value = LanguageLevel.class, names = {"JAVA_17", "JAVA_21", "JAVA_25"})
    void parserConfigurationUsesPassedLanguageLevel(LanguageLevel level) {
        // CG4 (Feature 276, AC2/FR-001/FR-003): the factory's parse level is the CALLER-supplied level,
        // not a hardcoded JAVA_17. Asserts the EXACT enum across the floor/lifted/latest cases.
        var config = JavaSymbolSolverCallResolver.parserConfiguration(List.of(), List.of(), level);
        assertThat(config.getLanguageLevel()).isEqualTo(level);
        assertThat(config.getSymbolResolver()).isPresent();
    }

    @Test
    void parserConfigurationToleratesMissingJarPath(@TempDir Path tmp) {
        // A non-existent jar path must not throw when building the solver (best-effort skip). Behavior
        // unchanged by CG4 — the new level arg is threaded through (JAVA_21) and the resolver stays present.
        Path missingJar = tmp.resolve("nope.jar");
        var config = JavaSymbolSolverCallResolver.parserConfiguration(
                List.of(), List.of(missingJar), LanguageLevel.JAVA_21);
        assertThat(config.getSymbolResolver()).isPresent();
        assertThat(config.getLanguageLevel()).isEqualTo(LanguageLevel.JAVA_21);
    }

    @Test
    void multiLevelInheritedMethodResolvesToTopDeclarer(@TempDir Path project) throws IOException {
        w(project, "Grand.java", "package p;\npublic class Grand { public String origin(){ return \"g\"; } }\n");
        w(project, "Parent.java", "package p;\npublic class Parent extends Grand {}\n");
        w(project, "Child.java", "package p;\npublic class Child extends Parent {}\n");
        w(project, "User.java", "package p;\npublic class User {\n"
                + " private final Child child = new Child();\n"
                + " public String u(){ return child.origin(); } }\n");
        List<Link> links = index(project);
        assertThat(methodLink(links, "User#u()").targetId()).isEqualTo("java.method:p.Grand#origin()");
    }

    @Test
    void interfaceDefaultMethodResolvesToInterfaceDeclarer(@TempDir Path project) throws IOException {
        // Single implementor + a DEFAULT method on the interface. 064 redirect only fires when the
        // implementor declares the method; a default method lives on the interface, so the target is the
        // interface declarer (no impl override exists).
        w(project, "Greeter.java", "package p;\npublic interface Greeter { default String hi(){ return \"hi\"; } }\n");
        w(project, "Eng.java", "package p;\npublic class Eng implements Greeter {}\n");
        w(project, "User.java", "package p;\npublic class User {\n"
                + " private final Greeter g = new Eng();\n"
                + " public String u(){ return g.hi(); } }\n");
        List<Link> links = index(project);
        assertThat(methodLink(links, "User#u()").targetId()).isEqualTo("java.method:p.Greeter#hi()");
    }

    @Test
    void genericMethodResolvesToDeclaredSignature(@TempDir Path project) throws IOException {
        w(project, "Wrapper.java", "package p;\npublic class Wrapper { public <X> X identity(X x){ return x; } }\n");
        w(project, "User.java", "package p;\npublic class User {\n"
                + " private final Wrapper w = new Wrapper();\n"
                + " public String u(){ return w.identity(\"a\"); } }\n");
        List<Link> links = index(project);
        assertThat(methodLink(links, "User#u()").targetId()).isEqualTo("java.method:p.Wrapper#identity(X)");
    }

    @Test
    void recordReceiverMethodResolves(@TempDir Path project) throws IOException {
        w(project, "Pt.java", "package p;\npublic record Pt(int x, int y) { public int sum(){ return x + y; } }\n");
        w(project, "User.java", "package p;\npublic class User {\n"
                + " public int u(){ Pt pt = new Pt(1, 2); return pt.sum(); } }\n");
        List<Link> links = index(project);
        assertThat(methodLink(links, "User#u()").targetId()).isEqualTo("java.method:p.Pt#sum()");
    }

    @Test
    void overloadTieBreakByParameterTypeAcrossPackages(@TempDir Path project) throws IOException {
        w(project, "Money.java", "package p.model;\npublic class Money {}\n");
        w(project, "Acct.java", "package p;\nimport p.model.Money;\npublic class Acct {\n"
                + " public void add(int n){} public void add(Money m){} }\n");
        w(project, "User.java", "package p;\nimport p.model.Money;\npublic class User {\n"
                + " private final Acct acct = new Acct();\n"
                + " public void u(){ acct.add(new Money()); } }\n");
        List<Link> links = index(project);
        // The solver picks add(Money); the project id stores the source-written simple name "Money".
        assertThat(methodLink(links, "User#u()").targetId()).isEqualTo("java.method:p.Acct#add(Money)");
    }

    @Test
    void superCallResolvesToSuperclassMethod(@TempDir Path project) throws IOException {
        w(project, "Base.java", "package p;\npublic class Base { public String describe(){ return \"b\"; } }\n");
        w(project, "Derived.java", "package p;\npublic class Derived extends Base {\n"
                + " public String describe(){ return super.describe() + \"d\"; } }\n");
        List<Link> links = index(project);
        boolean superCall = links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith("Derived#describe()")
                        && l.targetId().equals("java.method:p.Base#describe()"));
        assertThat(superCall).isTrue();
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
