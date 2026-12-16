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

class FreshReceiverTest {
    @TempDir
    Path project;

    private void write(String path, String content) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + path, content);
    }

    private List<Link> graph() {
        var profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        var result = JavaCallLinkTestFixtures.artifacts(project, profile);
        var context = JavaCallLinkTestFixtures.linkContext(profile, result.artifacts());
        return new JavaCallLinkExtractor().extract(context);
    }

    private List<Link> calls(List<Link> links, String method) {
        return links.stream().filter(link -> link.sourceId().equals("java.method:sample.Use#" + method + "()"))
                .filter(link -> link.targetId().startsWith("java.method:"))
                .toList();
    }

    @Test
    void importedReceiverWinsOverOtherPackagesAndProducesExactSourceEvidence() throws IOException {
        write("other/Reader.java", "package other; public class Reader { public long next(){ return 0; } }");
        write("io/Reader.java", """
                package io;
                public class Reader implements java.io.Closeable {
                    public Reader(int n) { }
                    public void close() { }
                    public long next() { return 1; }
                }
                """);
        write("sample/Use.java", """
                package sample;
                import io.Reader;
                class Use {
                    long read() {
                        return new Reader(3)
                                .next();
                    }
                }
                """);
        List<Link> links = graph();
        String id = "java.method:io.Reader#next()";
        assertThat(calls(links, "read")).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("calls");
            assertThat(link.targetId()).isEqualTo(id);
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.producer()).isEqualTo("java-source");
            assertThat(link.generationId()).isNotBlank();
            assertThat(link.fields()).containsEntry("targetResolution", "must")
                    .containsEntry("candidateIds", List.of(id))
                    .containsEntry("candidateCount", 1)
                    .containsEntry("invocationForm", "direct")
                    .containsEntry("callKind", "method")
                    .containsEntry("targetPrecision", "exact-member");
            assertThat(link.evidence()).singleElement().satisfies(proof -> {
                assertThat(proof.sourcePath()).isEqualTo("src/main/java/sample/Use.java");
                assertThat(proof.lineStart()).isEqualTo(5);
                assertThat(proof.lineEnd()).isEqualTo(6);
                assertThat(proof.confidence()).isEqualTo(Confidence.INFERRED);
            });
        });
        Link constructor = JavaCallLinkTestFixtures.link(links, "java.method:sample.Use#read()",
                "java.constructor:io.Reader#<init>(int)");
        assertThat(constructor.fields()).containsEntry("callKind", "constructor");
    }

    @Test
    void nestedBuilderWithLeafInterfaceAllowsArrayArgumentButDoesNotUpgradeNextHop() throws IOException {
        write("spi/Build.java", "package spi; public interface Build<T> { T build(); }");
        write("sample/Factory.java", """
                package sample;
                class Factory {
                    static class Builder implements spi.Build<String> {
                        Builder select(char... values) { return this; }
                        public String build() { return ""; }
                    }
                }
                """);
        write("sample/Use.java", """
                package sample;
                class Use {
                    void run() {
                        char[] values = new char[2];
                        new Factory.Builder().select(values).build();
                    }
                }
                """);
        List<Link> calls = calls(graph(), "run");
        assertThat(calls).extracting(Link::targetId)
                .containsExactly("java.method:sample.Factory.Builder#select(char...)");
        assertThat(calls.getFirst().evidence().getFirst().lineStart()).isEqualTo(5);
    }

    @Test
    void anonymousQualifiedAndUnsupportedReceiversCannotTransferProof() throws IOException {
        write("sample/Service.java", """
                package sample;
                class Service {
                    void run() { }
                    class Nested { void run() { } }
                }
                """);
        write("other/Hidden.java", "package other; public class Hidden { public void run() { } }");
        write("sample/Use.java", """
                package sample;
                class Use {
                    void positive() { new Service().run(); }
                    void anonymous() { new Service() { void run() {} }.run(); }
                    void qualified() { Service s = new Service(); s.new Nested().run(); }
                    void unknown() { new Hidden().run(); }
                    void wrong() { new Service().run(1); }
                    void string() { String s = "new Service().run()"; }
                    void comment() { /* new Service().run(); */ }
                }
                """);
        List<Link> links = graph();
        assertThat(calls(links, "positive")).extracting(Link::targetId)
                .containsExactly("java.method:sample.Service#run()");
        for (String method : List.of("anonymous", "qualified", "unknown", "wrong", "string", "comment")) {
            assertThat(calls(links, method)).as(method).isEmpty();
        }
    }

    @Test
    void competingInheritedAndDeclaredOverloadsStayUnresolved() throws IOException {
        write("sample/Use.java", """
                package sample;
                class Parent { void f(int n) {} }
                class Child extends Parent { void f(String n) {} }
                interface I { default void f(int n) {} }
                class Impl implements I { void f(String n) {} }
                class Several { void f(int n) {} void f(String s) {} }
                class Unknown implements external.Api { void f(String n) {} }
                class Use {
                    void parent() { new Child().f(1); }
                    void iface() { new Impl().f(1); }
                    void direct() { new Several().f(1); }
                    void external() { new Unknown().f(1); }
                }
                """);
        List<Link> links = graph();
        for (String method : List.of("parent", "iface", "direct", "external")) {
            assertThat(calls(links, method)).as(method).isEmpty();
        }
    }

    @Test
    void explicitStaticImportCannotBeReplacedWithSamePackageClass() throws IOException {
        write("sample/X.java", "package sample; class X { void run() {} }");
        write("other/Holder.java", """
                package other;
                public class Holder {
                    public static class X { public void run() {} }
                }
                """);
        write("sample/Use.java", """
                package sample;
                import static other.Holder.X;
                class Use { void run() { new X().run(); } }
                """);
        assertThat(calls(graph(), "run")).isEmpty();
    }

    @Test
    void localAndDottedShadowingDoNotBorrowEvidenceFromHomonyms() throws IOException {
        write("sample/X.java", "package sample; class X { void run() {} }");
        write("holder/X.java", "package holder; public class X { public void run() {} }");
        write("sample/Use.java", """
                package sample;
                class Use {
                    static class holder { static class X { void run() {} } }
                    void dotted() { new holder.X().run(); }
                    void local() {
                        class X { void run() {} }
                        new X().run();
                    }
                }
                """);
        List<Link> links = graph();
        assertThat(calls(links, "dotted")).isEmpty();
        assertThat(calls(links, "local")).isEmpty();
    }

    @Test
    void wildcardImportsAndForeignPackageFallbackAreInsufficient() throws IOException {
        write("other/X.java", "package other; public class X { public void run() {} }");
        write("sample/Use.java", """
                package sample;
                import other.*;
                class Use { void run() { new X().run(); } }
                """);
        assertThat(calls(graph(), "run")).isEmpty();
    }

    @Test
    void callsInsideAnonymousAndEnumConstantBodiesMustNotBelongToTheOuterMethod() throws IOException {
        write("sample/Use.java", """
                package sample;
                class Service { void save() {} }
                class Use {
                    void run() {}
                    void setup() {
                        Runnable task = new Runnable() {
                            public void run() { new Service().save(); }
                        };
                    }
                }
                enum Example {
                    A { void run() { new Service().save(); } };
                    void run() {}
                }
                """);
        assertThat(graph()).noneMatch(l -> l.targetId().equals("java.method:sample.Service#save()"));
    }

    @Test
    void staticTypeImportOnReceiverCanHideAnInheritedOverload() throws IOException {
        write("sample/Mode.java", "package sample; interface Mode {}");
        write("other/Holder.java", """
                package other;
                public class Holder {
                    public interface Mode { default void accept(int n) {} }
                }
                """);
        write("sample/Child.java", """
                package sample;
                import static other.Holder.Mode;
                class Child implements Mode { void accept(String s) {} }
                """);
        write("sample/Use.java", """
                package sample;
                class Use {
                    void test() { new Child().accept(3); }
                }
                """);
        assertThat(calls(graph(), "test")).isEmpty();
    }

    @Test
    void importedAndSamePackageTypesCanHideTheFirstSegmentOfAnInterfaceName() throws IOException {
        write("pkg/Mode.java", "package pkg; public interface Mode {}");
        write("other/pkg.java", """
                package other;
                public class pkg { public interface Mode { default void send(int i) {} } }
                """);
        write("sample/Child.java", """
                package sample;
                import other.pkg;
                class Child implements pkg.Mode { public void send(Object x) {} }
                """);
        write("sample/Use.java", "package sample; class Use { void test() { new Child().send(1); } }");
        assertThat(calls(graph(), "test")).isEmpty();
        write("sample/Child.java", """
                package sample;
                class Child implements pkg.Mode { public void send(Object x) {} }
                """);
        write("sample/pkg.java", """
                package sample;
                class pkg { interface Mode { default void send(int i) {} } }
                """);
        assertThat(calls(graph(), "test")).isEmpty();
    }

    @Test
    void staticWildcardCanHideTheFirstSegmentOfAnInterfaceName() throws IOException {
        write("pkg/Mode.java", "package pkg; public interface Mode {}");
        write("other/Holder.java", """
                package other;
                public class Holder {
                    public static class pkg {
                        public interface Mode { default void send(int i) {} }
                    }
                }
                """);
        write("sample/Child.java", """
                package sample;
                import static other.Holder.*;
                class Child implements pkg.Mode { public void send(Object x) {} }
                """);
        write("sample/Use.java", "package sample; class Use { void test() { new Child().send(1); } }");
        assertThat(calls(graph(), "test")).isEmpty();
    }
}
