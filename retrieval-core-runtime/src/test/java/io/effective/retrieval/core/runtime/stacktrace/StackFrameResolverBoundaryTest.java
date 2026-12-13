package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (US3 — T041 extension) — JDK-namespace BOUNDARY negatives (the I1 pinned-set edges
 * where a prefix test without a package-boundary check would misclassify), constructor-overload
 * line disambiguation, evidence-echo selection, the empty-snapshot degenerate, and the
 * frame-package derivation edges (default package, nested raw `$` form).
 */
class StackFrameResolverBoundaryTest {

    private static final StackTraceParser PARSER = new StackTraceParser();

    private static FrameResolution resolveSingle(GraphSnapshot snapshot, String frameLine) {
        ParsedTrace trace = PARSER.parse(frameLine + "\n");
        assertThat(trace.frames()).hasSize(1);
        return new StackFrameResolver(snapshot).resolveAll(trace.frames()).get(0);
    }

    private static GraphSnapshot anchorOnly() {
        return StackTraceFixtures.builder().javaClass("com.owned.Anchor", "com.owned").build();
    }

    @Test
    void jdkPrefixesMatchOnPackageBoundariesOnlyNeverOnRawStringPrefixes() {
        GraphSnapshot snapshot = anchorOnly();
        // "javafx" raw-prefix-matches "java" but is NOT on a package boundary → third_party.
        assertThat(resolveSingle(snapshot, "\tat javafx.scene.Scene.render(Scene.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        // "javax.netty" raw-prefix-matches "javax.net" but not on a boundary → third_party.
        assertThat(resolveSingle(snapshot, "\tat javax.netty.Channel.go(Channel.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        // "javax.sqlmap" vs the genuine "javax.sql" → third_party.
        assertThat(resolveSingle(snapshot, "\tat javax.sqlmap.Mapper.map(Mapper.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        // "jakarta.*" is NEVER jdk.
        assertThat(resolveSingle(snapshot, "\tat jakarta.servlet.http.HttpServlet.service(HttpServlet.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
    }

    @Test
    void javaxTransactionSplitsExactlyAtTheXaBoundary() {
        GraphSnapshot snapshot = anchorOnly();
        // javax.transaction.xa IS JDK; its parent javax.transaction (JTA) is third-party API.
        assertThat(resolveSingle(snapshot, "\tat javax.transaction.xa.XAResource.commit(XAResource.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat javax.transaction.UserTransaction.begin(UserTransaction.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        // And the other named exclusions stay out while their javax.xml parent stays in.
        assertThat(resolveSingle(snapshot, "\tat javax.xml.soap.SOAPMessage.send(SOAPMessage.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolveSingle(snapshot, "\tat javax.xml.ws.Service.create(Service.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolveSingle(snapshot, "\tat javax.xml.transform.Transformer.transform(Transformer.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat javax.naming.InitialContext.lookup(InitialContext.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
    }

    @Test
    void constructorOverloadsDisambiguateByLineAndEchoTheContainingEvidence() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .constructor("com.x.Foo", "com.x", "String",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 10, 14))
                .constructor("com.x.Foo", "com.x", "String,int",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 16, 22))
                .build();
        FrameResolution byLine = resolveSingle(snapshot, "\tat com.x.Foo.<init>(Foo.java:18)");
        assertThat(byLine.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(byLine.artifactId()).isEqualTo("java.constructor:com.x.Foo#<init>(String,int)");
        // The echoed evidence is the CONTAINING range, not an arbitrary first candidate's.
        assertThat(byLine.evidence().lineStart()).isEqualTo(16);
        assertThat(byLine.evidence().lineEnd()).isEqualTo(22);

        FrameResolution noLine = resolveSingle(snapshot, "\tat com.x.Foo.<init>(Unknown Source)");
        assertThat(noLine.status()).isEqualTo(FrameResolution.STATUS_AMBIGUOUS_OVERLOAD);
        assertThat(noLine.candidates()).hasSize(2);
    }

    @Test
    void constructorFrameWithoutIndexedConstructorsFallsToClassOnlyNotToMethods() {
        // The type has a METHOD literally named like the class but NO constructor artifacts:
        // an <init> frame must not match methods — it falls to class_only.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .method("com.x.Foo", "com.x", "Foo", "",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 30, 32))
                .build();
        FrameResolution resolution = resolveSingle(snapshot, "\tat com.x.Foo.<init>(Foo.java:31)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
        assertThat(resolution.artifactId()).isEqualTo("java.class:com.x.Foo");
    }

    @Test
    void emptySnapshotClassifiesEveryFrameViaTheReasonLadderWithNothingOwned() {
        GraphSnapshot empty = StackTraceFixtures.builder().build();
        StackFrameResolver resolver = new StackFrameResolver(empty);
        assertThat(resolver.ownsPackage("com.x")).isFalse();
        assertThat(resolveSingle(empty, "\tat com.x.Foo.bar(Foo.java:1)").unmappedReason())
                .isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolveSingle(empty, "\tat java.util.HashMap.hash(HashMap.java:1)").unmappedReason())
                .isEqualTo(FrameResolution.REASON_JDK);
    }

    @Test
    void framePackageDerivesFromTheRawBinaryFormUpToTheFirstDollarSegment() {
        // Pure derivation rule (the FRAME side — the artifact side never strips, C1).
        assertThat(StackFrameResolver.framePackage("com.x.Outer$Inner")).isEqualTo("com.x");
        assertThat(StackFrameResolver.framePackage("com.x.Foo")).isEqualTo("com.x");
        assertThat(StackFrameResolver.framePackage("Main")).isEqualTo("");
        assertThat(StackFrameResolver.framePackage("com.x.Outer$Inner$Deepest")).isEqualTo("com.x");
    }

    @Test
    void unmappedNestedClassFrameClassifiesByTheTruePackageNotThePhantomOuterScope() {
        // Owned package com.x; the UNINDEXED nested frame com.x.Gone$Inner derives package com.x
        // (raw $ form) → not_indexed, NOT third_party-via-phantom-package.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Anchor", "com.x")
                .build();
        FrameResolution resolution = resolveSingle(snapshot,
                "\tat com.x.Gone$Inner.run(Gone.java:5)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_UNMAPPED);
        assertThat(resolution.unmappedReason()).isEqualTo(FrameResolution.REASON_NOT_INDEXED);
    }

    @Test
    void defaultPackageOwnershipWorksThroughTheEmptyPackageNameField() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("Main", "")
                .build();
        StackFrameResolver resolver = new StackFrameResolver(snapshot);
        assertThat(resolver.ownsPackage("")).isTrue();
        FrameResolution resolution = resolveSingle(snapshot, "\tat Other.run(Other.java:1)");
        assertThat(resolution.unmappedReason()).isEqualTo(FrameResolution.REASON_NOT_INDEXED);
    }

    @Test
    void resolverOutputIsIndexAlignedWithTheParsedFramesAcrossAMixedTrace() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.A", "com.x")
                .method("com.x.A", "com.x", "a", "",
                        StackTraceFixtures.exactEvidence("src/A.java", 1, 5))
                .build();
        ParsedTrace trace = PARSER.parse("""
                java.lang.RuntimeException: x
                \tat com.x.A.a(A.java:2)
                \tat java.util.List.of(List.java:1)
                \tat com.x.A.missing(A.java:9)
                \tat com.sun.proxy.$Proxy1.run(Unknown Source)
                """);
        var resolutions = new StackFrameResolver(snapshot).resolveAll(trace.frames());
        assertThat(resolutions).hasSize(4);
        assertThat(resolutions.get(0).status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolutions.get(1).unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolutions.get(2).status()).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
        assertThat(resolutions.get(3).unmappedReason()).isEqualTo(FrameResolution.REASON_SYNTHETIC);
        // FR-024: the tally over this mixed list is exact.
        assertThat(StackTraceExplainResult.UnmappedSummary.tally(resolutions))
                .isEqualTo(new StackTraceExplainResult.UnmappedSummary(1, 0, 1, 0, 2));
    }
}
