package io.effective.retrieval.plugin.junit;

import static io.effective.retrieval.plugin.junit.JUnitIdentityTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NestedIdentityTest {
    @TempDir Path project;
    private static final String IMPORTS = """
            package p;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.params.ParameterizedTest;
            """;
    private static final String OWNER = "p.Pay.Inner";
    private final JUnitIdentityTest fixture = new JUnitIdentityTest();

    private List<Artifact> parse(String source) throws Exception {
        var file = project.resolve(PATH);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return new JUnitTestArtifactExtractor().extractWithDiagnostics(project, null, null).artifacts();
    }

    @Test void directOwnersRemainDistinctAcrossSiblingsAndDepth() throws Exception {
        var tests = parse(IMPORTS + """
                class Pay {
                    @Test void run() {}
                    @Nested class Left {
                        @Test void run() {}
                        @Nested class Deep {
                            @ParameterizedTest
                            void
                            run(int n) {
                            }
                        }
                    }
                    @Nested class Right { @Test void run() {} }
                }
                class PayTest extends Pay {}
                """);
        assertThat(tests).extracting(Artifact::qualifiedName).containsExactly(
                "p.Pay#run", "p.Pay.Left#run", "p.Pay.Left.Deep#run", "p.Pay.Right#run", "p.PayTest#run");
        assertThat(tests.getFirst().fields()).containsOnlyKeys("testClass");
        assertThat(tests.getLast().evidence().getFirst().confidence()).isEqualTo(Confidence.HEURISTIC);
        for (var nested : tests.subList(1, 4)) {
            assertThat(nested.fields()).containsEntry("testClass", "p.Pay")
                    .containsEntry("declaringType", nested.qualifiedName().split("#")[0]);
            assertThat(nested.id()).isEqualTo("test.junit.method:" + nested.qualifiedName());
        }
        var deep = tests.get(2);
        var section = new JUnitMethodStructureProvider().sections(deep,
                new io.effective.retrieval.core.api.plugin.StructureContext(deep, 10)).getFirst();
        assertThat(section.items()).anyMatch(i -> i.label().equals("declaringType")
                && i.value().equals("p.Pay.Left.Deep"));
        var span = tests.get(2).evidence().getFirst();
        assertThat(span.sourcePath()).isEqualTo(PATH);
        assertThat(span.lineStart()).isEqualTo(12);
        assertThat(span.lineEnd()).isEqualTo(13);
        assertThat(span.precision()).isEqualTo(RANGE);
    }

    @Test void qualifiedNamesAtDepthLimit() throws Exception {
        var source = new StringBuilder("class Outer {");
        var name = new StringBuilder("Outer");
        for (int i = 1; i <= 16; i++) {
            source.append("@org.junit.jupiter.api.Nested class Level").append(i).append(" {");
            name.append(".Level").append(i);
        }
        var tests = parse(source + """
                @org.junit.jupiter.api.Test void run() {}
                @org.junit.jupiter.api.Nested class TooDeep {
                    @org.junit.jupiter.params.ParameterizedTest void other(int n) {}
                }
                """ + "}".repeat(17));
        assertThat(tests).extracting(Artifact::qualifiedName).containsExactly(name + "#run");
    }

    @Test void neverFlattenUnsupportedOrOverloadedMembers() throws Exception {
        var tests = parse(IMPORTS + """
                class Pay {
                    @Test void keep() {}
                    class Missing { @Nested class Deep { @Test void missing() {} } }
                    @Nested static class Static { @Test void stat() {} }
                    @Nested private class Private { @Test void hidden() {} }
                    @other.Nested class Wrong { @Test void wrong() {} }
                    @Nested class Inner {
                        @other.Test void fake() {}
                        @org.junit.Test void vintage() {}
                        @Test static void invalid() {}
                        @Test private void secret() {}
                        @Test int value() { return 1; }
                        @Test void run() {} @ParameterizedTest void run(int i) {}
                        @Test void overloaded() {} void overloaded(int i) {}
                    }
                    void helper() { @Nested class Local { @Test void local() {} } }
                    Object o = new Object() { @Test void anonymous() {} };
                }
                """);
        assertThat(tests).extracting(Artifact::id).containsExactly("test.junit.method:p.Pay#keep");
    }

    @Test void simpleAnnotationsNeedUniqueExplicitImports() throws Exception {
        String body = "class Pay { @Nested class Inner { @Test void run() {} } }";
        assertThat(parse("import org.junit.jupiter.api.*;" + body)).isEmpty();
        assertThat(parse(IMPORTS + "import other.Test;" + body)).isEmpty();
        assertThat(parse(IMPORTS + "import other.Nested;" + body)).isEmpty();
        assertThat(parse(IMPORTS + body + "@interface Nested {}")).isEmpty();
        assertThat(parse(IMPORTS + body + "@interface Test {}")).isEmpty();
        assertThat(parse(IMPORTS + "import other.ParameterizedTest;" +
                body.replace("@Test", "@ParameterizedTest"))).isEmpty();
        assertThat(parse(IMPORTS + body.replace("@Test", "@org.junit.jupiter.params.ParameterizedTest")))
                .extracting(Artifact::qualifiedName).containsExactly(OWNER + "#run");
    }

    private List<Link> links(Artifact... artifacts) {
        var profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
        return new JUnitSiblingLinkExtractor().extract(new LinkContext(profile, query -> { throw new AssertionError(); },
                List.of(artifacts), LinkExtractionScope.PROJECT_WIDE));
    }

    @Test void requireUniqueSameFileSiblingAndConsistentProof() throws Exception {
        var test = parse(IMPORTS + "class Pay { @Nested class Inner { @Test void run() {} } }").getFirst();
        var fields = Map.<String,Object>of("testScope", true, "containingType", OWNER);
        var id = "java.method:" + OWNER + "#run()";
        var evidence = fixture.proof(JAVA, 5, 5);
        var method = fixture.method(id, JAVA, PATH, GEN, fields, evidence);
        var outer = fixture.method(METHOD, JAVA, PATH, GEN,
                Map.of("testScope", true, "containingType", "p.Pay"), evidence);
        assertThat(links(test, outer)).isEmpty();
        var siblings = links(test, outer, method);
        assertThat(siblings).extracting(Link::targetId).containsExactly(id);
        var edge = siblings.getFirst();
        assertThat(edge.sourceId()).isEqualTo("test.junit.method:p.Pay.Inner#run");
        var annotations = Set.of("org.junit.jupiter.api.Test");
        assertThat(fixture.provider.matches(test, method, edge, 5, annotations)).isTrue();
        assertThat(fixture.matches(test, method, edge, 5)).isFalse();
        assertThat(fixture.provider.matches(test, method, edge, 4, annotations)).isFalse();
        assertThat(fixture.provider.matches(test, method, fixture.sibling(id), 5, annotations)).isFalse();
        var overload = fixture.method(id.replace("()", "(int)"), JAVA, PATH, GEN, fields, evidence);
        assertThat(links(test, method, overload)).isEmpty();
        for (var bad : List.of(
                fixture.method(id, J, PATH, GEN, fields, evidence),
                fixture.method(id, JAVA, "other.java", GEN, fields, evidence),
                fixture.method(id, JAVA, PATH, "old", fields, evidence),
                fixture.method(id, JAVA, PATH, GEN, fields, fixture.proof(J, 5, 5)),
                fixture.method(id, JAVA, PATH, GEN, fields, fixture.proof(JAVA, 5, 6)),
                fixture.method(METHOD, JAVA, PATH, GEN, fields, evidence),
                fixture.method(id, JAVA, PATH, GEN, Map.of("containingType", "p.Pay", "testScope", true), evidence))) {
            assertThat(links(test, bad)).isEmpty();
            assertThat(fixture.provider.matches(test, bad, edge, 5, annotations)).isFalse();
        }
        assertThat(new JUnitRetrievalPlugin().descriptor().version()).isEqualTo("0.1.1");
    }

    @Test void partialOrContradictoryJavaProofCannotAuthorizeANestedJoin() throws Exception {
        var test = parse(IMPORTS + "class Pay { @Nested class Inner { @Test void run() {} } }").getFirst();
        String id = "java.method:" + OWNER + "#run()";
        var fields = Map.<String,Object>of("testScope", true, "containingType", OWNER);
        var method = fixture.method(id, JAVA, PATH, GEN, fields, fixture.proof(JAVA, 5, 5));
        var edge = links(test, method).getFirst();
        var annotations = Set.of("org.junit.jupiter.api.Test");
        assertThat(links(test)).isEmpty();
        assertThat(fixture.provider.matches(test, method, edge, 5, Set.of())).isFalse();
        for (var evidence : List.of(
                new Evidence(JAVA, "elsewhere.java", 5, 5, "run", "proof", EXACT, RANGE),
                new Evidence(JAVA, PATH, null, null, "run", "proof", EXACT, RANGE),
                new Evidence(JAVA, PATH, 5, 5, "run", "proof", Confidence.INFERRED, RANGE),
                new Evidence(JAVA, PATH, 5, 5, "run", "proof", EXACT, EvidencePrecision.FILE_LEVEL),
                fixture.proof(JAVA, 4, 5))) {
            var contradictory = new Artifact(id, method.kind(), "root", "run", method.qualifiedName(),
                    "method", "", PATH, fields, JAVA, GEN, List.of(method.evidence().getFirst(), evidence));
            assertThat(links(test, contradictory)).as(evidence.toString()).isEmpty();
            assertThat(fixture.provider.matches(test, contradictory, edge, 5, annotations)).isFalse();
        }
        for (var metadata : List.<Map<String,Object>>of(
                Map.of("testClass", "p.Pay", "declaringType", 7),
                Map.of("testClass", "p.Unrelated", "declaringType", OWNER),
                Map.of("testClass", "p.Pay", "declaringType", "p.Pay.Other"))) {
            var forged = new Artifact(test.id(), test.kind(), "root", "run", test.qualifiedName(),
                    "test", "", PATH, metadata, J, GEN, test.evidence());
            assertThat(links(forged, method)).isEmpty();
            assertThat(fixture.provider.matches(forged, method, edge, 5, annotations)).isFalse();
        }
    }

    @Test void siblingAndLocalDeclarationsDoNotHideImportedAnnotations() throws Exception {
        var tests = parse(IMPORTS + """
                class Pay {
                    class Unrelated {
                        @interface Test {}
                        @interface Nested {}
                        @interface ParameterizedTest {}
                    }
                    void helper() { class Test {} }
                    @Nested class Inner {
                        @Test void run() {}
                        @ParameterizedTest void data(int i) {}
                    }
                }
                class Other { class Test {} }
                """);
        assertThat(tests).extracting(Artifact::qualifiedName)
                .containsExactly(OWNER + "#run", OWNER + "#data");
        assertThat(tests).allSatisfy(test -> assertThat(test.fields()).containsEntry("declaringType", OWNER));
    }

    @Test void visibleMembersAndTypeParametersHideOnlyTheirOwnNames() throws Exception {
        var tests = parse(IMPORTS + """
                class Pay {
                    @Nested class Inner {
                        @Test <Test> void generic() {}
                        @ParameterizedTest <ParameterizedTest> void param(int i) {}
                        @Test <T> void valid() {}
                        @org.junit.jupiter.api.Test <Test> void explicit() {}
                    }
                    @Nested class Generic<Test> {
                        @Test void genericOwner() {}
                        @Nested class Deep { @Test void hidden() {} }
                    }
                    @Nested class Shadow {
                        @interface Test {}
                        @Test void member() {}
                        @ParameterizedTest void data(int i) {}
                    }
                    @Nested class Middle {
                        @interface Nested {}
                        @Nested class Deep { @Test void wrong() {} }
                        @Test void ok() {}
                    }
                }
                """);
        assertThat(tests).extracting(Artifact::qualifiedName).containsExactly(
                OWNER + "#valid", OWNER + "#explicit", "p.Pay.Shadow#data", "p.Pay.Middle#ok");
    }

    @Test void inheritedMemberAnnotationsCanHideImportsAtAnyLexicalLevel() throws Exception {
        Path base = project.resolve(PATH).resolveSibling("Base.java");
        Files.createDirectories(base.getParent());
        Files.writeString(base, """
                package p;
                class Base {
                    @interface Test {}
                    @interface Nested {}
                    @interface ParameterizedTest {}
                }
                """);
        var tests = parse(IMPORTS + """
                class Pay extends Base {
                    @Test void top() {}
                    @Nested class Wrong { @org.junit.jupiter.api.Test void wrong() {} }
                    @org.junit.jupiter.api.Nested class Inner {
                        @Test void fake() {}
                        @ParameterizedTest void alsoFake(int n) {}
                        @org.junit.jupiter.api.Test void qualified() {}
                    }
                }
                class Clean {
                    @Nested class Mid extends Base {
                        @Test void fake() {}
                        @org.junit.jupiter.api.Test void real() {}
                        @org.junit.jupiter.api.Nested class Deep { @Test void inherited() {} }
                    }
                    @Nested class Unknown implements Missing { @Test void uncertain() {} }
                }
                """);
        assertThat(tests).extracting(Artifact::qualifiedName).containsExactly(
                "p.Pay#top", OWNER + "#qualified", "p.Clean.Mid#real");
    }

    @Test void topLevelSubclassRetainsLegacyIdWithPlainBase() throws Exception {
        var tests = parse(IMPORTS + """
                class Base { void helper() {} }
                class Pay extends Base { @Test void top() {} }
                """);
        assertThat(tests).extracting(Artifact::id).containsExactly("test.junit.method:p.Pay#top");
        assertThat(tests.getFirst().qualifiedName()).isEqualTo("p.Pay#top");
    }

    @Test void qualifiedJupiterSpellingCannotStartWithAVisibleType() throws Exception {
        String member = """
                @org.junit.jupiter.api.Nested class Inner {
                    @org.junit.jupiter.api.Test void run() {}
                    @org.junit.jupiter.params.ParameterizedTest void data(int n) {}
                }
                """;
        String impostor = """
                class org {
                    class junit {
                        class jupiter {
                            class api { @interface Nested {} @interface Test {} }
                            class params { @interface ParameterizedTest {} }
                        }
                    }
                }
                """;
        String body = "class Pay { " + member + " }";
        assertThat(parse(IMPORTS + "class Pay { " + member + impostor + " }")).isEmpty();
        assertThat(parse(IMPORTS + body + impostor)).isEmpty();
        assertThat(parse(IMPORTS + "import fake.org; " + body)).isEmpty();
        assertThat(parse(IMPORTS + "class Pay<org> { " + member + " }")).isEmpty();
        assertThat(parse(IMPORTS + "class Pay extends Unknown { class Sibling { "
                + impostor + " } " + member + " }")).extracting(Artifact::qualifiedName)
                .containsExactly(OWNER + "#run", OWNER + "#data");
    }

    @Test void qualifiedNestedAndMethodAnnotationsHaveSeparateScopes() throws Exception {
        var tests = parse(IMPORTS + """
                class Pay {
                    class org {}
                    @org.junit.jupiter.api.Nested class Fake { @Test void run() {} }
                    @Nested class Inner {
                        @org.junit.jupiter.api.Test void fake() {}
                        @Test void real() {}
                    }
                }
                class Clean {
                    @Nested class Inner {
                        @org.junit.jupiter.api.Test <org> void hidden() {}
                        @org.junit.jupiter.api.Test void visible() {}
                    }
                }
                """);
        assertThat(tests).extracting(Artifact::qualifiedName)
                .containsExactly(OWNER + "#real", "p.Clean.Inner#visible");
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

        for (String ancestry : List.of("extends Base", "extends p.Base", "extends Middle")) {
            String source = IMPORTS + impostor + "class Middle extends Base {} class Pay " + ancestry;
            assertThat(parse(source + " {" + member + "}")).as(ancestry).isEmpty();
        }
        assertThat(parse(IMPORTS + impostor + "class Pay {" + member + "}"))
                .extracting(Artifact::qualifiedName).containsExactly(OWNER + "#run");
        String inherited = member.replace("class Inner", "class Inner extends Base");
        assertThat(parse(IMPORTS + impostor + "class Pay {" + inherited + "}")).isEmpty();
        String contract = impostor.replace("class Base", "interface Base");
        assertThat(parse(IMPORTS + contract + "class Pay implements Base {" + member + "}")).isEmpty();
        for (String parent : List.of("external.Base", "p.Missing")) {
            assertThat(parse(IMPORTS + impostor + "class Pay extends " + parent + " {" + member + "}"))
                    .extracting(Artifact::qualifiedName).containsExactly(OWNER + "#run");
        }
        String inheritedBase = "class A {" + impostor.replace("class Base", "static class Base") + "} class B extends A {} ";
        assertThat(parse(IMPORTS + inheritedBase + "class Pay extends B.Base {" + member + "}")).isEmpty();
    }
}
