package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFactProvider;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFacts;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, SC-006 / FR-004 — ONE must/may vocabulary, asserted ACROSS the module boundary.
 *
 * <p>This is the anti-feature-316 lock. Feature 316 shipped two freshness vocabularies in which
 * {@code FRESH == CURRENT} and nothing failed, because each side was tested against itself. Here the
 * producer ({@code retrieval-plugin-java-source}, which mints {@code targetResolution}) and the consumers
 * ({@code retrieval-core-runtime}, which derive "unpinned" and "unresolved-distinct" from the STRATEGY
 * string) are exercised in one process over one graph. {@code retrieval-tests} is the only module that
 * declares both.
 *
 * <p>The biconditional under test, on emitted {@code calls} links:
 *
 * <pre>
 *   targetResolution == "may"  ⇔  resolutionStrategy == "declaring-class-fallback"
 * </pre>
 *
 * <p>and its two consequences: {@code UnpinnedCall ⇒ may}, and {@code UnpinnedCall ⇔ may ∧ count > 1}.
 * The reverse implication {@code may ⇒ UnpinnedCall} is deliberately NOT asserted — it is unsatisfiable,
 * because the fallback lane can emit {@code candidateCount == 0}. Unpinned is a strict SUBSET.
 */
class CallsFacetAgreementTest {

    private static final String STRATEGY_FALLBACK = "declaring-class-fallback";

    /** Both `may` lanes (method and constructor class-fallback) plus several `must` lanes on one graph. */
    private static final String SOURCE = """
            package com.acme;
            public class Facade {
                private final Ambiguous ambiguous = new Ambiguous(1);
                private final Plain plain = new Plain();
                void run() {
                    plain.handle();        // exact-member  -> must
                    ambiguous.handle(1);   // class fallback -> may  (two same-arity overloads)
                }
            }
            class Ambiguous {
                Ambiguous(int a) {}
                Ambiguous(String a) {}
                void handle(int a) {}
                void handle(String a) {}
            }
            class Plain {
                void handle() {}
            }
            """;

    @Test
    @DisplayName("SC-006: on every emitted calls link, `may` ⇔ declaring-class-fallback")
    void mayIsExactlyDeclaringClassFallback(@TempDir Path project) throws IOException {
        List<Link> calls = extract(project);

        assertThat(calls).as("the fixture must actually produce calls links").isNotEmpty();
        for (Link link : calls) {
            boolean isMay = "may".equals(link.fields().get("targetResolution"));
            boolean isFallback = STRATEGY_FALLBACK.equals(link.fields().get("resolutionStrategy"));
            assertThat(isMay)
                    .as("link %s: targetResolution=%s vs resolutionStrategy=%s — the two must not drift",
                            link.id(), link.fields().get("targetResolution"),
                            link.fields().get("resolutionStrategy"))
                    .isEqualTo(isFallback);
        }
        // Non-vacuity: the fixture really contains BOTH sides of the biconditional.
        assertThat(calls).anyMatch(l -> "may".equals(l.fields().get("targetResolution")));
        assertThat(calls).anyMatch(l -> "must".equals(l.fields().get("targetResolution")));
    }

    @Test
    @DisplayName("SC-006: every UnpinnedCall corresponds to a `may` link, and no `must` link is one")
    void unpinnedCallsAreExactlyTheMayLinksWithCountAboveOne(@TempDir Path project) throws IOException {
        List<Link> calls = extract(project);
        GraphSnapshot snapshot = snapshotOf(calls);

        int examined = 0;
        for (Link link : calls) {
            // The uncertainty read model walks a MEMBER subject's own outgoing calls. A class-level caller
            // — a field initializer, whose caller id is the enclosing java.class — is answered through the
            // class's DECLARED members instead, which this link-only fixture has no `declares` edges for.
            // Skipping it is not a convenience: asserting "not an UnpinnedCall" there would be asserting
            // the absence of a read-model path, not the agreement of two vocabularies. The counter below
            // is what stops the skip from quietly emptying the loop.
            if (!link.sourceId().startsWith("java.method:")
                    && !link.sourceId().startsWith("java.constructor:")) {
                continue;
            }
            FixContextPacket packet = new FixContextReadModel().assemble(snapshot, link.sourceId());
            if (!FixContextPacket.STATUS_OK.equals(packet.status()) || packet.uncertaintyBlock() == null) {
                continue;
            }
            examined++;
            List<UnpinnedCall> unpinned = packet.uncertaintyBlock().unpinnedCalls();
            boolean isUnpinned = unpinned.stream()
                    .anyMatch(u -> u.from().equals(link.sourceId()) && u.to().equals(link.targetId()));
            String band = String.valueOf(link.fields().get("targetResolution"));
            int count = ((Number) link.fields().get("candidateCount")).intValue();

            if (isUnpinned) {
                assertThat(band).as("UnpinnedCall ⇒ may, for %s", link.id()).isEqualTo("may");
                assertThat(count).as("UnpinnedCall ⇒ count > 1, for %s", link.id()).isGreaterThan(1);
            }
            if ("must".equals(band)) {
                assertThat(isUnpinned).as("no `must` link may appear as an UnpinnedCall: %s", link.id())
                        .isFalse();
            }
            // The full biconditional in the direction that IS satisfiable.
            assertThat(isUnpinned)
                    .as("UnpinnedCall ⇔ may ∧ candidateCount > 1, for %s", link.id())
                    .isEqualTo("may".equals(band) && count > 1);
        }
        assertThat(examined)
                .as("at least one link must have reached the read model, or the loop above asserted nothing")
                .isPositive();
        // Non-vacuity: the fixture really produces an UnpinnedCall, so the biconditional is exercised on
        // BOTH sides rather than trivially satisfied by an always-empty unpinned list.
        assertThat(calls).anyMatch(l -> "may".equals(l.fields().get("targetResolution"))
                && ((Number) l.fields().get("candidateCount")).intValue() > 1);
    }

