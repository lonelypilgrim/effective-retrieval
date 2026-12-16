package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PrimitiveOverloadTest {
    @TempDir
    Path project;

    private static final String METHODS = """
            public void send(int i) {}
            public void send(boolean b) {}
            public void send(long l) {}
            public void send(char c) {}
            public void send(float f) {}
            public void send(double d) {}
            public void send(short s) {}
            public void send(byte b) {}
            public void send(Object o) {}
            public void send(int i, boolean b) {}
            public void send(int i, Object b) {}
            """;

    private void write(String path, String content) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + path, content);
    }

    private void target(String pkg, String methods) throws IOException {
        write(pkg + "/Port.java", "package " + pkg + "; public class Port { " + methods + " }");
    }

    private List<Link> graph() {
        var profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        var result = JavaCallLinkTestFixtures.artifacts(project, profile);
        var context = JavaCallLinkTestFixtures.linkContext(profile, result.artifacts());
        return new JavaCallLinkExtractor().extract(context);
    }

    private List<Link> sends(List<Link> links) {
        return links.stream().filter(l -> l.targetId().contains("#send(")).toList();
    }

    private void assertProof(Link link) {
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.type()).isEqualTo("calls");
        assertThat(link.producer()).isEqualTo("java-source");
        assertThat(link.fields()).containsEntry("invocationForm","direct")
                .containsEntry("targetResolution","must")
                .containsEntry("targetPrecision","exact-member")
                .containsEntry("candidateCount",1)
                .containsEntry("candidateIds",List.of(link.targetId()));
        assertThat(link.evidence()).hasSize(1);
        var proof = link.evidence().getFirst();
        assertThat(proof.lineEnd()).isEqualTo(proof.lineStart());
        assertThat(proof.sourcePath()).isEqualTo("src/main/java/sample/Use.java");
        assertThat(proof.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.id()).endsWith(":L"+proof.lineStart());
    }

    @Test
    void everyOccurrenceAgreesWithIndependentCompilerIncludingSwapsAndDuplicates() throws IOException {
        target("sample", METHODS);
        write("sample/Use.java", """
                package sample;
                class Use {
                    void run() {
                        final Port p = new Port();
                        p.send(1); p.send(true);
                        p.send(false); p.send(2);
                        p.send(3); p.send(3);
                        p.send(0, true);
                        p.send(-1, true);
                        p.send(+3L);
                        p.send(-0.25f);
                        p.send(-1.0);
                    }
                }
                """);
        Path src = project.resolve("src/main/java/sample");
        int rc = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-g", "-classpath", project.toString(), "-d", project.toString(),
                src.resolve("Port.java").toString(), src.resolve("Use.java").toString());
        assertThat(rc).isZero();
        StringWriter dump = new StringWriter();
        var printer = new PrintWriter(dump);
        int code = java.util.spi.ToolProvider.findFirst("javap").orElseThrow()
                .run(printer, printer, "-c", "-l", "-classpath", project.toString(), "sample.Use");
        assertThat(code).isZero();
        var calls = dump.toString().lines().filter(s -> s.contains("Port.send:"))
                .map(s -> s.substring(s.indexOf("Port.send:")+10)).toList();
        assertThat(calls).containsExactly("(I)V","(Z)V","(Z)V","(I)V","(I)V","(I)V","(IZ)V",
                "(IZ)V","(J)V","(F)V","(D)V");
        var names = Map.of("(I)V","int","(Z)V","boolean","(IZ)V","int,boolean",
                "(J)V","long","(F)V","float","(D)V","double");
        var snippets = List.of("p.send(1)","p.send(true)","p.send(false)","p.send(2)",
                "p.send(3)","p.send(3)","p.send(0, true)","p.send(-1, true)","p.send(+3L)",
                "p.send(-0.25f)","p.send(-1.0)");
        var lines = List.of(5,5,6,6,7,7,8,9,10,11,12);
        var links = new java.util.ArrayList<>(sends(graph()));
        assertThat(links).hasSize(calls.size());
        for (int i = 0; i < calls.size(); i++) {
            int expected = lines.get(i);
            String snippet = snippets.get(i);
            var link = links.stream()
                    .filter(l -> l.evidence().getFirst().lineStart() == expected)
                    .filter(l -> l.evidence().getFirst().snippet().equals(snippet))
                    .findFirst().orElseThrow();
            assertThat(link.sourceId()).isEqualTo("java.method:sample.Use#run()");
            assertThat(link.targetId()).isEqualTo("java.method:sample.Port#send("+names.get(calls.get(i))+")");
            assertProof(link);
            assertThat(links.remove(link)).isTrue();
        }
        assertThat(links).isEmpty();
    }

    @Test
    void exactPrimitiveValuesAndCastsOnImportedLocal() throws IOException {
        target("api", METHODS);
        target("other", METHODS);
        write("sample/Use.java", """
                package sample;
                import api.Port;
                class Use {
                    void run(int value) {
                        Port p = new Port();
                        p.send(0x10);
                        p.send('x');
                        p.send(3L);
                        p.send(1e3);
                        p.send(2f);
                        p.send((short) value);
                        p.send((byte) value);
                        p.send((boolean) true);
                    }
                }
                """);
        List<Link> links = sends(graph());
        assertThat(links).hasSize(8);
        assertThat(links).allSatisfy(this::assertProof);
        var types = List.of("int","char","long","double","float","short","byte","boolean");
        for (int i = 0; i < types.size(); i++) {
            String id = "java.method:api.Port#send("+types.get(i)+")";
            int line = i + 6;
            assertThat(links).filteredOn(l -> l.targetId().equals(id))
                    .singleElement().satisfies(l -> assertThat(l.evidence().getFirst().lineStart()).isEqualTo(line));
        }
    }

    @Test
    void unsupportedExpressionsNeverTurnIntoMethodProofs() throws IOException {
        target("sample",METHODS);
        write("sample/Use.java", """
                package sample;
                class Use {
                    Port field = new Port();
                    void run(int value, Port parameter) {
                        Port local = new Port();
                        local.send(null);
                        local.send("abc");
                        local.send(value);
                        local.send(-value);
                        local.send(-(byte) value);
                        local.send((Object) null);
                        local.send(value > 2 ? 1 : 2);
                        local.send(0, null);
                        parameter.send(1);
                        field.send(1);
                        var inferred = new Port();
                        inferred.send(1);
                        new Port().send(1);
                        Runnable task = new Runnable() {
                            public void run() { local.send(true); }
                        };
                    }
                }
                """);
        List<Link> links = graph();
        assertThat(sends(links)).isEmpty();
        assertThat(links).anySatisfy(l -> {
            assertThat(l.fields()).containsEntry("targetResolution","may");
            assertThat(l.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
    }

    @Test
    void noWideningBoxingVisibilityOrVarargsGuess() throws IOException {
        target("sample", """
                void send(int n) {}
                public void send(long n) {}
                public void send(Boolean b) {}
                public void send(char... cs) {}
                public void send(double n) {}
                """);
        write("sample/Use.java", """
                package sample;
                class Use {
                    void run() {
                        Port local = new Port();
                        local.send(1);
                        local.send(true);
                        local.send('c');
                        local.send(1.0f);
                    }
                }
                """);
        assertThat(sends(graph())).isEmpty();
    }

    @Test
    void localInitializerCannotAliasOuterCallerOrReceiver() throws IOException {
        target("sample", METHODS);
        write("sample/Use.java", """
                package sample;
                class Use {
                    void run() {
                        Port p = new Port();
                        class Other {
                            Port p = new Port();
                            { p.send(1); }
                        }
                    }
                }
                """);
        assertThat(sends(graph())).isEmpty();
    }

    @Test
    void localShadowsStaticImportsAndFallbackNamesCannotSupplyOwnership() throws IOException {
        target("api", METHODS);
        for (String source : List.of(
                "import api.*; class Use { void run(Port x) { Port p=x; p.send(1); }}",
                "class Use { void run() { Port p=null; p.send(1); }}",
                "import api.Port; class Use { <Port> void run(Port x) { Port p=x; p.send(1); }}",
                "import api.Port; class Use<Port> { void run(Port x) { Port p=x; p.send(1); }}",
                "import api.Port; class Use extends Parent { void run() { Port p=null; p.send(1); }}",
                "import api.Port; class Use { void run() { class Port {} Port p=null; p.send(1); }}",
                "import static other.Holder.Port; class Use { void run() { Port p=null; p.send(1); }}",
                "import api.Port; class Use { void run() { Port<String> p=null; p.send(1); }}",
                "import api.Port; class Use { static class Nested { void run() { Port p=null; p.send(1); }}}")) {
            write("sample/Use.java","package sample; "+source);
            assertThat(sends(graph())).as(source).isEmpty();
        }
    }

    private List<String> compiledDescriptors() {
        Path file = project.resolve("src/main/java/sample/Use.java");
        int code = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-proc:none", "-g", "-classpath", project.toString(), "-d", project.toString(), file.toString());
        assertThat(code).isZero();
        StringWriter dump = new StringWriter();
        var printer = new PrintWriter(dump);
        int result = java.util.spi.ToolProvider.findFirst("javap").orElseThrow()
                .run(printer, printer, "-c", "-l", "-classpath", project.toString(), "sample.Use");
        assertThat(result).isZero();
        return dump.toString().lines().filter(s -> s.contains("Method send:"))
                .map(s -> s.substring(s.indexOf("send:")+5)).toList();
    }

    @Test
    void implicitReceiverAgreesWithCompilerAtEveryOccurrence() throws IOException {
        String[] calls = {"send(3)", "send(true)", "send('a')", "send(-4L)",
                "send(+1.5f)", "send(-2.0)", "send(5)", "send(false)"};
        String source = """
                package sample;
                class Use {
                    void run() {
                        send(3);
                        send(true);
                        send('a');
                        send(-4L);
                        send(+1.5f);
                        send(-2.0);
                        send(5); send(false);
                    }
                """ + METHODS + "}";
        write("sample/Use.java",source);
        var descriptors = compiledDescriptors();
        assertThat(descriptors).containsExactly("(I)V","(Z)V","(C)V","(J)V","(F)V","(D)V","(I)V","(Z)V");
        var types = Map.of("(I)V","int","(Z)V","boolean","(C)V","char","(J)V","long","(F)V","float","(D)V","double");
        var actual = new java.util.ArrayList<>(sends(graph()));
        assertThat(actual).hasSize(calls.length);
        for (int i=0; i<calls.length; i++) {
            String snippet = calls[i];
            int line = 4 + Math.min(i,6);
            Link link = actual.stream().filter(l -> l.evidence().getFirst().lineStart()==line)
                    .filter(l -> l.evidence().getFirst().snippet().equals(snippet)).findFirst().orElseThrow();
            assertThat(link.sourceId()).isEqualTo("java.method:sample.Use#run()");
            assertThat(link.targetId()).isEqualTo("java.method:sample.Use#send("+types.get(descriptors.get(i))+")");
            assertProof(link);
            assertThat(actual.remove(link)).isTrue();
        }
        assertThat(actual).isEmpty();
    }

    @Test
    void promotionsAndExpressionsRemainUnprovedEvenWithCompilerTargets() throws IOException {
        write("sample/Use.java","""
                package sample;
                class Use {
                    void run() {
                        send(+'a');
                        send(-'a');
                        send((3));
                        send(-(3));
                        send((int) 3);
                        send(1 + 2);
                        int alias = 1;
                        send(alias);
                        send(1,true);
                        this.send(2);
                    }
                """ + METHODS + "}");
        assertThat(compiledDescriptors()).containsExactly("(I)V","(I)V","(I)V","(I)V","(I)V","(I)V","(I)V","(IZ)V","(I)V");
        var links = graph();
        assertThat(sends(links)).isEmpty();
        // Explicit this is outside the implicit path and produces no edge here.
        assertThat(links).filteredOn(l -> l.type().equals("calls"))
                .extracting(l -> l.evidence().getFirst().lineStart())
                .containsExactlyInAnyOrder(4, 5, 6, 7, 8, 9, 11, 12);
        assertThat(links).filteredOn(l -> l.type().equals("calls"))
                .allSatisfy(l -> {
                    assertThat(l.fields()).containsEntry("targetResolution","may");
                    assertThat(l.confidence()).isEqualTo(Confidence.HEURISTIC);
                });
    }

    @Test
    void implicitScopeNeverCrossesShadowOrStaticBoundary() throws IOException {
        String eligible = "class Use { " + METHODS + " void run(){ send(1); } }";
        for (String source : List.of(
                "import static other.Holder.*; " + eligible,
                "import static other.Holder.send; " + eligible,
                eligible.replace("class Use","class Use<X>"),
                eligible.replace("class Use","class Use extends Other"),
                eligible.replace("class Use","class Use implements Runnable"),
                eligible.replace("void run","<X> void run"),
                eligible.replace("send(1);","Runnable task = () -> send(1);"),
                eligible.replace("send(1);","Runnable task = new Runnable(){ public void run(){send(1);} };"),
                eligible.replace("send(1);","class Local { void work(){send(1);} }"),
                eligible.replace("void run()","Use()"),
                eligible.replace("void run()","static void run()").replace("public void","public static void"),
                eligible.replace("public void send(int","public static void send(int"),
                eligible.replace("public void send(int","public <T> void send(int"),
                eligible.replace("public void send(int","private void send(int"),
                "class Outer { " + eligible + " }",
                "record Use(int x) { " + METHODS + " void run(){ send(1); } }",
                "enum Use { ITEM; " + METHODS + " void run(){ send(1); } }")) {
            write("sample/Use.java","package sample; "+source);
            assertThat(sends(graph())).as(source).isEmpty();
        }
    }

    @Test
    void unrelatedNestedMethodsAndConversionsDoNotSupplyAnExactOverload() throws IOException {
        for (String parameter : List.of("Integer n","long n","int... n","Object n")) {
            write("sample/Use.java","""
                    package sample;
                    class Use {
                        public void send(%s) {}
                        public void send(String other) {}
                        class Shadow { public void send(int n) {} }
                        void run() { send(1); }
                    }
                    class Other { public void send(int n) {} }
                    """.formatted(parameter));
            var links = graph();
            assertThat(sends(links)).as(parameter).isEmpty();
            assertThat(links).anySatisfy(l -> {
                assertThat(l.targetId()).isEqualTo("java.class:sample.Use");
                assertThat(l.fields()).containsEntry("targetResolution","may");
            });
        }
    }

    @Test
    void proofRequiresBothDeclarationAndMatchingIndexSource() throws IOException {
        String source = "package sample; class Use { " + METHODS + " void run() { send(1); } }";
        String owner = "sample.Use";
        String path = "src/main/java/sample/Use.java";
        write("sample/Use.java", source);
        var profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        var index = JavaCallProjectIndex.from(JavaCallLinkTestFixtures.artifacts(project, profile).artifacts());
        var resolver = new JavaCallResolver(index);
        var context = new JavaCallResolver.FileContext("sample", Map.of(), List.of(), owner);
        var calls = new com.github.javaparser.JavaParser().parse(source).getResult().orElseThrow();
        var call = calls.findFirst(com.github.javaparser.ast.expr.MethodCallExpr.class).orElseThrow();
        var candidates = index.methodCandidates(owner, "send");
        var keys = new java.util.ArrayList<String>();
        String signature = JavaResolutionKeys.publicSignature(owner, "send", List.of("int"));
        var found = PrimitiveOverload.match(call, owner, candidates, path, resolver, context, keys::add);
        assertThat(found.orElseThrow().id()).isEqualTo("java.method:sample.Use#send(int)");
        assertThat(keys).contains(signature);
        keys.clear();
        assertThat(PrimitiveOverload.match(call, owner, candidates, "other/" + path, resolver, context, keys::add))
                .isEmpty();
        assertThat(keys).contains(signature);
        var missing = candidates.stream().filter(a -> !a.id().equals(found.orElseThrow().id())).toList();
        keys.clear();
        assertThat(PrimitiveOverload.match(call, owner, missing, path, resolver, context, keys::add)).isEmpty();
        assertThat(keys).contains(signature);
        var stale = new com.github.javaparser.JavaParser().parse(source.replace("send(int i)", "send(String i)"))
                .getResult().orElseThrow().findFirst(com.github.javaparser.ast.expr.MethodCallExpr.class).orElseThrow();
        assertThat(PrimitiveOverload.match(stale, owner, candidates, path, resolver, context, keys::add)).isEmpty();
    }
}
