package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.ANCHOR;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.MEMBER_QUERY;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.NAMED_QUERY;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.confirmsChannelMethods;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.controls;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.memberCorpus;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.memberLinks;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.namedCorpus;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.namedSeedingCorpus;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.namedSeedingLinks;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.seedRecord;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.seeding;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.type;
import static io.effective.retrieval.core.runtime.service.NamedAnchorFixtures.wired;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.search.VerboseQueryGuard;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 483 (TQ-003): the named-subject rule through the real service, Lucene index, graph snapshot,
 * resolver and read model.
 */
class RetrievalServiceNamedSubjectAnchorTest {

    /**
     * Applied cursors minted by the pre-483 build (branch head {@code a23d6c6fb}) through
     * {@link NamedAnchorFixtures}, {@code maxResults=2}, the anchor on; both reported
     * {@code subject_anchor.applied} there. Captured once and pinned: regenerating them with this build
     * would defeat the test. NAMED: {@code namedCorpus(12)} and {@link NamedAnchorFixtures#NAMED_QUERY}.
     * MEMBER: {@code memberCorpus(false)} and {@link NamedAnchorFixtures#MEMBER_QUERY}, where 481 anchored
     * the method {@code Gamma#run} and 483 declines with {@code unnamed_subject}.
     */
    private static final String CURSOR_481_NAMED =
            "MQlnZW4tNDgzCWFlOGViNTVlYmYwYTkyNjQ5NzVjMDM3NjlkNTAyNWY2NzIyNTIwYWIxOThhYTA2ZDkxODU1YWViNDRiNDc3YWMJMgkyYWI4NmNhNzE5MDhjZjRk";
    private static final String CURSOR_481_MEMBER =
            "MQlnZW4tNDgzCWI2NGI5NjUxMmNmZWRlZjE2MjU4MzI3NDE1ZDkwOTM5MzAyNWJiZmVjZjc2ZTMxYTVmZTI4MmZkZjEwYmMxMjUJMgk1YzVhN2I4NWNjMmExZDQx";
    /** Recorded by the same capture run, from the pre-483 build; never regenerated. */
    private static final String SEED_FIXTURE = "/483/subject-seed-pre483.txt";

    @TempDir
    Path root;
    @TempDir
    Path root2;

    // ------------------------------------------------------------------ FR-005: unnamed_subject is control-off

    @Test
    void anUnnamedSubjectResponseIsControlOffByteForByteCursorIncluded() {
        RetrievalService service = wired(root, memberCorpus(false), List.of());
        RetrievalControls paged = controls().withMaxResults(2);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(MEMBER_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(MEMBER_QUERY, null, null,
                paged.withSubjectAnchor(true));

        assertThat(hintNamed(on, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).suggestedPatch().get("subjectIds"))
                .as("precondition: the resolver resolved the member").isEqualTo(List.of(NamedAnchorFixtures.GAMMA_RUN));
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "unnamed_subject")
                .containsEntry("unnamedSubjects", 1);
        assertThat(off.continuation()).as("a cursor is minted, so the comparison covers it").isNotNull();
        assertThat(withoutAnchor(on)).isEqualTo(withoutAnchor(off));
        assertThat(nonAnchorDiagnostics(on)).isEqualTo(off.diagnostics());
        assertThat(nonAnchorHints(on)).isEqualTo(off.refinementHints());
        assertThat(on.continuation().cursor()).isEqualTo(off.continuation().cursor());
        assertThat(on.data()).isEqualTo(off.data());
    }

    // ------------------------------------------------------------------ FR-002: the executed query is matched

