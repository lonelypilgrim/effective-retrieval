package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.plugin.java.JavaCallLinkTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GenericReceiverTest {
    private static final String ROOT = "src/main/java/";
    private static final String CHILD = ROOT + "p/Child.java";
    private static final String CALLS = "void run() { mapper.save(); this.mapper.save(); }";
    private static final String PORT = "java.method:p.Port#save()";
    private static final String ROW = "java.method:p.Row#save()";
    @TempDir Path project;
    private Set<String> keys;

    private void source(String path, String content) throws IOException {
        write(project, ROOT + path + ".java", content);
    }

    @BeforeEach void declarations() throws IOException {
        source("p/Base", "package p; public class Base<M,E> { protected M mapper; }");
        source("p/Port", "package p; public interface Port { void save(); }");
        source("p/Row", "package p; public class Row { public void save() {} }");
        source("p/M", "package p; public class M { public void save() {} }");
    }

    private List<Link> graph(String child) throws IOException {
        write(project, CHILD, "package p; " + child);
        var profile = profile(project, Map.of("java", List.of("src/main/java")));
        var declarations = artifacts(project, profile).artifacts();
        assertThat(declarations).anyMatch(a -> a.id().equals("java.class:p.Child"));
        var context = linkContext(profile, declarations);
        var result = new JavaCallLinkExtractor().extract(context);
        keys = context.consultedResolutionKeysByFile().getOrDefault(CHILD, Set.of());
        return result.stream().filter(l -> l.type().equals("calls") && l.sourceId().contains(":p.Child")
                && l.fields().get("callKind").equals("method")).toList();
    }

    private List<Link> both(String parent) throws IOException {
        return graph("class Child extends " + parent + " { " + CALLS + " }");
    }

    @Test void directBindingsPreserveIndependentRangesAndEvidence() throws Exception {
        var calls = graph("""
                class Child extends Base<Port,Row> {
                    void submit() {
                        mapper.save();
                        this.mapper
                            .save();
                        mapper.save();
                    }
                }
                """);
        assertThat(calls).hasSize(3).allSatisfy(link -> {
            assertThat(link.sourceId()).isEqualTo("java.method:p.Child#submit()");
            assertThat(link.targetId()).isEqualTo(PORT);
            assertThat(link.producer()).isEqualTo("java-source");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.fields()).containsEntry("targetResolution", "must")
                    .containsEntry("targetPrecision", "exact-member")
                    .containsEntry("invocationForm", "direct")
                    .containsEntry("candidateCount", 1)
                    .containsEntry("sourcePath", CHILD);
            assertThat(link.evidence()).singleElement().satisfies(e -> {
                assertThat(e.sourcePath()).isEqualTo(CHILD);
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
            });
        });
        assertThat(calls).extracting(l -> List.of(l.evidence().getFirst().lineStart(),
                l.evidence().getFirst().lineEnd())).containsExactlyInAnyOrder(List.of(3,3), List.of(4,5), List.of(6,6));
        assertThat(keys).contains("field:p.Base#mapper", "type:p.Port", "method:p.Port#save#0");
    }

    @Test void reversedSlotsComposeInTheDeclaringPackageEvenWithHomonyms() throws Exception {
        source("base/Base", "package base; public class Base<E,M> { public M mapper; }");
        source("bridge/Mid", """
                package bridge;
                import base.Base;
                import p.Row;
                public class Mid<X,Y> extends Base<Y,X> {}
                """);
        source("other/Mid", "package other; public class Mid<T,U> extends p.Base<U,T> {}");
        var links = graph("import bridge.Mid; class Child extends Mid<Port,Row> { " + CALLS + " }");
        assertThat(links).extracting(Link::targetId).containsExactly(PORT, PORT);
        assertThat(keys).contains("type:base.Base", "type:bridge.Mid", "field:bridge.Mid#mapper",
                "field:base.Base#mapper", "simpleName:Port");
    }

    @Test void concreteArgumentOfIntermediateBelongsToItsOwnImports() throws Exception {
        source("api/Port", "package api; public class Port { public void save() {} }");
        source("q/Mid", "package q; import api.Port; public class Mid<X> extends p.Base<Port,X> {}");
        assertThat(both("q.Mid<Row>")).extracting(Link::targetId)
                .containsExactly("java.method:api.Port#save()", "java.method:api.Port#save()");
        assertThat(keys).contains("type:api.Port", "type:q.Port");
    }

    @Test void eighthSlotAndPackageAccessAcrossBothSteps() throws Exception {
        source("p/Base", "package p; class Base<A,B,C,D,E,F,G,M> { M mapper; }");
        source("p/Mid", "package p; class Mid<T> extends Base<Row,Row,Row,Row,Row,Row,Row,T> {}");
        assertThat(both("Mid<Port>")).extracting(Link::targetId).containsExactly(PORT, PORT);
    }

    @Test void crossingAPackageLosesPackageAccessEvenAfterReturning() throws Exception {
        source("p/Base", "package p; public class Base<M,E> { M mapper; }");
        source("q/Mid", "package q; public class Mid<T> extends p.Base<T,p.Row> {}");
        assertThat(both("q.Mid<Port>")).isEmpty();
        assertThat(keys).contains("fvis:p.Base#mapper=package-private");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Base", "Base<Port>", "Base<Port,Row,Port>", "Base<?,Row>", "Base<Port[],Row>",
            "Base<Port,?>", "Base<Port<Row>,Row>", "Base<Missing,Row>", "Base<Port,Missing>",
            "missing.Base<Port,Row>", "Missing<Port,Row>"
    })
    void incompleteOrUnsupportedEdgesNeverResolveToClassM(String parent) throws Exception {
        assertThat(both(parent)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Base<M extends Port,E> { M mapper; }",
            "Base<M,E extends Row> { M mapper; }",
            "Base<M,E> { private M mapper; }",
            "Base<M,E> { static M mapper; }",
            "Base<M,E> { M[] mapper; }",
            "Base<M,E> { M<Row> mapper; }",
            "Base<M,E> { M other; }",
            "Base<M,E> extends Child { M mapper; }"
    })
    void requireAnAccessibleInstanceFormalOnAnAcyclicChain(String declaration) throws Exception {
        source("p/Base", "package p; class " + declaration);
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @Test void ninthSlotExceedsBoundEvenWhenFirstSlotWouldResolve() throws Exception {
        source("p/Base", "package p; class Base<M,B,C,D,E,F,G,H,I> { M mapper; }");
        assertThat(both("Base<Port,Row,Row,Row,Row,Row,Row,Row,Row>")).isEmpty();
    }

    @Test void thirdStepNeverFallsThroughToAClassNamedAfterTheFormal() throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> {}");
        source("p/Next", "package p; class Next<X> extends Mid<X> {}");
        assertThat(both("Next<Port>")).isEmpty();
    }

    @Test void callerTypeVariableIsNotAnActualEvenWithALocalCandidate() throws Exception {
        assertThat(graph("class Child<Port> extends Base<Port,Row> { " + CALLS + " }")).isEmpty();
    }

    @Test void ownFormalNeverResolvesBySimpleName() throws Exception {
        assertThat(graph("class Child<M> { M mapper; " + CALLS + " }")).isEmpty();
    }

    @Test void actualMayItselfBeARealClassNamedMInTheChildScope() throws Exception {
        assertThat(both("Base<M,Row>")).extracting(Link::targetId)
                .containsExactly("java.method:p.M#save()", "java.method:p.M#save()");
    }

    @ParameterizedTest
    @ValueSource(strings = {"private Row mapper;", "Missing mapper;", "Missing[] mapper;", "private X mapper;"})
    void nearerUnsupportedMemberStopsLookup(String nearer) throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> { " + nearer + " }");
        assertThat(both("Mid<Port>")).isEmpty();
    }

    @Test void aNearerFormalReplacesTheFartherOne() throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<Row,X> { X mapper; }");
        assertThat(both("Mid<Port>")).extracting(Link::targetId).containsExactly(PORT, PORT);
    }

    @Test void actualLocalAndParameterShadowOnlyBareUses() throws Exception {
        var links = graph("""
                class Child extends Base<Port,Row> {
                    void param(Row mapper) { mapper.save(); this.mapper.save(); }
                    void local() { Row mapper = null; mapper.save(); this.mapper.save(); }
                    void unknown(Missing mapper) { mapper.save(); this.mapper.save(); }
                }
                """);
        assertThat(links).filteredOn(l -> l.targetId().equals(ROW)).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.method:p.Child#param(Row)", "java.method:p.Child#local()");
        assertThat(links).filteredOn(l -> l.targetId().equals(PORT)).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.method:p.Child#param(Row)", "java.method:p.Child#local()",
                        "java.method:p.Child#unknown(Missing)");
        assertThat(links).hasSize(5);
    }

    @Test void scopeEndsAtBlockAndStartsAtDeclaration() throws Exception {
        var links = graph("""
                class Child extends Base<Port,Row> {
                    void after() { { Row mapper = null; } mapper.save(); }
                    void before() { mapper.save(); Row mapper = null; }
                }
                """);
        assertThat(links).extracting(Link::targetId).containsExactly(PORT, PORT);
    }

    @Test void excludeUnsupportedLexicalContextsAndShadowing() throws Exception {
        var links = graph("""
                class Child extends Base<Port,Row> {
                    Child() { mapper.save(); this.mapper.save(); }
                    static void bad() { mapper.save(); this.mapper.save(); }
                    void test(Object arg) {
                        Runnable task = () -> { mapper.save(); this.mapper.save(); };
                        if (arg instanceof Row mapper) mapper.save();
                        try {} catch (Exception mapper) { mapper.save(); }
                        class Local { void invoke() { mapper.save(); } }
                    }
                    class Inner extends Base<Port,Row> { void invoke() { mapper.save(); this.mapper.save(); } }
                }
                """);
        assertThat(links).isEmpty();
    }

    @Test void competingInterfaceCannotSupplyOrDisambiguateAReceiver() throws Exception {
        source("p/Other", "package p; interface Other { Row mapper = null; }");
        assertThat(both("Base<Port,Row> implements Other")).isEmpty();
    }

    @Test void unimportedGlobalHomonymCannotFillTheMissingArgument() throws Exception {
        source("q/Only", "package q; public class Only { public void save() {} }");
        assertThat(both("Base<Only,Row>")).isEmpty();
        assertThat(keys).contains("type:p.Only", "simpleName:Only");
    }

    @Test void ambiguousExplicitImportsAreNotLastWins() throws Exception {
        source("q/Port", "package q; public interface Port { void save(); }");
        assertThat(graph("import p.Port; import q.Port; class Child extends Base<Port,Row> { " + CALLS + " }"))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Base", "Port", "Child"})
    void duplicateSourcesDoNotProveOneDeclaration(String type) throws Exception {
        String body = switch (type) {
            case "Base" -> "class Base<M,E> { M mapper; }";
            case "Port" -> "interface Port { void save(); }";
            default -> "class Child extends Base<Row,Port> {}";
        };
        source("duplicate/" + type, "package p; " + body);
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "private void save() {}", "void save(int n) {}", "static void save() {}",
            "void save() {} void save(String s) {}"
    })
    void requireOneEligibleTargetAndExactArity(String members) throws Exception {
        source("p/Port", "package p; class Port { " + members + " }");
        assertThat(both("Base<Port,Row>")).isEmpty();
        assertThat(keys).contains("method:p.Port#save#*");
    }

    @Test void inaccessibleTargetMethodAcrossPackagesIsRejected() throws Exception {
        source("q/Port", "package q; public class Port { protected void save() {} }");
        assertThat(both("Base<q.Port,Row>")).isEmpty();
    }

    @Test void sameArityOverloadsAreNotAnExactCallOrAClassFallback() throws Exception {
        source("p/Port", "package p; interface Port { void save(String s); void save(Row row); }");
        assertThat(graph("class Child extends Base<Port,Row> { void run() { mapper.save(null); } }")).isEmpty();
    }

    @Test void parameterizedCallPreservesExactTargetIdentity() throws Exception {
        source("p/Port", "package p; interface Port { void save(Row row); }");
        var calls = graph("class Child extends Base<Port,Row> { void run(Row r) { this.mapper.save(r); } }");
        assertThat(calls).singleElement().satisfies(link -> {
            assertThat(link.sourceId()).isEqualTo("java.method:p.Child#run(Row)");
            assertThat(link.targetId()).isEqualTo("java.method:p.Port#save(Row)");
        });
    }

    @Test void unsupportedBindingsDoNotHideOrdinaryStaticCalls() throws Exception {
        source("p/Utility", "package p; class Utility { static void save() {} }");
        var calls = graph("""
                class Child<T> extends Base<T,Row> {
                    void run() { Utility.save(); mapper.save(); this.mapper.save(); }
                }
                """);
        assertThat(calls).extracting(Link::targetId).containsExactly("java.method:p.Utility#save()");
    }

    @Test void unresolvedEdgeDoesNotSuppressInheritedConcreteMembers() throws Exception {
        source("p/Base", "package p; class Base<M,E> { M mapper; Row other; }");
        var calls = graph("""
                class Child<T> extends Base<T,Row> {
                    void run() { other.save(); this.other.save(); mapper.save(); }
                }
                """);
        assertThat(calls).extracting(Link::targetId).containsExactly(ROW, ROW);
    }

    @Test void methodTypeParameterShadowIsNotAClassButThisStillBinds() throws Exception {
        var calls = graph("""
                class Child extends Base<Port,Row> {
                    <M> void run(M mapper) { mapper.save(); this.mapper.save(); }
                }
                """);
        assertThat(calls).extracting(Link::targetId).containsExactly(PORT);
    }

    @Test void nonGenericBridgeCanFixTheActualInItsOwnHeader() throws Exception {
        source("p/Mid", "package p; class Mid extends Base<Port,Row> {}");
        assertThat(both("Mid")).extracting(Link::targetId).containsExactly(PORT, PORT);
    }

    @Test void intermediateClassVariableBeatsBoundClassWithTheSameName() throws Exception {
        source("p/Mid", "package p; class Mid<Port> extends Base<Port,Port> {}");
        assertThat(both("Mid<Row>")).extracting(Link::targetId).containsExactly(ROW, ROW);
    }

    @Test void duplicateFieldAndDuplicateMethodAreNotUniqueProofs() throws Exception {
        source("p/Base", "package p; class Base<M,E> { M mapper; E mapper; }");
        assertThat(both("Base<Port,Row>")).isEmpty();
        source("p/Base", "package p; class Base<M,E> { M mapper; }");
        source("p/Port", "package p; interface Port { void save(); void save(); }");
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @Test void inaccessibleParentDoesNotGrantProtectedFieldAccess() throws Exception {
        source("q/Other", "package q; class Other<M> { protected M mapper; }");
        assertThat(both("q.Other<Port>")).isEmpty();
    }

    @Test void namedArgumentCannotBeAnImportedNestedClass() throws Exception {
        source("q/Outer", "package q; public class Outer { public static class Api { public void save() {} } }");
        assertThat(graph("import q.Outer.Api; class Child extends Base<Api,Row> { " + CALLS + " }")).isEmpty();
    }

    @Test void nonPublicActualCannotBeImportedAcrossPackages() throws Exception {
        source("q/Api", "package q; class Api { public void save() {} }");
        assertThat(graph("import q.Api; class Child extends Base<Api,Row> { " + CALLS + " }")).isEmpty();
    }

    @Test void missingParentCannotUseAnUnrelatedPackageEvenWhenUniqueGlobally() throws Exception {
        source("q/Remote", "package q; public class Remote<A> { protected A mapper; }");
        assertThat(both("Remote<Port>")).isEmpty();
        assertThat(keys).contains("type:p.Remote", "simpleName:Remote");
    }

    @Test void rawGenericActualIsNotAConcreteBinding() throws Exception {
        source("p/Port", "package p; interface Port<V> { void save(); }");
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @Test void ordinaryArgumentsCannotCertifyInferenceOrAnInheritedOverload() throws Exception {
        source("p/Port", "package p; interface Port { <V> void save(V v); }");
        String call = "class Child extends Base<Port,Row> { void run(Row r) { mapper.save(r); } }";
        assertThat(graph(call)).isEmpty();
        source("p/Other", "package p; interface Other { void save(Row r); }");
        source("p/Port", "package p; interface Port extends Other { void save(Object o); }");
        assertThat(graph(call)).isEmpty();
    }

    @Test void ownArrayFieldHidesFormalWithoutCallingElementMethod() throws Exception {
        assertThat(graph("class Child extends Base<Port,Row> { Row[] mapper; " + CALLS + " }")).isEmpty();
    }

    @Test void nearerHiddenTypeNeedsMoreThanGlobalSimpleName() throws Exception {
        source("q/Missing", "package q; public class Missing { public void save() {} }");
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> { Missing mapper; }");
        assertThat(both("Mid<Port>")).isEmpty();
    }

    @Test void closerConcreteFieldStillWins() throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> { Row mapper; }");
        assertThat(both("Mid<Port>")).extracting(Link::targetId).containsExactly(ROW, ROW);
        assertThat(graph("class Child extends Base<Port,Row> { Row mapper; " + CALLS + " }"))
                .extracting(Link::targetId).containsExactly(ROW, ROW);
    }

    @Test void blockingInterfaceDoesNotSuppressUnrelatedTypeReceivers() throws Exception {
        source("p/Utility", "package p; class Utility { static void save() {} }");
        assertThat(graph("""
                class Child extends Base<Port,Row> implements MissingRole {
                    void run() { Utility.save(); mapper.save(); this.mapper.save(); }
                }
                """)).extracting(Link::targetId).containsExactly("java.method:p.Utility#save()");
    }

    @Test void missingImportedParentCannotBeReplacedWithPackageHomonym() throws Exception {
        assertThat(graph("import absent.Base; class Child extends Base<Port,Row> { " + CALLS + " }")).isEmpty();
        assertThat(keys).contains("type:absent.Base");
    }

    @Test void cycleThroughIntermediateWithDistinctFormalNamesCannotResolve() throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> {}");
        source("p/Base", "package p; class Base<M,E> extends Mid<M> { protected M mapper; }");
        assertThat(both("Mid<Port>")).isEmpty();
    }

    @Test void cycleAboveTheDeclaringFieldCannotProveAnEdge() throws Exception {
        source("p/Base", "package p; class Base<M,E> extends Above { protected M mapper; }");
        source("p/Above", "package p; class Above extends Child {}");
        assertThat(both("Base<Port,Row>")).isEmpty();
        source("p/Above", "package p; class Above extends More {}");
        source("p/More", "package p; class More extends Base<Port,Row> {}");
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @Test void packageLocalActualInPublicBridgeRemainsInaccessibleToCaller() throws Exception {
        source("q/Api", "package q; class Api { public void save() {} }");
        source("q/Bridge", "package q; public class Bridge extends p.Base<Api,p.Row> {}");
        assertThat(both("q.Bridge")).isEmpty();
        source("q/Api", "package q; public class Api { public void save() {} }");
        assertThat(both("q.Bridge")).extracting(Link::targetId)
                .containsExactly("java.method:q.Api#save()", "java.method:q.Api#save()");
    }

    @Test void nonGenericBridgeRespectsLexicalLocalLifetime() throws Exception {
        source("p/Mid", "package p; class Mid extends Base<Port,Row> {}");
        var calls = graph("""
                class Child extends Mid {
                    void run() {
                        mapper.save();
                        { Row mapper = null; mapper.save(); this.mapper.save(); }
                        mapper.save();
                    }
                }
                """);
        assertThat(calls).extracting(l -> List.of(l.evidence().getFirst().lineStart(), l.targetId()))
                .containsExactlyInAnyOrder(List.of(3, PORT), List.of(4, ROW), List.of(4, PORT), List.of(5, PORT));
    }

    @Test void validateAncestrySeparatelyFromSubstitutionDepth() throws Exception {
        source("p/Mid", "package p; class Mid<X> extends Base<X,Row> {}");
        source("p/Base", "package p; class Base<M,E> extends Above { M mapper; }");
        source("p/Above", "package p; class Above extends More {}");
        source("p/More", "package p; class More {}");
        assertThat(both("Base<Port,Row>")).extracting(Link::targetId).containsExactly(PORT, PORT);
        assertThat(both("Mid<Port>")).extracting(Link::targetId).containsExactly(PORT, PORT);
        source("p/More", "package p; class More extends Mid<Port> {}");
        assertThat(both("Mid<Port>")).isEmpty();
        source("p/More", "package p; class More extends Missing {}");
        assertThat(both("Base<Port,Row>")).isEmpty();
    }

    @Test void ancestryHeaderBudgetIsIndependentAndFailsClosed() throws Exception {
        source("p/Base", "package p; class Base<M,E> extends Above1 { M mapper; }");
        for (int i = 1; i < 8; i++) {
            source("p/Above" + i, "package p; class Above" + i + " extends Above" + (i + 1) + " {}");
        }
        source("p/Above8", "package p; class Above8 {}");
        assertThat(both("Base<Port,Row>")).extracting(Link::targetId).containsExactly(PORT, PORT);
        source("p/Above8", "package p; class Above8 extends Above9 {}");
        source("p/Above9", "package p; class Above9 {}");
        assertThat(both("Base<Port,Row>")).isEmpty();
    }
}
