package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (US1/US2/US3 — T021, T030, T040, T041) — the deterministic resolution ladder over
 * handcrafted graph fixtures: every rung, overload disambiguation, ownership from the
 * {@code packageName} FIELD (C1), the I1 javax split, the M3 no-cross-match guarantee, the PC6
 * null-member short-circuit, and the PCQ2 band separation.
 */
class StackFrameResolverTest {

    private static final StackTraceParser PARSER = new StackTraceParser();

    private static FrameResolution resolveSingle(GraphSnapshot snapshot, String frameLine) {
        ParsedTrace trace = PARSER.parse(frameLine + "\n");
        assertThat(trace.frames()).as("fixture frame must parse: %s", frameLine).hasSize(1);
        return new StackFrameResolver(snapshot).resolveAll(trace.frames()).get(0);
    }

    // ===== T021 — ladder rungs =====

    @Test
    void uniqueNameMatchResolvesExactEvenWithoutALine() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.PatientService", "com.x")
                .method("com.x.PatientService", "com.x", "save", "Patient",
                        StackTraceFixtures.exactEvidence("src/PatientService.java", 40, 62))
                .build();
        FrameResolution resolution = resolveSingle(snapshot,
                "\tat com.x.PatientService.save(Unknown Source)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolution.confidence()).isEqualTo(FrameResolution.CONFIDENCE_EXACT);
        assertThat(resolution.artifactId())
                .isEqualTo("java.method:com.x.PatientService#save(Patient)");
        assertThat(resolution.evidence())
                .isEqualTo(new FrameResolution.EvidenceRef("src/PatientService.java", 40, 62, "EXACT"));
    }

    @Test
    void lineInsideExactlyOneOverloadRangeDisambiguatesExactWithBoundaryLinesInclusive() {
        GraphSnapshot snapshot = overloadSnapshot();
        // Mid-range, range start, and range end all resolve to the containing overload.
        for (int line : new int[] {70, 64, 80}) {
            FrameResolution resolution = resolveSingle(snapshot,
                    "\tat com.x.PatientService.save(PatientService.java:" + line + ")");
            assertThat(resolution.status()).as("line %d", line)
                    .isEqualTo(FrameResolution.STATUS_EXACT);
            assertThat(resolution.artifactId()).as("line %d", line)
                    .isEqualTo("java.method:com.x.PatientService#save(Patient,boolean)");
            assertThat(resolution.evidence().lineStart()).isEqualTo(64);
            assertThat(resolution.evidence().lineEnd()).isEqualTo(80);
        }
    }

