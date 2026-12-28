package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.plugin.java.JavaCallLinkTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NestedReceiverTest {
    @TempDir Path project;
    private static final String ROOT = "src/main/java/";
    private static final String FILE = ROOT + "p/Outer.java";
    private static final String PAY = "java.method:service.Api#pay()";
    private static final String OTHER = "java.method:p.Other#pay()";
    private static final String HEADER = "package p; import service.Api; ";
    private Set<String> keys;

    @BeforeEach void targets() throws IOException {
        write(project, ROOT + "service/Api.java", """
                package service;
                public class Api {
                    public void pay() {}
                    public void pay(int n) {}
                }
                """);
        write(project, ROOT + "p/Other.java", "package p; public class Other { public void pay() {} }");
    }

    private List<Link> calls(String source) throws IOException {
        write(project, FILE, source);
        var profile = profile(project, Map.of("java", List.of("src/main/java")));
        var extracted = artifacts(project, profile);
        assertThat(extracted.artifacts()).anyMatch(a -> a.id().equals("java.class:p.Outer"));
        var context = linkContext(profile, extracted.artifacts());
        var result = new JavaCallLinkExtractor().extract(context);
        keys = context.consultedResolutionKeysByFile().getOrDefault(FILE, Set.of());
        return result.stream().filter(l -> l.type().equals("calls") && l.targetId().contains("#pay(")).toList();
    }

    @Test void uniqueTypeInDeclaringScopeBeatsHomonymInsideMember() throws Exception {
        var links = calls(HEADER + """
                class Outer {
                    private Api api;
                    class Member {
                        class Api { void pay() {} }
                        class Deep {
                            void run() {
                                api
                                    .pay();
                                api.pay(1);
                            }
                        }
                    }
                }
                """);
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(PAY, "java.method:service.Api#pay(int)");
        assertThat(links).allSatisfy(link -> {
            assertThat(link.sourceId()).isEqualTo("java.method:p.Outer.Member.Deep#run()");
            assertThat(link.producer()).isEqualTo("java-source");
            assertThat(link.fields()).containsEntry("targetResolution", "must")
                    .containsEntry("invocationForm", "direct").containsEntry("sourcePath", FILE);
            assertThat(link.evidence()).singleElement().satisfies(e -> {
                assertThat(e.sourcePath()).isEqualTo(FILE);
                assertThat(e.lineStart()).isEqualTo(link.targetId().equals(PAY) ? 7 : 9);
                assertThat(e.lineEnd()).isEqualTo(link.targetId().equals(PAY) ? 8 : 9);
            });
        });
        assertThat(keys).contains("field:p.Outer.Member#api", "field:p.Outer#api",
                "fvis:p.Outer#api=private", JavaResolutionKeys.fieldType("p.Outer", "api", "Api").orElseThrow());
    }

    @Test void nearerDeclarationsWinAndOutOfScopeDeclarationsDoNotShadow() throws Exception {
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Middle {
                        Other api;
                        class Deep { void run() { api.pay(); } }
                    }
                    class Inner {
                        void argument(Other api) { api.pay(); }
                        void local() { Other api = null; api.pay(); }
                        void afterBlock() { { Other api = null; api.pay(); } api.pay(); }
                        void beforeLocal() { api.pay(); Other api = null; api.pay(); }
                        void unknown(Missing api) { api.pay(); }
                        void untyped() { var api = external(); api.pay(); }
                    }
                    class Own { Other api; void run() { api.pay(); } }
                    class Unknown { Missing api; void run() { api.pay(); } }
                }
                """);
        assertThat(links).filteredOn(l -> l.targetId().equals(PAY)).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.method:p.Outer.Inner#afterBlock()", "java.method:p.Outer.Inner#beforeLocal()");
        assertThat(links).filteredOn(l -> l.targetId().equals(OTHER)).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.method:p.Outer.Middle.Deep#run()", "java.method:p.Outer.Own#run()",
                        "java.method:p.Outer.Inner#argument(Other)", "java.method:p.Outer.Inner#local()",
                        "java.method:p.Outer.Inner#afterBlock()", "java.method:p.Outer.Inner#beforeLocal()");
        assertThat(links).hasSize(8);
    }

    @Test void inheritedFieldAndUnknownSupertypeBlockFallback() throws Exception {
        write(project, ROOT + "p/Base.java", """
                package p;
                class Base { protected Other api; }
                class Unknown { Missing api; }
                class Parent extends Missing {}
                """);
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner extends Base { void run() { api.pay(); } }
                    class Mid extends Base { class Deep { void run() { api.pay(); } } }
                    class Unresolved extends Unknown { void run() { api.pay(); } }
                    class NoParent extends Missing { void run() { api.pay(); } }
                    class Partial extends Parent { void run() { api.pay(); } }
                }
                """);
        assertThat(links).extracting(Link::targetId).containsExactly(OTHER, OTHER);
        assertThat(links).extracting(Link::sourceId).containsExactlyInAnyOrder(
                "java.method:p.Outer.Inner#run()", "java.method:p.Outer.Mid.Deep#run()");
        assertThat(keys).contains("field:p.Parent#api", "field:p.Base#api", "field:p.Unknown#api");
    }

    @Test void noEnclosingInstanceAcrossUnsupportedBoundaries() throws Exception {
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    static class Barrier { class Child { void run() { api.pay(); } } }
                    class Inner {
                        static void stat() { api.pay(); }
                        void local() { class Local { void run() { api.pay(); } } }
                        void anon() { new Object() { void run() { api.pay(); } }; }
                        void lambda() { use(api -> api.pay()); }
                        void caught() { try {} catch (Failure api) { api.pay(); } }
                        void pattern(Object o) { if (o instanceof Missing api) api.pay(); }
                    }
                    class Named { void run() { api.pay(); } }
                }
                """);
        assertThat(links).extracting(Link::sourceId).containsExactly("java.method:p.Outer.Named#run()");
    }

    @Test void invalidImportsMissingOrAmbiguousFieldsCannotInventCalls() throws Exception {
        String member = "class Inner { void run() { api.pay(); } }";
        String body = "class Outer { Api api; " + member + " }";
        assertThat(calls("package p; import wrong.Api; " + body)).isEmpty();
        assertThat(calls("package p; import wrong.Api; import service.Api; " + body)).isEmpty();
        assertThat(calls(HEADER + "class Outer { " + member + " }")).isEmpty();
        assertThat(calls(HEADER + "class Outer { Other api; Api api; " + member + " }")).isEmpty();
        assertThat(calls(HEADER + "class Outer { Api[] api; " + member + " }")).isEmpty();
        assertThat(calls(HEADER + "class Outer<Api> { Api api; " + member + " }")).isEmpty();
        assertThat(calls(HEADER + "class Outer { Api api; class Mid { Unknown api; " + member + " } }")).isEmpty();
        assertThat(calls(HEADER + body)).extracting(Link::targetId).containsExactly(PAY);
    }

    @Test void lexicalDepthIsBoundedAtSixteenMembers() throws Exception {
        var source = new StringBuilder(HEADER + "class Outer { Api api; ");
        var name = new StringBuilder("java.method:p.Outer");
        for (int i = 0; i < 16; i++) {
            source.append("class N").append(i).append(" { ");
            name.append(".N").append(i);
        }
        var links = calls(source + "void run() { api.pay(); } class Overflow { void run() { api.pay(); } }"
                + "}".repeat(17));
        assertThat(links).extracting(Link::sourceId).containsExactly(name + "#run()");
        assertThat(new JavaSourceRetrievalPlugin().descriptor().version()).isEqualTo("0.1.15");
    }

    @Test void unknownNearerInheritedFieldCannotExposeMoreDistantType() throws Exception {
        write(project, ROOT + "p/Base.java", """
                package p;
                class Base { Other api; }
                class Parent extends Base { Missing api; }
                """);
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner extends Parent { void run() { api.pay(); } }
                    class Control extends Base { void run() { api.pay(); } }
                }
                """);
        assertThat(links).extracting(Link::sourceId).containsExactly("java.method:p.Outer.Control#run()");
        assertThat(links.getFirst().targetId()).isEqualTo(OTHER);
    }

    @Test void conflictInAnEnclosingSupertypeIsNotResolvedByInterfaceOrder() throws Exception {
        write(project, ROOT + "p/First.java", "package p; interface First { Other api = null; }");
        write(project, ROOT + "p/Second.java", "package p; interface Second { service.Api api = null; }");
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Both implements First, Second { class Inner { void run() { api.pay(); } } }
                    class One implements First { class Inner { void run() { api.pay(); } } }
                }
                """);
        assertThat(links).extracting(Link::sourceId).containsExactly("java.method:p.Outer.One.Inner#run()");
        assertThat(links.getFirst().targetId()).isEqualTo(OTHER);
        assertThat(keys).contains("field:p.First#api", "field:p.Second#api");
    }

    @Test void introducingAnImportConflictOrTypeParameterInvalidatesInheritedFieldProof() throws Exception {
        String source = "package p; class Outer extends base.Base { class Inner { void run() { api.pay(); } } }";
        String base = "package base; import service.Api; public class Base { protected Api api; }";
        write(project, ROOT + "base/Base.java", base);
        assertThat(calls(source)).extracting(Link::targetId).containsExactly(PAY);
        var original = keys;
        var profile = profile(project, Map.of("java", List.of("src/main/java")));
        for (String conflict : List.of(base.replace("class Base", "class Base<Api>"),
                base.replace("import service", "import other.Api; import service"))) {
            write(project, ROOT + "base/Base.java", conflict);
            assertThat(calls(source)).isEmpty();
            var owner = artifacts(project, profile).artifacts().stream()
                    .filter(a -> a.id().equals("java.class:base.Base")).findFirst().orElseThrow();
            String blocker = "field-type-shadow:base.Base#Api";
            assertThat(original).contains(blocker);
            assertThat(keys).contains(blocker);
            assertThat(JavaResolutionKeys.keysAffectedBy(owner)).contains(blocker);
        }
    }

    @Test void enhancedForBindsOnlyInsideItsBody() throws Exception {
        write(project, ROOT + "service/Api.java",
                "package service; public class Api { public p.Other[] pay() { return null; } }");
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner {
                        void loop() {
                            for (Other api : api.pay())
                                api.pay();
                            api.pay();
                        }
                        void blocked() {
                            for (var api : api.pay()) {
                                api.pay();
                            }
                        }
                    }
                }
                """);
        assertThat(links).filteredOn(l -> l.targetId().equals(OTHER)).singleElement().satisfies(l -> {
            assertThat(l.sourceId()).isEqualTo("java.method:p.Outer.Inner#loop()");
            assertThat(l.evidence()).singleElement().satisfies(e -> assertThat(e.lineStart()).isEqualTo(6));
        });
        assertThat(links).filteredOn(l -> l.targetId().equals(PAY))
                .flatExtracting(Link::evidence).extracting(e -> e.lineStart()).containsExactlyInAnyOrder(5, 7, 10);
        assertThat(links).allMatch(l -> Set.of(PAY, OTHER).contains(l.targetId()));
    }

    @Test void resourceShadowsOnlyInLaterResourcesAndTryBody() throws Exception {
        write(project, ROOT + "p/Other.java", """
                package p;
                class Other implements AutoCloseable {
                    public void close() {}
                    Other pay() { return this; }
                }
                """);
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner {
                        void resources() {
                            try (Other api = new Other();
                                 Other next = api.pay()) {
                                api.pay();
                            } catch (RuntimeException ex) {
                                api.pay();
                            } finally {
                                api.pay();
                            }
                            api.pay();
                        }
                        void caught() {
                            try (Other api = new Other()) {
                                api.pay();
                            } catch (RuntimeException api) {
                                api.pay();
                            }
                        }
                    }
                }
                """);
        assertThat(links).filteredOn(l -> l.targetId().equals(PAY))
                .flatExtracting(Link::evidence).extracting(e -> e.lineStart()).containsExactlyInAnyOrder(9, 11, 13);
        assertThat(links).filteredOn(l -> l.targetId().equals(OTHER))
                .flatExtracting(Link::evidence).extracting(e -> e.lineStart()).containsExactlyInAnyOrder(6, 7, 17);
        assertThat(links).filteredOn(l -> l.sourceId().endsWith("#caught()"))
                .extracting(Link::targetId).containsExactly(OTHER);
    }

    @Test void liveAnnotationsUseOnlyCallerLexicalScopes() throws Exception {
        String source = """
                package p;
                import org.junit.jupiter.api.Test;
                class Outer {
                    class Sibling { @interface Test {} }
                    class Inner {
                        @Test void valid() {}
                        @Test <Test> void generic() {}
                    }
                    class Shadow { @interface Test {} @Test void hidden() {} }
                    class BaseChild extends Missing {
                        @Test void inherited() {}
                        @org.junit.jupiter.api.Test void explicit() {}
                        class Deep { @Test void deeper() {} }
                    }
                    class Generic<Test> { @Test void blocked() {} }
                }
                """;
        write(project, FILE, source);
        var profile = profile(project, Map.of("java", List.of("src/main/java")));
        var methods = artifacts(project, profile).artifacts().stream()
                .filter(a -> FILE.equals(a.sourceLocation()) && a.kind().equals("java.method")).toList();
        var provider = new JavaInvocation();
        assertThat(methods).hasSize(7);
        for (var method : methods) {
            assertThat(provider.methodLine(method, source)).as(method.id()).isPositive();
            var names = provider.annotationNames(method, source);
            if (Set.of("valid", "explicit").contains(method.name()))
                assertThat(names).as(method.id()).containsExactly("org.junit.jupiter.api.Test");
            else assertThat(names).as(method.id()).isEmpty();
        }
    }

    @Test void selfInitializersCannotCallEitherOuterOrUninitializedReceiver() throws Exception {
        write(project, ROOT + "p/Other.java", """
                package p;
                class Other implements AutoCloseable {
                    public void close() {}
                    Other pay() { return this; }
                }
                """);
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner {
                        void resource() { try (Other api = api.pay()) {} }
                        void local() { Other api = api.pay(); }
                        void inferred() { var api = api.pay(); }
                        void wrapped() { Other api = (api).pay(); }
                        void loop() { for (Other api = api.pay();;) break; }
                        void valid() {
                            api.pay();
                            Other api = new Other();
                            api.pay();
                        }
                    }
                }
                """);
        assertThat(links).extracting(Link::sourceId)
                .containsOnly("java.method:p.Outer.Inner#valid()");
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(PAY, OTHER);
    }

    @Test void liveQualifiedAnnotationRequiresAnUnshadowedPackagePrefix() throws Exception {
        String member = """
                class Inner extends Missing {
                    @org.junit.jupiter.api.Test void run() {}
                }
                """;
        String outer = "class Outer { " + member + " }";
        String impostor = """
                class org {
                    class junit { class jupiter { class api { @interface Test {} } } }
                }
                """;
        assertLiveNames("class Outer { class Sibling { " + impostor + " } " + member + " }",
                Set.of("org.junit.jupiter.api.Test"));
        assertLiveNames("class Outer { " + impostor + member + " }", Set.of());
        assertLiveNames("import fake.org; " + outer, Set.of());
        assertLiveNames(outer + impostor, Set.of());
        assertLiveNames("class Outer<org> { " + member + " }", Set.of());
        assertLiveNames(outer.replace("void run", "<org> void run"), Set.of());
    }

    private void assertLiveNames(String body, Set<String> expected) throws IOException {
        String source = "package p; " + body;
        write(project, FILE, source);
        var profile = profile(project, Map.of("java", List.of("src/main/java")));
        var methods = artifacts(project, profile).artifacts().stream()
                .filter(a -> FILE.equals(a.sourceLocation()) && a.kind().equals("java.method")).toList();
        assertThat(methods).hasSize(1);
        var method = methods.getFirst();
        assertThat(method.id()).isEqualTo("java.method:p.Outer.Inner#run()");
        var provider = new JavaInvocation();
        assertThat(provider.methodLine(method, source)).isPositive();
        assertThat(provider.annotationNames(method, source)).as(body).isEqualTo(expected);
    }

    @Test void uninitializedResourceAlsoShadowsSameNamedType() throws Exception {
        write(project, ROOT + "p/api.java", """
                package p;
                class api {
                    static Other pay() { return null; }
                }
                """);
        var links = calls(HEADER + """
                class Outer {
                    Api api;
                    class Inner {
                        void resource() { try (Other api = api.pay()) {} }
                        void local() { Other api = api.pay(); }
                        void valid() { api.pay(); }
                    }
                }
                """);
        assertThat(links).extracting(Link::targetId).containsExactly(PAY);
        assertThat(links.getFirst().sourceId()).isEqualTo("java.method:p.Outer.Inner#valid()");
    }

    @Test void inheritedQualifiedPrefixIsNotAJavaPackage() throws Exception {
        String impostor = """
                class Base {
                    static class org {
                        static class junit {
                            static class jupiter {
                                static class api {
                                    @interface Nested {}
                                    @interface Test {}
                                }
                            }
                        }
                    }
                }
                """;
        String member = """
                @org.junit.jupiter.api.Nested class Inner {
                    @org.junit.jupiter.api.Test void run() {}
                }
                """;

        assertLiveNames(impostor + "class Outer extends Base {" + member + "}", Set.of());
        assertLiveNames(impostor + "class Middle extends Base {} class Outer extends Middle {"
                + member + "}", Set.of());
        assertLiveNames(impostor + "class Outer extends p.Base {" + member + "}", Set.of());
        assertLiveNames(impostor + "class Outer {" + member.replace("Inner", "Inner extends Base")
                + "}", Set.of());
        assertLiveNames(impostor.replace("class Base", "interface Base") + "class Outer implements Base {"
                + member + "}", Set.of());
        assertLiveNames(impostor + "class Outer {" + member + "}", Set.of("org.junit.jupiter.api.Test"));
        assertLiveNames(impostor + "class Outer extends external.Base {" + member + "}",
                Set.of("org.junit.jupiter.api.Test"));
        assertLiveNames("class Outer extends p.Missing {" + member + "}", Set.of("org.junit.jupiter.api.Test"));
        String inheritedBase = "class A {" + impostor.replace("class Base", "static class Base") + "} class B extends A {} ";
        assertLiveNames(inheritedBase + "class Outer extends B.Base {" + member + "}", Set.of());
    }
}
