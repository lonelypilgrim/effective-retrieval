package io.effective.retrieval.plugin.java;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.expr.MethodCallExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SelfTypeOverloadTest {
    @TempDir Path project;

    private static final String MAIN = "src/main/java/";
    private static final String TARGET = "java.method:p.Cell#holds(Cell)";
    private static final String BROAD = "java.method:p.Cell#holds(Object)";
    private static final String OWNER = """
            package p;
            public class Cell {
                public boolean holds(Cell value) { return true; }
                public boolean holds(Object value) { return false; }
            }
            """;
    private static final String CALLER = """
            package p;
            class Probe {
                void demand(boolean value) {}
                void run() {
                    final Cell a = new Cell();
                    final Cell b = new Cell();
                    demand(a.holds(b));
                }
            }
            """;

    private void write(String file, String text) throws IOException {
        JavaCallLinkTestFixtures.write(project, MAIN + file, text);
    }

    private List<Artifact> extract(String type, String caller) throws IOException {
        write("p/Cell.java", type);
        write("p/Probe.java", caller);
        return JavaCallLinkTestFixtures.artifacts(project, profile()).artifacts();
    }

    private io.effective.retrieval.core.api.model.ProjectProfile profile() {
        return JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
    }

    private List<Link> calls(String type, String caller) throws IOException {
        var context = JavaCallLinkTestFixtures.linkContext(profile(), extract(type, caller));
        return new JavaCallLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("calls") && link.sourceId().endsWith("#run()"))
                .filter(link -> "method".equals(link.fields().get("callKind")))
                .filter(link -> link.targetId().equals("java.class:p.Cell") || link.targetId().contains("#holds("))
                .toList();
    }

    @Test
    void exactSelfIsTheOnlySelectedOverload() throws IOException {
        assertThat(calls(OWNER, CALLER)).singleElement().satisfies(edge -> {
            assertThat(edge.sourceId()).isEqualTo("java.method:p.Probe#run()");
            assertThat(edge.targetId()).isEqualTo(TARGET);
            assertThat(edge.id()).isEqualTo("java.method:p.Probe#run():calls:" + TARGET + ":L7");
            assertThat(edge.producer()).isEqualTo("java-source");
            assertThat(edge.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(edge.fields()).containsEntry("candidateIds", List.of(TARGET))
                    .containsEntry("invocationForm", "direct")
                    .containsEntry("candidateCount", 1)
                    .containsEntry("targetResolution", "must")
                    .containsEntry("targetPrecision", "exact-member");
            assertThat(edge.evidence()).singleElement().satisfies(site -> {
                assertThat(site.sourcePath()).isEqualTo(MAIN + "p/Probe.java");
                assertThat(site.lineStart()).isEqualTo(7);
                assertThat(site.lineEnd()).isEqualTo(7);
                assertThat(site.confidence()).isEqualTo(Confidence.INFERRED);
            });
        });
    }

    @Test
    void declarationOrderAndWrapperNameAreImmaterial() throws IOException {
        String reverse = OWNER.replace("Cell value", "TEMP").replace("Object value", "Cell value")
                .replace("TEMP", "Object value");
        var direct = CALLER.replace("demand(a.holds(b))", "b.holds(a)");
        assertThat(calls(reverse, direct)).extracting(Link::targetId).containsExactly(TARGET);
        assertThat(calls(OWNER, CALLER.replace("demand", "recordResult")))
                .extracting(Link::targetId).containsExactly(TARGET);
        String renamed = CALLER.replace("holds", "accept");
        var ctx = JavaCallLinkTestFixtures.linkContext(profile(), extract(OWNER.replace("holds", "accept"), renamed));
        assertThat(new JavaCallLinkExtractor().extract(ctx)).extracting(Link::targetId)
                .contains("java.method:p.Cell#accept(Cell)").doesNotContain("java.method:p.Cell#accept(Object)");
    }

    private void fallback(String type, String caller) throws IOException {
        assertThat(calls(type, caller)).as("%s%n%s", type, caller).singleElement().satisfies(edge -> {
            assertThat(edge.targetId()).isEqualTo("java.class:p.Cell");
            assertThat(edge.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(edge.fields()).containsEntry("targetPrecision", "declaring-class-fallback")
                    .containsEntry("targetResolution", "may");
        });
    }

    @Test
    void noPromotionFromUntypedOrDifferentArgument() throws IOException {
        for (String argument : List.of("a", "null", "new Cell()", "(Object)b", "(Cell)b")) {
            fallback(OWNER, CALLER.replace("holds(b)", "holds(" + argument + ")"));
        }
        fallback(OWNER, CALLER.replace("Cell b", "Object b"));
        fallback(OWNER, CALLER.replace("final Cell b", "Cell b"));
        fallback(OWNER, CALLER.replace("final Cell a", "Cell a"));
        fallback(OWNER, CALLER.replace("Cell b", "var b"));
        fallback(OWNER, CALLER.replace("Cell b = new Cell()", "Cell b = null"));
        fallback(OWNER, CALLER.replace("Cell b = new Cell()", "Cell b = new Cell() {}"));
        fallback(OWNER, CALLER.replace("Cell b = new Cell()", "Cell b = new Derived()"));
        fallback(OWNER, CALLER.replace("Cell b", "p.Cell b"));
    }

    @Test
    void rejectUnprovenLexicalScope() throws IOException {
        for (String prefix : List.of("int n = 0;", "if (true) return;")) {
            fallback(OWNER, CALLER.replace("final Cell a", prefix + " final Cell a"));
        }
        for (String header : List.of("Probe<T>", "Probe extends Base", "Probe implements I")) {
            fallback(OWNER, CALLER.replace("class Probe", "class " + header));
        }
        fallback(OWNER, CALLER.replace("void run()", "<Cell> void run()"));
        for (String shadow : List.of(CALLER.replace("class Probe {", "class Probe { class Cell {}"),
                CALLER.replace("final Cell a", "class Cell {} final Cell a"),
                CALLER.replace("holds(b)", "holds(b.copy())"))) {
            assertThat(calls(OWNER, shadow)).extracting(Link::targetId).doesNotContain(TARGET, BROAD);
        }
        fallback(OWNER, CALLER.replace("demand(a.holds(b))", "if (true) demand(a.holds(b))"));
        fallback(OWNER, CALLER.replace("demand(a.holds(b))", "this.demand(a.holds(b))"));
        fallback(OWNER, CALLER.replace("demand(a.holds(b))", "demand(a.holds(b), 1)"));
        fallback(OWNER, CALLER.replace("demand(a.holds(b))", "demand(a.holds(b)); demand(true)"));
        fallback(OWNER, CALLER.replace("a.holds(b)", "a.<Cell>holds(b)"));
    }

    @Test
    void uncertainSignaturesStayOnClass() throws IOException {
        for (String change : List.of("private boolean", "protected boolean", "boolean",
                "public static boolean", "public <T> boolean", "public <Cell> boolean")) {
            fallback(OWNER.replace("public boolean holds(Cell", change + " holds(Cell"), CALLER);
        }
        fallback(OWNER.replace("Object value", "String value"), CALLER);
        fallback(OWNER.replace("Cell value", "Cell... value"), CALLER);
        fallback(OWNER.replace("Cell value", "Cell[] value"), CALLER);
        fallback(OWNER.replace("class Cell", "class Cell<T>"), CALLER);
        fallback(OWNER.replace("public class", "class"), CALLER);
        fallback(OWNER.replace("public class Cell {",
                "public class Cell { public boolean holds(String x) {return true;}"), CALLER);
    }

    @Test
    void rejectUnprovenImportsAndIndexedObject() throws IOException {
        for (String directive : List.of("import static other.Types.Cell;", "import static other.Types.*;",
                "import other.*;")) {
            fallback(OWNER, CALLER.replace("package p;", "package p; " + directive));
        }
        fallback(OWNER.replace("package p;", "package p; import other.Object;"), CALLER);
        write("p/Object.java", "package p; public class Object {}");
        fallback(OWNER, CALLER);
    }

    @Test
    void conflictingOwnerNeverGainsAnExactMember() throws IOException {
        write("p/Duplicate.java", "package p; class Cell {}");
        assertThat(calls(OWNER, CALLER)).extracting(Link::targetId).doesNotContain(TARGET, BROAD);
    }

    private HashSet<String> probes(List<Artifact> artifacts) {
        var resolver = new JavaCallResolver(JavaCallProjectIndex.from(artifacts));
        var context = new JavaCallResolver.FileContext("p", Map.of(), List.of(), "p.Probe");
        var request = new JavaCallResolver.MethodRequest("java.method:p.Probe#run()", "p.Probe",
                Optional.of("Cell"), "a", "holds", 1, context, MAIN + "p/Probe.java", "a.holds(b)",
                "test-generation", Optional.of(7), Optional.of(7));
        var call = new JavaParser().parse(CALLER).getResult().orElseThrow()
                .findFirst(MethodCallExpr.class, c -> c.getNameAsString().equals("holds")).orElseThrow();
        var seen = new HashSet<String>();
        resolver.resolveMethod(request, seen::add, call);
        return seen;
    }

    private HashSet<String> derives(List<Artifact> artifacts) {
        var keys = new HashSet<String>();
        for (var artifact : artifacts) keys.addAll(JavaResolutionKeys.keysAffectedBy(artifact));
        return keys;
    }

    @Test
    void arityPreservingEditsInvalidateSuccessfulAndFailedLookups() throws IOException {
        var good = extract(OWNER, CALLER);
        var captured = probes(good);
        assertThat(captured).contains("simpleName:Object");
        for (String edit : List.of(OWNER.replace("public class", "class"),
                OWNER.replace("class Cell", "class Cell<X>"),
                OWNER.replace("public boolean holds(Cell", "private boolean holds(Cell"),
                OWNER.replace("public boolean holds(Object", "public static boolean holds(Object"),
                OWNER.replace("Object value", "String value"),
                OWNER.replace("public boolean holds(Cell", "public <X> boolean holds(Cell"))) {
            var bad = extract(edit, CALLER);
            var removed = derives(good);
            removed.removeAll(derives(bad));
            assertThat(removed).as(edit).isNotEmpty();
            assertThat(captured).as(edit).containsAnyElementsOf(removed);
            assertThat(probes(bad)).as(edit).containsAnyElementsOf(removed);
        }
    }

    @Test
    void editsToDeclarationImportsAndObjectAreObservable() throws IOException {
        var good = extract(OWNER, CALLER);
        var ownerKey = "self-type:java.class:p.Cell";
        var goodKeys = derives(good);
        var captured = probes(good);
        assertThat(goodKeys).contains(ownerKey, "self-type:" + TARGET, "self-type:" + BROAD);
        assertThat(captured).contains(ownerKey, "self-type:" + TARGET, "self-type:" + BROAD);
        assertThat(captured).contains("simpleName:Object", "simpleName:Cell");
        for (String directive : List.of("import other.Object;", "import static other.Types.Object;",
                "import other.*;")) {
            var changed = extract(OWNER.replace("package p;", "package p; " + directive), CALLER);
            assertThat(derives(changed)).doesNotContain(ownerKey);
            assertThat(probes(changed)).contains(ownerKey);
        }
        write("p/Object.java", "package p; public class Object {}");
        var shadow = extract(OWNER, CALLER);
        assertThat(derives(shadow)).contains("simpleName:Object");
        assertThat(probes(shadow)).contains("simpleName:Object");
        assertThat(goodKeys).doesNotContain("simpleName:Object");
    }

    @Test
    void sameArityChangeKeepsTheOriginalCandidateEvidenceOnRefusal() throws IOException {
        String hidden = OWNER.replace("public boolean holds(Cell", "private boolean holds(Cell");
        var edge = calls(hidden, CALLER).getFirst();
        assertThat(edge.targetId()).isEqualTo("java.class:p.Cell");
        assertThat(edge.fields()).containsEntry("candidateCount", 2);
        assertThat(edge.fields()).containsEntry("candidateIds", List.of(TARGET, BROAD));
        assertThat(edge.evidence()).hasSize(1);
        assertThat(edge.evidence().getFirst().sourcePath()).isEqualTo(MAIN + "p/Probe.java");
        assertThat(edge.evidence().getFirst().lineStart()).isEqualTo(7);
        assertThat(edge.evidence().getFirst().lineEnd()).isEqualTo(7);
        assertThat(calls(OWNER, CALLER)).extracting(Link::targetId).containsExactly(TARGET);
    }

    @Test
    void fullyQualifiedOrAliasedConstructionIsOutsideTheRule() throws IOException {
        fallback(OWNER, CALLER.replace("b = new Cell()", "b = new p.Cell()"));
        fallback(OWNER, CALLER.replace("b = new Cell()", "b = a"));
        fallback(OWNER, CALLER.replace("b = new Cell()", "b = new Cell(42)"));
        fallback(OWNER, CALLER.replace("a = new Cell()", "a = factory()"));
        fallback(OWNER, CALLER.replace("b = new Cell()", "b = new Cell(), c = new Cell()"));
    }

    @Test
    void inheritedMemberNamesCanShadowTheOwnerEvenWithUnindexedParents() throws IOException {
        for (String clause : List.of("extends Base", "implements External", "extends p.Parent",
                "implements other.Root", "implements Runnable, Unknown")) {
            String derived = OWNER.replace("class Cell", "class Cell " + clause);
            fallback(derived, CALLER);
            var bad = extract(derived, CALLER);
            var good = extract(OWNER, CALLER);
            var removed = derives(good);
            removed.removeAll(derives(bad));
            assertThat(probes(good)).containsAnyElementsOf(removed);
            var added = derives(bad);
            added.removeAll(derives(good));
            assertThat(probes(bad)).containsAnyElementsOf(added);
        }
    }

    @Test
    void inheritedMemberWinsOverApparentSelfInCompiledCode() throws IOException, InterruptedException {
        String parent = "package p; public class Base { public static class Cell {} }";
        String derived = OWNER.replace("class Cell", "class Cell extends Base");
        String main = CALLER.replace("void demand(boolean value) {}",
                "void demand(boolean value) { if (value) throw new AssertionError(); }")
                .replace("void run()", "public static void main(String[] args) { new Probe().run(); } void run()");
        write("p/Base.java", parent);
        write("p/Cell.java", derived);
        write("p/Probe.java", main);
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        var src = project.resolve(MAIN).resolve("p");
        assertThat(compiler.run(null, null, null, "-proc:none", "-d", project.toString(),
                src.resolve("Base.java").toString(), src.resolve("Cell.java").toString(),
                src.resolve("Probe.java").toString())).isZero();
        var result = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", project.toString(), "p.Probe").start();
        assertThat(result.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(result.exitValue()).isZero();
        // Simulate a superclass present only on the compiler's classpath.
        java.nio.file.Files.delete(src.resolve("Base.java"));
        fallback(derived, main);
    }

    @Test
    void onlyKnownLeafInterfacesAreSafe() throws IOException {
        String code = OWNER.replace("class Cell", "class Cell implements Marker<String>");
        write("p/Marker.java", "package p; public interface Marker<T> {}");
        assertThat(calls(code, CALLER)).extracting(Link::targetId).containsExactly(TARGET);
        var good = extract(code, CALLER);
        assertThat(probes(good)).contains("simpleName:Marker");
        write("p/Marker.java", "package p; public interface Marker<T> extends External {}");
        var bad = extract(code, CALLER);
        var changed = derives(good);
        changed.removeAll(derives(bad));
        assertThat(probes(good)).containsAnyElementsOf(changed);
        fallback(code, CALLER);
        write("p/Marker.java", "package p; public interface Marker<T> { class Cell {} }");
        assertThat(calls(code, CALLER)).extracting(Link::targetId).doesNotContain(TARGET);
        write("p/Marker.java", "package p; public interface Marker<T> {}");
        fallback(code.replace("package p;", "package p; import other.Marker;"), CALLER);
        fallback(code.replace("package p;", "package p; import static other.X.Marker;"), CALLER);
    }

    @Test
    void importedExternalInterfacesCannotMasqueradeAsJdkTypes() throws IOException {
        String code = OWNER.replace("class Cell", "class Cell implements Serializable");
        fallback(code, CALLER);
        fallback(code.replace("package p;", "package p; import other.Serializable;"), CALLER);
        String safe = code.replace("package p;", "package p; import java.io.Serializable;");
        assertThat(calls(safe, CALLER)).extracting(Link::targetId).containsExactly(TARGET);
        String lang = code.replace("Serializable", "Cloneable");
        assertThat(calls(lang, CALLER)).extracting(Link::targetId).containsExactly(TARGET);
        fallback(lang.replace("package p;", "package p; import other.Cloneable;"), CALLER);
        write("p/Cloneable.java", "package p; interface Cloneable extends other.Base {}");
        fallback(lang, CALLER);
    }
}