    @Test
    @DisplayName("SC-006: no `must` neighbor is unresolved-distinct — through the REAL predicate")
    void noMustNeighborIsUnresolvedDistinct(@TempDir Path project) throws IOException {
        // The final review's Important, folded: the pre-fold body iterated `packet.callees().neighbors()`
        // with no counter (an empty neighbor list passed silently) and asserted `candidateCount <= 1` — the
        // structural PROXY — rather than invoking the unresolved-distinct predicate its name promises. Both
        // are fixed here: the classification comes from RiskFactProvider itself, and the two counters below
        // make an empty walk a failure rather than a pass.
        List<Link> calls = extract(project);
        GraphSnapshot snapshot = snapshotOf(calls);

        int subjectsExamined = 0;
        int mustNeighborsExamined = 0;
        for (String subjectId : calls.stream().map(Link::sourceId).distinct().toList()) {
            FixContextPacket packet = new FixContextReadModel().assemble(snapshot, subjectId);
            if (!FixContextPacket.STATUS_OK.equals(packet.status()) || packet.callees() == null) {
                continue;
            }
            List<FixContextPacket.Neighbor> callers =
                    packet.callers() == null ? List.of() : packet.callers().neighbors();
            List<FixContextPacket.Neighbor> callees = packet.callees().neighbors();
            List<FixContextPacket.Neighbor> mustHere = java.util.stream.Stream.concat(
                            callers.stream(), callees.stream())
                    .filter(n -> "must".equals(n.targetResolution()))
                    .toList();
            if (mustHere.isEmpty()) {
                continue; // nothing for FR-004 to be about on this subject.
            }
            subjectsExamined++;
            mustNeighborsExamined += mustHere.size();

            // The SHIPPED predicate, on the SHIPPED projection — not a re-implementation of it here.
            RiskFacts facts = new RiskFactProvider().derive(snapshot, subjectId,
                    snapshot.artifact(subjectId).orElse(null), null, callers, callees, null, Set.of());
            assertThat(facts.unresolvedDistinctPresent())
                    .as("subject %s carries %d `must` neighbor(s) and no `may` neighbor outside the "
                            + "declaring-class-fallback uncertain set, so nothing may be classified "
                            + "unresolved-distinct", subjectId, mustHere.size())
                    .isFalse();
            // ...and the structural reason it holds: a `must` edge never carries count > 1, which is what
            // makes FR-004 hold WITHOUT rewriting RiskFactProvider.
            for (FixContextPacket.Neighbor neighbor : mustHere) {
                assertThat(neighbor.candidateCount())
                        .as("`must` neighbor %s of %s", neighbor.targetId(), subjectId)
                        .isLessThanOrEqualTo(1);
            }
        }
        assertThat(subjectsExamined)
                .as("no subject reached the read model with a `must` neighbor — the loop asserted nothing")
                .isPositive();
        assertThat(mustNeighborsExamined)
                .as("the fixture must really project `must` neighbors, or the predicate above was asked "
                        + "about an empty set")
                .isPositive();
    }