    @Test
    void unknownSourceOverloadsAreAmbiguousWithAllCandidatesSortedByArtifactId() {
        FrameResolution resolution = resolveSingle(overloadSnapshot(),
                "\tat com.x.PatientService.save(Unknown Source)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_AMBIGUOUS_OVERLOAD);
        assertThat(resolution.confidence()).isEqualTo(FrameResolution.CONFIDENCE_HEURISTIC);
        assertThat(resolution.artifactId()).isNull();
        assertThat(resolution.candidates()).extracting(FrameResolution.Candidate::artifactId)
                .containsExactly( // ascending artifactId — the pinned deterministic key.
                        "java.method:com.x.PatientService#save(Patient)",
                        "java.method:com.x.PatientService#save(Patient,boolean)");
    }

    @Test
    void lineOutsideAllRangesStaysAmbiguousNoNearestRangeGuessing() {
        FrameResolution resolution = resolveSingle(overloadSnapshot(),
                "\tat com.x.PatientService.save(PatientService.java:999)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_AMBIGUOUS_OVERLOAD);
        assertThat(resolution.candidates()).hasSize(2);
    }

    @Test
    void rangelessHeuristicEvidenceCannotDisambiguateOverloads() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Svc", "com.x")
                .method("com.x.Svc", "com.x", "run", "",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .method("com.x.Svc", "com.x", "run", "int",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .build();
        FrameResolution resolution = resolveSingle(snapshot, "\tat com.x.Svc.run(Svc.java:10)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_AMBIGUOUS_OVERLOAD);
    }

    @Test
    void uniqueNameMatchOverRangelessEvidenceIsFrameExactWithHeuristicEvidenceBand() {
        // PCQ2: the FRAME band (EXACT — unique name match) and the echoed EVIDENCE band
        // (HEURISTIC — parser-rangeless) legitimately differ and are never conflated.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Svc", "com.x")
                .method("com.x.Svc", "com.x", "run", "",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .build();
        FrameResolution resolution = resolveSingle(snapshot, "\tat com.x.Svc.run(Svc.java:10)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolution.confidence()).isEqualTo(FrameResolution.CONFIDENCE_EXACT);
        assertThat(resolution.evidence().confidence()).isEqualTo("HEURISTIC");
        assertThat(resolution.evidence().lineStart()).isNull();
        assertThat(resolution.evidence().lineEnd()).isNull();
    }

    @Test
    void initFramesResolveAgainstConstructorArtifactsOnly() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .constructor("com.x.Foo", "com.x", "String",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 10, 14))
                .method("com.x.Foo", "com.x", "init", "",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 20, 22))
                .build();
        FrameResolution resolution = resolveSingle(snapshot, "\tat com.x.Foo.<init>(Foo.java:11)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolution.artifactId()).isEqualTo("java.constructor:com.x.Foo#<init>(String)");
    }

    @Test
    void lambdaStrippedMemberResolvesTheEnclosingMethod() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .method("com.x.Foo", "com.x", "bar", "",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 30, 40))
                .build();
        FrameResolution resolution = resolveSingle(snapshot,
                "\tat com.x.Foo.lambda$bar$0(Foo.java:33)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolution.artifactId()).isEqualTo("java.method:com.x.Foo#bar()");
    }

    @Test
    void clinitAndSyntheticMembersShortCircuitToClassOnlyAtHeuristic() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .method("com.x.Foo", "com.x", "bar", "",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 30, 40))
                .build();
        for (String member : new String[] {"<clinit>", "access$000", "$deserializeLambda$"}) {
            FrameResolution resolution = resolveSingle(snapshot,
                    "\tat com.x.Foo." + member + "(Foo.java:5)");
            assertThat(resolution.status()).as(member).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
            assertThat(resolution.confidence()).isEqualTo(FrameResolution.CONFIDENCE_HEURISTIC);
            assertThat(resolution.artifactId()).isEqualTo("java.class:com.x.Foo");
        }
    }

    @Test
    void unmatchedMemberOnAnIndexedTypeFallsToClassOnlyAndClassOnlyServesNonClassTypeKinds() {
        // A1: interface/enum/record/annotation kinds own members and serve the class rung too.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .type("java.interface", "com.x.Repo", "com.x",
                        StackTraceFixtures.exactEvidence("src/Repo.java", 1, 50))
                .type("java.enum", "com.x.Status", "com.x",
                        StackTraceFixtures.exactEvidence("src/Status.java", 1, 20))
                .build();
        FrameResolution iface = resolveSingle(snapshot, "\tat com.x.Repo.findAll(Repo.java:10)");
        assertThat(iface.status()).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
        assertThat(iface.artifactId()).isEqualTo("java.interface:com.x.Repo");
        FrameResolution enumFrame = resolveSingle(snapshot, "\tat com.x.Status.values(Status.java:1)");
        assertThat(enumFrame.status()).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
        assertThat(enumFrame.artifactId()).isEqualTo("java.enum:com.x.Status");
    }

