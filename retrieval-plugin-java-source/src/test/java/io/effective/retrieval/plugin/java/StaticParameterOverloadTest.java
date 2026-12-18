package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class StaticParameterOverloadTest {
    @TempDir
    Path project;

    private static final String MAIN = "src/main/java/";
    private static final String TARGET = "java.method:p.T#send(int)";
    private static final String OWNER = """
            package p;
            public class T {
                public static int send(int x) { return x; }
                public static int send(String x) { return 0; }
            }
            """;
    private static final String CALLER = """
            package p;
            class Sender {
                int apply(int n) {
                    // return T.send(n);
                    return T.send(n);
                }
            }
            """;

    private void write(String file, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, MAIN + file, source);
    }

    private List<Link> edges(String owner, String caller) throws IOException {
        write("p/T.java", owner);
        write("p/Sender.java", caller);
        var profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        var result = JavaCallLinkTestFixtures.artifacts(project, profile);
        var context = JavaCallLinkTestFixtures.linkContext(profile, result.artifacts());
        return new JavaCallLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("calls") && link.targetId().contains("#send("))
                .toList();
    }

    @Test
    void oneDirectStaticInvocationHasExactEvidence() throws IOException {
        List<Link> calls = edges(OWNER, CALLER);
        assertThat(calls).hasSize(1);
        Link link = calls.getFirst();
        assertThat(link.id()).isEqualTo("java.method:p.Sender#apply(int):calls:" + TARGET + ":L5");
        assertThat(link.sourceId()).isEqualTo("java.method:p.Sender#apply(int)");
        assertThat(link.targetId()).isEqualTo(TARGET);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("java-source");
        assertThat(link.fields()).containsEntry("invocationForm", "direct")
                .containsEntry("targetResolution", "must")
                .containsEntry("targetPrecision", "exact-member")
                .containsEntry("candidateCount", 1)
                .containsEntry("candidateIds", List.of(TARGET));
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(MAIN + "p/Sender.java");
            assertThat(evidence.lineStart()).isEqualTo(5);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.confidence()).isEqualTo(Confidence.INFERRED);
        });
    }

    @Test
    void exactArgumentSelectsOnlyItsOwnOverload() throws IOException {
        String methods = OWNER.replace("String x", "long x");
        List<Link> calls = edges(methods, CALLER.replace("apply(int", "apply(long"));
        assertThat(calls).extracting(Link::targetId).containsExactly("java.method:p.T#send(long)");
        assertThat(calls).extracting(Link::sourceId).containsExactly("java.method:p.Sender#apply(long)");
        assertThat(edges(methods, CALLER)).extracting(Link::targetId).containsExactly(TARGET);
    }

    @Test
    void standaloneStaticCallHasTheRightPosition() throws IOException {
        var code = "package p; class Sender { static void apply(int n) { T.send(n); } }";
        List<Link> calls = edges(OWNER, code);
        assertThat(calls).extracting(Link::targetId).containsExactly(TARGET);
        assertThat(calls.getFirst().evidence().getFirst().lineStart()).isEqualTo(1);
    }

    @Test
    void noNewEvidenceForCompetingTokensOnOneLine() throws IOException {
        var code = "package p; class Sender { void apply(int n) { T.send(n); T.send(n); } }";
        assertThat(edges(OWNER, code)).isEmpty();
        var different = code.replace("T.send(n); }", "T.send(null); }");
        assertThat(edges(OWNER, different)).isEmpty();
    }

    @Test
    void anotherMethodOnAnotherLineDoesNotBlockAnExactMatch() throws IOException {
        String code = """
                package p;
                class Sender {
                    void apply(int n) {
                        T.send(n);
                        T.send(null);
                    }
                }
                """;
        assertThat(edges(OWNER, code)).extracting(Link::targetId).containsExactly(TARGET);
    }

    @Test
    void callerMustBeAPlainClass() throws IOException {
        for (String header : List.of("class Sender<X>", "class Sender extends Base",
                "class Sender implements I","interface Sender")) {
            String code = CALLER.replace("class Sender", header);
            assertThat(edges(OWNER, code)).as(header).isEmpty();
        }
        String nested = CALLER.replace("class Sender", "class Container { static class Sender") + "}";
        assertThat(edges(OWNER, nested)).isEmpty();
        String generic = CALLER.replace("int apply", "<T> int apply");
        assertThat(edges(OWNER, generic)).isEmpty();
    }

    @Test
    void shadowedTypeIsNeverAQualifierProof() throws IOException {
        for (String declaration : List.of("Object T;", "Other T;", "static Object T;",
                "class T {}", "interface T {}", "static class T {}")) {
            String code = CALLER.replace("class Sender {", "class Sender { " + declaration);
            assertThat(edges(OWNER, code)).as(declaration).isEmpty();
        }
        String parameter = CALLER.replace("apply(int n)", "apply(int n, Object T)");
        assertThat(edges(OWNER, parameter)).isEmpty();
        String local = CALLER.replace("return T.send(n);", "Object T = null; return T.send(n);");
        assertThat(edges(OWNER, local)).isEmpty();
    }

    @Test
    void noImportsSupplyAnUnprovenOwner() throws IOException {
        write("external/Other.java", "package external; public class Other { public static Object T; }");
        for (String directive : List.of("import static external.Other.T;", "import static external.Other.*;",
                "import external.T;")) {
            String code = CALLER.replace("package p;", "package p; " + directive);
            assertThat(edges(OWNER, code)).as(directive).isEmpty();
        }
        String imported = CALLER.replace("package p;", "package p; import static p.T.send;")
                .replace("T.send(n)", "send(n)");
        assertThat(edges(OWNER, imported)).isEmpty();
    }

    @Test
    void targetMustBePublicStaticAndExact() throws IOException {
        for (String method : List.of("private static int send(int x)", "public int send(int x)",
                "static int send(int x)", "public static int send(long x)",
                "public static int send(Integer x)", "public static int send(int... x)")) {
            String code = OWNER.replace("public static int send(int x)", method);
            assertThat(edges(code, CALLER)).as(method).isEmpty();
        }
        String iface = OWNER.replace("class T", "interface T");
        assertThat(edges(iface, CALLER)).isEmpty();
    }

    @Test
    void noArgumentConversionsOrContextGuessing() throws IOException {
        for (String argument : List.of("Integer n", "short n", "int... n", "int[] n",
                "Object n", "String n", "T n")) {
            String code = CALLER.replace("int n", argument);
            assertThat(edges(OWNER, code)).as(argument).isEmpty();
        }
        for (String expression : List.of("T.send((n))", "T.send(n+1)", "T.send(-n)",
                "T.send((int)n)", "T.send(1)", "T.send(value)", "T.<String>send(n)",
                "T.send(T.send(n))", "other(T.send(n))", "T.send(n) + 1")) {
            String code = CALLER.replace("T.send(n)", expression);
            assertThat(edges(OWNER, code)).as(expression).isEmpty();
        }
    }

    @Test
    void bodyMustEnterAtTheCall() throws IOException {
        for (String stmt : List.of("if(n>0) return T.send(n);", "{ return T.send(n); }",
                "java.util.function.IntSupplier f = () -> T.send(n);",
                "Object o = new Object(){ int use(){ return T.send(n); } };",
                "class Other { int use(){ return T.send(n); } }")) {
            String code = CALLER.replace("return T.send(n);", stmt);
            assertThat(edges(OWNER, code)).as(stmt).isEmpty();
        }
    }

    @Test
    void duplicateOwnerWithoutMatchingMethodsIsStillAmbiguous() throws IOException {
        write("p/Other.java", "package p; class T {}");
        assertThat(edges(OWNER, CALLER)).isEmpty();
    }
}