    @Test
    @DisplayName("the unresolved-distinct predicate is LIVE: a `must` neighbor at count 3 WOULD trip it")
    void unresolvedDistinctPredicateIsNotInert(@TempDir Path project) throws IOException {
        // The falsification leg for the cell above. Without it, `unresolvedDistinctPresent() == false` is
        // equally consistent with "the extractor never mints a `must` edge above count 1" (the claim) and
        // with "the predicate cannot fire at all" (a false green). RiskFactProvider keys on candidateCount
        // ALONE and never consults the band — so a hand-built `must` neighbor at count 3, which the
        // extractor cannot produce, does trip it.
        GraphSnapshot snapshot = snapshotOf(extract(project));
        String subjectId = "java.method:com.acme.Facade#run()";

        FixContextPacket.Neighbor fabricated = new FixContextPacket.Neighbor(
                "java.method:com.acme.Plain#handle()", "java.method", "handle", "EXACT", "exact-member",
                3, false, "direct", "must");

        RiskFacts facts = new RiskFactProvider().derive(snapshot, subjectId,
                snapshot.artifact(subjectId).orElse(null), null, List.of(), List.of(fabricated), null,
                Set.of());

        assertThat(facts.unresolvedDistinctPresent())
                .as("the predicate must be capable of firing on a `must` neighbor, or the cell above is "
                        + "asserting the absence of something that could never happen")
                .isTrue();
    }

    @Test
    @DisplayName("a `may` with candidateCount == 0 is `may` and is NOT an UnpinnedCall (strict subset)")
    void mayWithZeroCandidatesIsNotUnpinned(@TempDir Path project) throws IOException {
        // A receiver whose declaring type resolves but which declares NO matching member at that arity:
        // fallback() emits `may` with an EMPTY candidate list. `may ⇔ UnpinnedCall` is unsatisfiable here,
        // which is exactly why the biconditional above is stated against the STRATEGY string instead.
        List<Link> calls = extract(project, """
                package com.acme;
                public class ZeroCandidate {
                    private final Empty empty = new Empty();
                    void run() {
                        empty.missing(1, 2, 3);   // no member at that arity -> fallback, candidateCount 0
                    }
                }
                class Empty {
                    void present() {}
                }
                """);

        List<Link> zeroCountFallbacks = calls.stream()
                .filter(l -> STRATEGY_FALLBACK.equals(l.fields().get("resolutionStrategy")))
                .filter(l -> ((Number) l.fields().get("candidateCount")).intValue() == 0)
                .toList();

        assertThat(zeroCountFallbacks)
                .as("the fixture must actually reach the zero-candidate fallback lane, or this test is "
                        + "asserting the absence of something it never produced")
                .isNotEmpty();
        for (Link link : zeroCountFallbacks) {
            assertThat(link.fields()).containsEntry("targetResolution", "may");
            assertThat(unpinnedFor(snapshotOf(calls), link.sourceId()))
                    .as("count>1 is the gate; a zero-candidate `may` is honestly outside it")
                    .noneMatch(u -> u.to().equals(link.targetId()));
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static List<UnpinnedCall> unpinnedFor(GraphSnapshot snapshot, String subjectId) {
        FixContextPacket packet = new FixContextReadModel().assemble(snapshot, subjectId);
        return packet.uncertaintyBlock() == null ? List.of() : packet.uncertaintyBlock().unpinnedCalls();
    }

    private static List<Link> extract(Path project) throws IOException {
        return extract(project, SOURCE);
    }

    /** Drives the REAL Java plugin over @TempDir sources, through the SPI the runtime itself loads. */
    private static List<Link> extract(Path project, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Fixture.java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "off"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-343");

        RetrievalPlugin java = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> "java-source".equals(p.descriptor().id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("java-source plugin not on the classpath"));

        List<Artifact> artifacts = new ArrayList<>();
        ExtractionContext extraction = new ExtractionContext(profile, query -> null);
        for (ArtifactExtractor extractor : java.artifactExtractors()) {
            artifacts.addAll(extractor.extract(project, extraction));
        }
        LinkContext context = new LinkContext(profile, query -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        for (LinkExtractor extractor : java.linkExtractors()) {
            links.addAll(extractor.extract(context));
        }
        return links.stream().filter(l -> "calls".equals(l.type())).toList();
    }

    private static GraphSnapshot snapshotOf(List<Link> links) {
        Map<String, Artifact> artifacts = new java.util.LinkedHashMap<>();
        for (Link link : links) {
            artifacts.computeIfAbsent(link.sourceId(), CallsFacetAgreementTest::artifact);
            artifacts.computeIfAbsent(link.targetId(), CallsFacetAgreementTest::artifact);
        }
        return new GraphSnapshotStore().build("gen-343", "gen-343",
                new ArrayList<>(artifacts.values()), links);
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/Fixture.java:L1-L1",
                Map.of(), "java-source", "gen-343",
                List.of(new Evidence("java-source", "src/Fixture.java", 1, 1, id, "fixture",
                        Confidence.EXACT)));
    }
}