    @Test
    void interfaceMemberArtifactsResolveExactLikeClassMembers() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .type("java.interface", "com.x.Repo", "com.x",
                        StackTraceFixtures.exactEvidence("src/Repo.java", 1, 50))
                .method("com.x.Repo", "com.x", "findAll", "",
                        StackTraceFixtures.exactEvidence("src/Repo.java", 10, 12))
                .build();
        FrameResolution resolution = resolveSingle(snapshot, "\tat com.x.Repo.findAll(Repo.java:11)");
        assertThat(resolution.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolution.artifactId()).isEqualTo("java.method:com.x.Repo#findAll()");
    }

    @Test
    void dottedFqnMemberLookupNeverCrossMatchesNestedTypeMembers() {
        // M3: members key on EXACT containingType equality — com.x.Foo must not see the members
        // of nested com.x.Foo.Bar even though the dotted forms are prefix-related.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Foo", "com.x")
                .javaClass("com.x.Foo.Bar", "com.x")
                .method("com.x.Foo.Bar", "com.x", "baz", "",
                        StackTraceFixtures.exactEvidence("src/Foo.java", 60, 70))
                .build();
        FrameResolution outer = resolveSingle(snapshot, "\tat com.x.Foo.baz(Foo.java:65)");
        // No member of com.x.Foo named baz → class_only on the OUTER type, never the nested member.
        assertThat(outer.status()).isEqualTo(FrameResolution.STATUS_CLASS_ONLY);
        assertThat(outer.artifactId()).isEqualTo("java.class:com.x.Foo");

        FrameResolution nested = resolveSingle(snapshot, "\tat com.x.Foo$Bar.baz(Foo.java:65)");
        assertThat(nested.status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(nested.artifactId()).isEqualTo("java.method:com.x.Foo.Bar#baz()");
    }

    @Test
    void candidateOrderIsByteStableUnderAdversarialInsertionOrder() {
        StackTraceFixtures.Builder builder = StackTraceFixtures.builder()
                .javaClass("com.x.Svc", "com.x");
        for (int i = 0; i < 6; i++) {
            builder.method("com.x.Svc", "com.x", "run", "T" + i,
                    StackTraceFixtures.rangelessEvidence("src/Svc.java"));
        }
        FrameResolution first = resolveSingle(builder.shuffle(7L).build(),
                "\tat com.x.Svc.run(Svc.java:10)");
        FrameResolution second = resolveSingle(builder.shuffle(99L).build(),
                "\tat com.x.Svc.run(Svc.java:10)");
        assertThat(first.candidates()).extracting(FrameResolution.Candidate::artifactId)
                .isSorted();
        assertThat(second).isEqualTo(first);
    }

    // ===== T040 — ownership from the packageName FIELD =====

    @Test
    void ownedPackageWithMissingClassIsNotIndexedAndUnownedIsThirdParty() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.owned.Anchor", "com.owned")
                .build();
        FrameResolution owned = resolveSingle(snapshot,
                "\tat com.owned.Generated.run(Generated.java:5)");
        assertThat(owned.status()).isEqualTo(FrameResolution.STATUS_UNMAPPED);
        assertThat(owned.unmappedReason()).isEqualTo(FrameResolution.REASON_NOT_INDEXED);

        FrameResolution unowned = resolveSingle(snapshot,
                "\tat org.elsewhere.Lib.run(Lib.java:5)");
        assertThat(unowned.unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
    }

    @Test
    void nestedOnlyPackageIsOwnedViaThePackageNameFieldNotQualifiedNameStripping() {
        // C1: the ONLY artifact in com.x is the NESTED class com.x.Outer.Inner whose DOT-joined
        // qualifiedName would fabricate the phantom package "com.x.Outer" under segment-stripping.
        // Ownership MUST come from the packageName FIELD ("com.x").
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .type("java.class", "com.x.Outer.Inner", "com.x",
                        StackTraceFixtures.exactEvidence("src/Outer.java", 5, 9))
                .build();
        StackFrameResolver resolver = new StackFrameResolver(snapshot);
        assertThat(resolver.ownsPackage("com.x")).isTrue();
        assertThat(resolver.ownsPackage("com.x.Outer")).as("phantom package never owned").isFalse();

        // A sibling top-level frame in the TRUE package classifies not_indexed (owned, no class).
        FrameResolution sibling = resolveSingle(snapshot,
                "\tat com.x.Sibling.run(Sibling.java:3)");
        assertThat(sibling.unmappedReason()).isEqualTo(FrameResolution.REASON_NOT_INDEXED);
    }

    // ===== T041 — the pinned unmapped-reason ladder + I1 javax split =====

    @Test
    void reasonLadderOrderSyntheticBeatsJdkBeatsOwnershipReasons() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.owned.Anchor", "com.owned")
                .build();
        // A synthetic class in a JDK namespace is synthetic FIRST (pinned order).
        FrameResolution proxy = resolveSingle(snapshot,
                "\tat com.sun.proxy.$Proxy42.invoke(Unknown Source)");
        assertThat(proxy.unmappedReason()).isEqualTo(FrameResolution.REASON_SYNTHETIC);
        // A synthetic class in an OWNED package is synthetic, not not_indexed.
        FrameResolution ownedProxy = resolveSingle(snapshot,
                "\tat com.owned.Svc$$EnhancerBySpringCGLIB$$ab12.save(<generated>:1)");
        assertThat(ownedProxy.unmappedReason()).isEqualTo(FrameResolution.REASON_SYNTHETIC);
        // Plain JDK namespaces.
        assertThat(resolveSingle(snapshot, "\tat java.util.HashMap.hash(HashMap.java:339)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat jdk.internal.misc.Unsafe.park(Native Method)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat sun.misc.Launcher.boot(Launcher.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat com.sun.net.httpserver.HttpServer.start(HttpServer.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
    }

    @Test
    void javaxSplitsBetweenGenuinelyJdkSubsetAndThirdPartyApis() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.owned.Anchor", "com.owned")
                .build();
        // I1: third-party javax APIs classify via the ownership test → third_party.
        assertThat(resolveSingle(snapshot,
                "\tat javax.persistence.EntityManager.persist(EntityManager.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolveSingle(snapshot,
                "\tat javax.servlet.http.HttpServlet.service(HttpServlet.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolveSingle(snapshot,
                "\tat javax.xml.bind.JAXBContext.newInstance(JAXBContext.java:1)")
                .unmappedReason()).as("javax.xml.bind is EXCLUDED from the xml subset")
                .isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        // Genuinely-JDK javax subset → jdk.
        assertThat(resolveSingle(snapshot, "\tat javax.crypto.Cipher.getInstance(Cipher.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot,
                "\tat javax.xml.parsers.DocumentBuilderFactory.newInstance(DocumentBuilderFactory.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot, "\tat javax.sql.DataSource.getConnection(DataSource.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolveSingle(snapshot,
                "\tat javax.security.auth.Subject.doAs(Subject.java:1)")
                .unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
    }

    private static GraphSnapshot overloadSnapshot() {
        return StackTraceFixtures.builder()
                .javaClass("com.x.PatientService", "com.x")
                .method("com.x.PatientService", "com.x", "save", "Patient",
                        StackTraceFixtures.exactEvidence("src/PatientService.java", 40, 62))
                .method("com.x.PatientService", "com.x", "save", "Patient,boolean",
                        StackTraceFixtures.exactEvidence("src/PatientService.java", 64, 80))
                .shuffle(42L)
                .build();
    }
}
