package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.McpToolGateway;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Features 370 (FR-002, FR-018) and 442: what {@code generationId} on an entry actually means.
 *
 * <p><strong>The contract, as of feature 442:</strong> an entry carries
 * {@link McpToolGateway#traceGenerationOrNull()}:
 * <ul>
 *   <li>when a project is bound, the generation that binding was last SERVED from (a verified read
 *       that returned, or a standalone successful load), and {@code null} if it has served nothing;
 *   <li>only while nothing is bound, the generation {@code initialize} observed, read from
 *       {@link McpToolGateway#cachedStatusOrNull()}.
 * </ul>
 * The real-index scenarios (out-of-band reindex, switch, RUNNING job) live in
 * {@code TraceServedGenerationTest}. The tests here run on the production gateway, whose facade is
 * unbound, so they pin the fallback half.
 *
 * <p>It does <strong>not</strong> probe for the generation per call, and that is deliberate. The
 * production supplier is {@code McpRetrievalFacade::connectTimeIndexStatus}, which that class
 * documents as "not free": it reads the async job store and the manifest, attempts the cross-process
 * writer lock, and can PERSIST a recovered record (feature 248). Calling it once per traced call
 * would make an observe-only feature write durable state and contend with a running indexer, and
 * response-byte identity is structurally blind to both. Observe-only (FR-010) is constitutional.
 *
 * <p>Still true and pinned below: the header's {@code generationIdAtStart} is null in every
 * production record, because the recorder opens before {@code initialize} and before any bind.
 */
class TraceGenerationStampingTest {

    private static McpToolGateway gatewayReporting(AtomicReference<String> generation,
                                                   AtomicInteger probes) {
        McpToolGateway gateway = TraceServerFixture.gateway();
        gateway.installStatusSupplier(() -> {
            probes.incrementAndGet();
            String current = generation.get();
            return current == null ? null : new RetrievalStatus(current, current, "FRESH", List.of());
        });
        return gateway;
    }

    @Test
    void tracingPerformsZeroStatusProbes(@TempDir Path dir) throws Exception {
        // THE observe-only guard. If this ever fails, an observe-only feature has started writing
        // durable state and taking the indexer's lock, once per tool call.
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayReporting(new AtomicReference<>("g-1"), probes);
        gateway.statusOrNull(); // what initialize does, once
        probes.set(0);

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "get_tool_docs", "{}"),
                TraceServerFixture.call(3, "no_such_tool", "{}"),
                TraceServerFixture.call(4, "search_source", "{\"query\":\"x\"}"));

        assertThat(probes.get())
                .as("tracing invoked the status supplier %d times; it must invoke it zero times",
                        probes.get())
                .isZero();
        assertThat(run.entries()).hasSize(4);
    }

    @Test
    void theHeaderGenerationIsNullInProductionOrdering(@TempDir Path dir) throws Exception {
        // I-A from the final review, pinned rather than left as a surprise. In the real server the
        // recorder opens as the FIRST statement of serve(), and the only writer of the status cache
        // is initialize -- whose frame arrives afterwards. So FR-011b's "generation binding at
        // start" is null in every production record. Tests that assert a value here (below) get one
        // only because they call statusOrNull() first, which production ordering cannot do.
        McpToolGateway gateway = gatewayReporting(new AtomicReference<>("g-1"), new AtomicInteger());
        // deliberately NO statusOrNull() here: this is the production ordering

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(run.header().path("generationIdAtStart").isNull())
                .as("null, and documented as such -- ROADMAP #251")
                .isTrue();
    }

    @Test
    void everyEntryCarriesTheLastObservedGeneration(@TempDir Path dir) throws Exception {
        // NOTE the statusOrNull() below: it stands in for initialize. Production cannot run it
        // before the header is written -- see theHeaderGenerationIsNullInProductionOrdering.
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayReporting(new AtomicReference<>("g-1"), probes);
        gateway.statusOrNull();

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "get_tool_docs", "{}"));

        assertThat(run.entries()).hasSize(2);
        assertThat(run.entries())
                .allSatisfy(e -> assertThat(e.path("generationId").asText()).isEqualTo("g-1"));
        assertThat(run.header().path("generationIdAtStart").asText()).isEqualTo("g-1");
    }

    @Test
    void anEntryFollowsTheCacheWhenSomethingElseObservesANewGeneration(@TempDir Path dir)
            throws Exception {
        // The trace does track a generation change -- it just does not go looking for one. When
        // anything else refreshes the status, subsequent entries carry the new value.
        AtomicReference<String> generation = new AtomicReference<>("g-1");
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayReporting(generation, probes);
        gateway.statusOrNull();

        TraceServerFixture.Run first = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));
        assertThat(first.entries().get(0).path("generationId").asText()).isEqualTo("g-1");

        generation.set("g-2");
        gateway.statusOrNull(); // stands in for a fresh connect: initialize is the only real writer

        Path second = dir.resolve("second");
        TraceServerFixture.Run after = TraceServerFixture.run(second,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(after.entries().get(0).path("generationId").asText())
                .as("the recorded generation follows the cache, so slicing still separates the two")
                .isEqualTo("g-2");
    }

    @Test
    void aGenerationNoCallWasServedFromIsNotRecorded(@TempDir Path dir) throws Exception {
        // Feature 442 narrowed 370's "a change nothing observes is invisible": the label now follows what
        // the binding SERVED, so a generation that exists but has served no call is still not recorded,
        // and nothing probes for it. The source here is a stub, so the label assertion only pins that a
        // bound source wins over the status cache; the probe count is what catches a reintroduced per-call
        // probe. The served-versus-published truth on a real index is pinned by
        // RetrievalServiceServedGenerationTest.aVerifiedReadRecordsItsGenerationAndTheNextPublicationMovesIt.
        AtomicReference<String> generation = new AtomicReference<>("g-1");
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayReporting(generation, probes);
        gateway.statusOrNull();
        gateway.installServedGenerationSource(() -> new McpToolGateway.ServedGeneration(true, "g-1"));
        probes.set(0);

        generation.set("g-2"); // an external `er index` completes; no call has been served from it

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(run.entries().get(0).path("generationId").asText()).isEqualTo("g-1");
        assertThat(probes.get()).isZero();
    }

    @Test
    void anUnobservedGenerationIsRecordedAsNullRatherThanProbedFor(@TempDir Path dir) throws Exception {
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayReporting(new AtomicReference<>("g-1"), probes);
        // Deliberately no initialize: nothing has observed a status yet.

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        JsonNode entry = run.entries().get(0);
        assertThat(entry.has("generationId")).isTrue();
        assertThat(entry.path("generationId").isNull())
                .as("unobserved is recorded as null, never omitted and never probed for")
                .isTrue();
        assertThat(probes.get()).isZero();
    }

    @Test
    void theSummariserStillSlicesTheGenerationsItIsGiven(@TempDir Path dir) throws Exception {
        // FR-018's slicing is unaffected by WHERE the generation came from: it slices whatever the
        // records carry. This is why the slice rule is tested exhaustively against hand-authored
        // records in TraceGenerationSliceTest rather than only here.
        AtomicReference<String> generation = new AtomicReference<>("g-1");
        McpToolGateway gateway = gatewayReporting(generation, new AtomicInteger());
        gateway.statusOrNull();
        TraceServerFixture.run(dir, new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "search_artifacts", "{\"query\":\"x\"}"));

        generation.set("g-2");
        gateway.statusOrNull();
        TraceServerFixture.run(dir, new TraceServerFixture.SteppingClock(1L, 1L), gateway,
                TraceServerFixture.call(1, "search_source", "{\"query\":\"y\"}"));

        TraceSummariser.Summary summary =
                new TraceSummariser(TraceConfigResources.load()).summarise(dir);

        assertThat(summary.generations().stream().map(TraceSummariser.GenerationBlock::generationId))
                .containsExactlyInAnyOrder("g-1", "g-2");
    }
}