    @Test
    void aGuardReducedRequestIsMatchedAndDigestedOnTheExecutedQuery() {
        RetrievalService service = wired(root, namedCorpus(12), List.of());
        // The filler repeats the members' words, so the members keep outranking the class after the cut.
        String raw = NAMED_QUERY + " " + "confirms channel lost ".repeat(60);
        String executed = VerboseQueryGuard.apply(raw, null).executedQuery();
        assertThat(raw.codePointCount(0, raw.length())).as("precondition: above the guard's threshold")
                .isGreaterThan(1_000);
        assertThat(executed).as("precondition: the guard reduced it and kept the name").isNotEqualTo(raw)
                .contains("Orchestrator");
        RetrievalControls on = controls().withMaxResults(2).withSubjectAnchor(true);

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent(raw, null, null, on);

        assertThat(page.queryReduction()).as("the service ran the guard").isNotNull();
        assertThat(anchorCodes(page)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        SearchCursor cursor = SearchCursorCodec.decode(page.continuation().cursor()).orElseThrow();
        RetrievalControls cursorControls = on.withSubjectSeed(false);
        assertThat(cursor.parameterFingerprint()).isEqualTo(SearchCursorCodec.fingerprint(executed, null, null,
                cursorControls, SearchCursorCodec.subjectAnchorDigest(executed, List.of(ANCHOR))));
        assertThat(cursor.parameterFingerprint()).as("not the digest of the request the caller sent")
                .isNotEqualTo(SearchCursorCodec.fingerprint(executed, null, null, cursorControls,
                        SearchCursorCodec.subjectAnchorDigest(raw, List.of(ANCHOR))));
    }

    // ------------------------------------------------------------------ FR-007: cursors

    @Test
    void a481AppliedCursorIsRefusedWhereThisBuildAppliesToo() {
        RetrievalService service = wired(root, namedCorpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent(NAMED_QUERY, null, null, paged);
        assertThat(anchorCodes(page1)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        SearchCursor legacy = SearchCursorCodec.decode(CURSOR_481_NAMED).orElseThrow();
        SearchCursor current = SearchCursorCodec.decode(page1.continuation().cursor()).orElseThrow();
        assertThat(legacy.generationId()).isEqualTo(current.generationId());
        assertThat(legacy.offset()).isEqualTo(current.offset());

        AgentNavigationResponse<RankedResult> replay = service.searchArtifactsForAgent(NAMED_QUERY, null, null,
                paged, CURSOR_481_NAMED);

        assertThat(replay.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(service.searchArtifactsForAgent(NAMED_QUERY, null, null, paged, page1.continuation().cursor())
                .diagnostics()).as("positive control").doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void a481AppliedCursorIsRefusedWhereThisBuildNoLongerApplies() {
        RetrievalService service = wired(root, memberCorpus(false), List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(MEMBER_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(MEMBER_QUERY, null, null,
                paged.withSubjectAnchor(false));
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "unnamed_subject");
        assertThat(on.continuation().cursor()).as("not applied: the control-off cursor")
                .isEqualTo(off.continuation().cursor());

        AgentNavigationResponse<RankedResult> replay = service.searchArtifactsForAgent(MEMBER_QUERY, null, null,
                paged, CURSOR_481_MEMBER);

        assertThat(replay.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void caseTwinsWithDifferentNamedAnchorsRefuseEachOthersCursors() {
        List<Artifact> corpus = new ArrayList<>(confirmsChannelMethods(12, "alpha beta"));
        corpus.add(type("Alpha", "src/Alpha.java"));
        corpus.add(type("Beta", "src/Beta.java"));
        RetrievalService service = wired(root, corpus, List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        String named = "lost confirms channel Alpha Beta";
        String twin = "lost confirms channel ALPHA Beta";

        AgentNavigationResponse<RankedResult> a = service.searchArtifactsForAgent(named, null, null, paged);
        AgentNavigationResponse<RankedResult> b = service.searchArtifactsForAgent(twin, null, null, paged);

        assertThat(anchorCodes(a)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(anchorCodes(b)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(promotedIds(a)).as("precondition: the twins anchor different sets")
                .isNotEqualTo(promotedIds(b));
        assertRefusedBothWays(service, named, twin, paged, a, b);
    }

    @Test
    void caseTwinsWithTheSameAnchorsButDifferentRowsRefuseEachOthersCursors() {
        // The camel-case twin is expanded into `confirms` and `channel` and keeps the `confirmsChannelNN`
        // members; the all-lower-case twin searches only the whole token and keeps the two methods named
        // `confirmschannel`. Both anchor Orchestrator alone, below a different leading row (plan D3).
        List<Artifact> corpus = new ArrayList<>(namedCorpus(12));
        corpus.add(lowerCaseNamed("Other"));
        corpus.add(lowerCaseNamed("Another"));
        RetrievalService service = wired(root, corpus, List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        String named = "lost confirmsChannel Orchestrator";
        String twin = "lost confirmschannel Orchestrator";

        AgentNavigationResponse<RankedResult> a = service.searchArtifactsForAgent(named, null, null, paged);
        AgentNavigationResponse<RankedResult> b = service.searchArtifactsForAgent(twin, null, null, paged);
        List<String> listA = ids(service.searchArtifactsForAgent(named, null, null, paged.withMaxResults(100)).data());
        List<String> listB = ids(service.searchArtifactsForAgent(twin, null, null, paged.withMaxResults(100)).data());

        assertThat(anchorCodes(a)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(anchorCodes(b)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(promotedIds(a)).isEqualTo(promotedIds(b)).isEqualTo(List.of(ANCHOR));
        assertThat(listA).as("precondition: case changes the ordered list, not only the anchors")
                .isNotEqualTo(listB);
        // Without the digest the codec cannot tell the twins apart: it lower-cases the query.
        assertThat(SearchCursorCodec.fingerprint(named, null, null, paged))
                .isEqualTo(SearchCursorCodec.fingerprint(twin, null, null, paged));
        assertRefusedBothWays(service, named, twin, paged, a, b);
    }

    // ------------------------------------------------------------------ FR-008: subjectSeed untouched

    @Test
    void subjectSeedingIsTheSameWithTheAnchorOnOffAndOnThePre483Build() throws IOException {
        RetrievalService named = wired(root, namedSeedingCorpus(), namedSeedingLinks());
        RetrievalService member = wired(root2, memberCorpus(true), memberLinks());
        StringBuilder record = new StringBuilder();
        for (boolean anchor : new boolean[] {false, true}) {
            record.append("== named anchor=").append(anchor).append('\n').append(seedRecord(
                    named.searchArtifactsForAgent(NAMED_QUERY, null, null, seeding().withSubjectAnchor(anchor))));
            record.append("== member anchor=").append(anchor).append('\n').append(seedRecord(
                    member.searchArtifactsForAgent(MEMBER_QUERY, null, null, seeding().withSubjectAnchor(anchor))));
        }

        assertThat(record.toString()).isEqualTo(resource(SEED_FIXTURE));
        assertThat(record.toString()).as("the fixture exercises injection, not an empty record")
                .contains("row 2 test.junit.method:CoverageProbe GRAPH seed=java.class:Orchestrator")
                .contains("seed=java.method:com.example.Gamma#run");
    }

    // ------------------------------------------------------------------ helpers

    private static void assertRefusedBothWays(RetrievalService service, String q1, String q2, RetrievalControls paged,
            AgentNavigationResponse<RankedResult> a, AgentNavigationResponse<RankedResult> b) {
        assertThat(a.continuation()).isNotNull();
        assertThat(b.continuation()).isNotNull();
        assertThat(service.searchArtifactsForAgent(q2, null, null, paged, a.continuation().cursor()).diagnostics())
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(service.searchArtifactsForAgent(q1, null, null, paged, b.continuation().cursor()).diagnostics())
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(service.searchArtifactsForAgent(q1, null, null, paged, a.continuation().cursor()).diagnostics())
                .as("positive control").doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(service.searchArtifactsForAgent(q2, null, null, paged, b.continuation().cursor()).diagnostics())
                .as("positive control").doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    /** The canonical envelope without the three lines the anchor's own diagnostic and hint may change. */
    private static String withoutAnchor(AgentNavigationResponse<RankedResult> response) {
        StringBuilder out = new StringBuilder();
        for (String line : SearchEnvelopeByteIdentityTest.canonical(response).split("\n", -1)) {
            if (!line.startsWith("responseSizeBytes=") && !line.startsWith("diagnostics=")
                    && !line.startsWith("refinementHints[")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    private static List<String> nonAnchorDiagnostics(AgentNavigationResponse<RankedResult> response) {
        return response.diagnostics().stream().filter(c -> !c.startsWith("subject_anchor.")).toList();
    }

    private static List<RefinementHint> nonAnchorHints(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream().filter(h -> !h.reason().startsWith("subject_anchor.")).toList();
    }

    private static List<String> anchorCodes(AgentNavigationResponse<RankedResult> response) {
        return response.diagnostics().stream().filter(c -> c.startsWith("subject_anchor.")).toList();
    }

    private static RefinementHint anchorHint(AgentNavigationResponse<RankedResult> response) {
        List<RefinementHint> hits = response.refinementHints().stream()
                .filter(h -> h.reason().startsWith("subject_anchor.")).toList();
        assertThat(hits).as("exactly one subject_anchor hint").hasSize(1);
        return hits.get(0);
    }

    private static RefinementHint hintNamed(AgentNavigationResponse<RankedResult> response, String reason) {
        return response.refinementHints().stream().filter(h -> h.reason().equals(reason)).findFirst().orElseThrow();
    }

    private static List<Object> promotedIds(AgentNavigationResponse<RankedResult> response) {
        List<Object> ids = new ArrayList<>();
        for (Object entry : (List<?>) anchorHint(response).suggestedPatch().get("promoted")) {
            ids.add(((Map<?, ?>) entry).get("artifactId"));
        }
        return ids;
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static Artifact lowerCaseNamed(String owner) {
        String id = "java.method:com.example." + owner + "#confirmschannel";
        String path = "src/" + owner + ".java";
        return new Artifact(id, "java.method", "root", "confirmschannel", "com.example." + owner + "#confirmschannel",
                "summary", "lost confirmschannel lost confirmschannel handler", path,
                Map.of("containingType", "com.example." + owner), "test", NamedAnchorFixtures.GEN,
                List.of(new io.effective.retrieval.core.api.model.Evidence("test", path, 1, 1, id, "fixture",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = RetrievalServiceNamedSubjectAnchorTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
