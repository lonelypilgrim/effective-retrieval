package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 383 — the facade wiring: eviction is bounded, the active project and in-flight index
 * roots are pinned, a re-bound project answers the same, and nothing reaches stdout.
 *
 * <p><b>The normalization trap this file exists to pin.</b> The cache normalizes its own keys,
 * because not every one of the sixteen call sites normalized before the lookup. The facade,
 * meanwhile, may store {@code activeProjectRoot} exactly as its caller supplied it. Compare those
 * two raw and the protection predicate silently answers "not in use" for the single most important
 * entry in the cache — and nothing shows it until the cache fills, at which point the active
 * project is evicted underneath a live session. The same trap applies to the in-flight index set,
 * and the first draft of the plan had closed only the first of the two.
 */
@io.effective.retrieval.core.api.testing.Sequential // this class calls System.setOut
class BoundProjectEvictionFacadeTest {

    @TempDir
    Path tempDir;

    private McpRetrievalFacade facade;
    private McpToolGateway gateway;

    private void newFacade(int capacity) {
        facade = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.setBoundProjectCapacityForTest(capacity);
        gateway = McpServerMain.gatewayForTier(true, facade, RetrievalRuntimeFactory.withPlugins(
                List.of(new io.effective.retrieval.core.runtime.index.SnapshotTestFixtures
                        .MinimalPlugin())));
    }

    /**
     * A genuinely indexed project.
     *
     * <p>The first draft of this file used an empty {@code .effective-retrieval} directory, which
     * is cheap and proves nothing: the bind sites are gated on a SUCCEEDED/REUSED index state, so
     * an unindexed root constructs no service and the cache stays at zero. Every assertion here is
     * about which services are resident, so the fixture has to produce some.
     */
    @SuppressWarnings("unchecked")
    private Path indexedProject(String name) throws Exception {
        Path root = tempDir.resolve(name);
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("src/main/java/example/Svc" + Math.abs(name.hashCode()) + ".java"),
                "package example;\n\nclass Svc" + Math.abs(name.hashCode())
                        + " {\n    void run() {\n        int v = 1;\n    }\n}\n");
        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString()));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", root.toString()));
            return "SUCCEEDED".equals(status.get("state"));
        }, Duration.ofSeconds(20));
        return root;
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static Path abs(Path p) {
        return p.toAbsolutePath().normalize();
    }

    @Test
    void the_cache_holds_at_its_capacity_across_many_distinct_projects() throws Exception {
        // US1/SC-001's mechanism at the facade layer: before this feature, this loop left one
        // service resident per project and the process died at a heap-dependent count.
        newFacade(2);

        for (int i = 0; i < 8; i++) {
            facade.indexStatus(indexedProject("project-" + i));
        }

        assertThat(facade.boundServiceCountForTest())
                .as("FR-001: resident services are bounded, not one per project ever seen")
                .isEqualTo(2);
    }

    @Test
    void two_spellings_of_one_root_do_not_become_two_resident_copies() throws Exception {
        // C7 at the facade layer. Without key normalization inside the cache, a project reached by
        // a non-normalized path pays for its index twice and occupies two slots of a two-slot cache.
        newFacade(2);
        Path root = indexedProject("normalized");

        facade.indexStatus(root);
        facade.indexStatus(root.resolve("..").resolve(root.getFileName()));

        assertThat(facade.boundServiceCountForTest()).isEqualTo(1);
        assertThat(facade.boundProjectKeysForTest()).containsExactly(abs(root));
    }

    @Test
    void the_active_project_survives_binds_that_would_otherwise_evict_it() throws Exception {
        // R6 source 1, asserted on RESIDENCY rather than on the predicate. Checking
        // isProjectInUseForTest alone tests the predicate in isolation; this fills the cache past
        // capacity and asserts the active project is still there — which is the behaviour that
        // matters and the one a facade wired with a `root -> false` predicate would fail.
        newFacade(2);
        Path active = indexedProject("active");
        // The fillers are indexed BEFORE the switch. Indexing goes through the gateway, and
        // `inspect` auto-binds — so building them afterwards would quietly move the active project
        // to the last one inspected, and the test would fail for a fixture reason rather than a
        // behavioural one. (It did, the first time.)
        List<Path> fillers = List.of(indexedProject("other-a"), indexedProject("other-b"),
                indexedProject("other-c"));

        facade.switchProject(active.resolve("..").resolve(active.getFileName()));
        assertThat(facade.activeProjectRootForTest())
                .as("precondition: the switch actually bound the project").isNotNull();

        for (Path filler : fillers) {
            facade.indexStatus(filler); // indexStatus(Path) binds a service without rebinding active
        }

        assertThat(facade.boundProjectKeysForTest())
                .as("R6/FR-003: the active project is protected despite being bound un-normalized")
                .contains(abs(active));
        assertThat(facade.isProjectInUseForTest(active)).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void an_indexing_root_is_pinned_inside_the_real_index_run_and_released_after() throws Exception {
        // R6 source 2 and T014's ordering claim, driven through PRODUCTION runIndex.
        //
        // The first version of this test called a test-only method that duplicated runIndex's
        // add/finally-remove. Deleting the pin from runIndex left it green, because it was
        // exercising its own copy — a guard that could not fail. The observer below is invoked
        // from inside the real runIndex, between the pin and the index work, so the assertion
        // rides the production path or does not run.
        newFacade(2);
        Path root = tempDir.resolve("pinned-during-index");
        write(root.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>
                """);
        write(root.resolve("src/main/java/example/Pinned.java"),
                "package example;\n\nclass Pinned {\n    void run() {\n        int v = 1;\n    }\n}\n");
        Path unnormalized = root.resolve("..").resolve(root.getFileName());

        boolean[] pinnedDuringIndex = new boolean[1];
        facade.setIndexPinObserverForTest(
                () -> pinnedDuringIndex[0] = facade.isProjectInUseForTest(unnormalized));

        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString()));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", root.toString()));
            return "SUCCEEDED".equals(status.get("state"));
        }, Duration.ofSeconds(20));

        assertThat(pinnedDuringIndex[0])
                .as("FR-003: pinned before index work runs, and matched despite the spelling")
                .isTrue();
        assertThat(facade.isIndexingForTest(root))
                .as("the index pin is released once the job ends, or the cache loses a slot for good")
                .isFalse();
    }

    @Test
    void a_project_being_indexed_is_not_evicted_by_concurrent_binds() throws Exception {
        // US3 AS2 at the FACADE layer, on the real cache rather than a fake pinned set. The cache
        // policy tests use a test-supplied predicate; without this, a facade wired with
        // `root -> false` would pass every one of them.
        newFacade(2);
        Path indexing = tempDir.resolve("busy");
        write(indexing.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>
                """);
        write(indexing.resolve("src/main/java/example/Busy.java"),
                "package example;\n\nclass Busy {\n    void run() {\n        int v = 1;\n    }\n}\n");

        // The intruders are indexed UP FRONT because building them inside the observer hangs —
        // and the reason is EXECUTOR STARVATION, not the monitor inversion an earlier version of
        // this comment claimed. The coordinator runs maxConcurrentJobs = 1, so a reindex submitted
        // from inside the observer queues behind the job whose only thread is sitting in the
        // observer, and the await times out. runJob is not synchronized, so no monitor is held
        // here at all. Recorded because the first explanation was wrong and was briefly published
        // as independent confirmation of a claim that was itself wrong.
        List<Path> intruders = List.of(indexedProject("intruder-a"), indexedProject("intruder-b"),
                indexedProject("intruder-c"));

        List<Path> keysWhileIndexing = new java.util.ArrayList<>();
        facade.setIndexPinObserverForTest(() -> {
            for (Path intruder : intruders) {
                facade.indexStatus(intruder); // fill past capacity while the job holds its pin
            }
            keysWhileIndexing.addAll(facade.boundProjectKeysForTest());
        });

        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", indexing.toString()));
        AwaitUntil.awaitUntil(() -> !keysWhileIndexing.isEmpty(), Duration.ofSeconds(20));

        assertThat(keysWhileIndexing)
                .as("US3 AS2: three binds past capacity did not evict the project being indexed")
                .contains(abs(indexing));

        // Let the job finish before the temp directory is torn down. Without this the background
        // indexer still holds the tree open when JUnit deletes it, and the test errors during
        // context close — a real failure, but for a lifecycle reason rather than a behavioural one.
        AwaitUntil.awaitUntil(() -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", indexing.toString()));
            return "SUCCEEDED".equals(status.get("state")) || "FAILED".equals(status.get("state"));
        }, Duration.ofSeconds(20));
    }

    @Test
    void a_project_evicted_and_re_bound_reports_the_same_status_it_reported_first() throws Exception {
        // SC-003: eviction is permitted to cost latency and nothing else.
        newFacade(2);
        Path subject = indexedProject("subject");
        RetrievalStatus first = facade.indexStatus(subject);

        facade.indexStatus(indexedProject("filler-a"));
        facade.indexStatus(indexedProject("filler-b"));
        assertThat(facade.boundProjectKeysForTest())
                .as("precondition: the subject really was evicted")
                .doesNotContain(abs(subject));

        RetrievalStatus rebound = facade.indexStatus(subject);

        assertThat(rebound.freshness()).isEqualTo(first.freshness());
        assertThat(rebound.artifactGenerationId()).isEqualTo(first.artifactGenerationId());
        assertThat(rebound.graphGenerationId()).isEqualTo(first.graphGenerationId());
        assertThat(rebound.diagnostics()).extracting("code")
                .isEqualTo(first.diagnostics().stream().map(d -> d.code()).toList());
        assertThat(rebound.validationSummary()).isEqualTo(first.validationSummary());
    }

    @Test
    void a_rejected_capacity_override_never_writes_to_stdout_on_the_production_path() {
        // FR-007, driven through the REAL resolveBoundProjectCapacity() by seating the environment
        // value, not by re-implementing resolve-and-log in a test-only method.
        //
        // Two earlier versions of this test could not fail. The first called Logger.warning
        // itself, proving only that JUL does not print to stdout. The second called a test-only
        // copy of the resolution — so a System.out.println added to the production method stayed
        // green, which is verbatim the defect the same review round had just fixed elsewhere. Only
        // the INPUT is injected here; the code under test is the shipped path.
        //
        // Why it is worth this much care: the process speaks JSON-RPC over stdio. One unframed
        // line on stdout corrupts the transport for every later call on the connection.
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        McpRetrievalFacade subject =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        subject.setBoundProjectCapacityEnvForTest(() -> "not-a-number");
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            // switchProject reaches boundServices() unconditionally, so the capacity really is
            // resolved and the rejection really is emitted. A no-arg indexStatus() does NOT: with
            // nothing auto-bindable it returns before touching the cache, the resolution never
            // runs, and the capture is trivially empty — the sabotage check caught that, which is
            // the third time on this one assertion that running the negative control was the only
            // thing separating a guard from a decoration.
            subject.switchProject(tempDir.resolve("anything"));
        } finally {
            System.setOut(originalOut);
        }

        assertThat(captured.toString(StandardCharsets.UTF_8))
                .as("FR-007: stdout carries JSON-RPC frames only — the diagnostic goes to stderr")
                .isEmpty();
    }

    @Test
    void the_rejected_override_diagnostic_names_the_value_and_the_capacity_used() {
        // The other half of FR-007: stdout silence alone would be satisfied by emitting nothing,
        // which is precisely the silent-substitution the requirement exists to prevent.
        BoundProjectCapacity.Resolved resolved =
                BoundProjectCapacity.resolve("not-a-number", 8L * 1024 * 1024 * 1024);

        assertThat(resolved.rejection()).isPresent();
        assertThat(resolved.rejection().orElseThrow())
                .contains(BoundProjectCapacity.ENV_VAR)
                .contains("not-a-number")
                .contains("4");
    }

    @Test
    @SuppressWarnings("unchecked")
    void a_finished_index_stops_reserving_a_slot_and_the_warm_path_survives() throws Exception {
        // The production guard for runIndex's release, on the REAL path: the coordinator's index
        // thread is a fixed-pool thread that stays alive and idle between jobs, so a record it
        // never releases is immortal. Deleting `releaseHandedOut()` from runIndex's finally makes
        // this red — occupancy goes to 3 with the finished root pinned by that idle thread.
        //
        // I briefly published the opposite: that this test could not fail. That was wrong, and the
        // reason is worth more than the correction. The sabotage I ran to "prove" it had silently
        // not applied — a string replace with no assertion, against text that had since been
        // reworded. A control that fails to apply is indistinguishable from a control that ran and
        // passed, so it read as a vacuous test and I wrote that conclusion into three documents.
        // Same failure mode as the `while (false)` control earlier in this feature, which failed to
        // COMPILE and looked equally like a pass. Assert that the sabotage landed, every time.
        newFacade(2);
        // ORDER MATTERS, and getting it wrong made the first version of this test pass against the
        // bug. Every indexedProject() call runs a reindex on the same executor thread, so if the
        // warm projects are built AFTER the subject, the index thread's stale record is already
        // overwritten and there is nothing left to reserve a slot. The subject must be the LAST
        // thing indexed, which is also the realistic shape: an agent indexes a project, then works
        // between two others.
        Path a = indexedProject("warm-a");
        Path b = indexedProject("warm-b");
        Path indexed = indexedProject("finished-index");
        assertThat(facade.isIndexingForTest(indexed))
                .as("precondition: the job has ended, so nothing should still pin its root")
                .isFalse();
        // Move the ACTIVE binding off the subject before measuring. `inspect` auto-binds, so the
        // last project indexed is also the active one, and the active project is pinned by design
        // (FR-003). Without this the test would fail for that entirely legitimate reason and read
        // as a stale-pin bug — it did, first time round. Isolating the two pin sources is the only
        // way this assertion means what it says.
        facade.switchProject(a);

        for (int i = 0; i < 5; i++) {
            facade.indexStatus(a);
            facade.indexStatus(b);
        }

        assertThat(facade.boundProjectKeysForTest())
                .as("the finished index root no longer reserves a slot, so A and B both stay warm")
                .containsExactly(abs(a), abs(b));
    }

    @Test
    void a_read_that_finished_through_the_gateway_no_longer_holds_its_slot() throws Exception {
        // I-1 from the final review, and a capacity defect rather than tidiness. Thirteen of the
        // sixteen cache lookups are read paths with no window to close, so the dispatch thread's
        // LAST lookup stayed protected until its next one. A protected entry cannot be evicted, so
        // a finished `inspect` could hold a slot while another thread bound more projects — three
        // ~1 GB services resident on a 4 GB heap, which is arm A's death configuration reached by
        // a different route. The release is wired once at the gateway's dispatch boundary.
        //
        // The evictor must be ANOTHER thread: a thread never protects a root against itself, so
        // the dispatch thread's own later binds drain straight past its own stale record and the
        // defect is invisible. Two earlier fixtures for this missed that and passed under an
        // asserted sabotage.
        newFacade(2);
        Path read = indexedProject("gateway-read");
        Path other1 = indexedProject("gateway-other-1");
        Path other2 = indexedProject("gateway-other-2");

        gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", read.toString()));

        Thread evictor = new Thread(() -> {
            facade.indexStatus(other1);
            facade.indexStatus(other2);
        });
        evictor.start();
        evictor.join();

        assertThat(facade.boundProjectKeysForTest())
                .as("the finished gateway call released its hold, so `read` was evictable")
                .doesNotContain(abs(read));
        assertThat(facade.boundServiceCountForTest())
                .as("and the bound is respected rather than overflowed")
                .isEqualTo(2);
    }

    @Test
    void distinct_binds_settle_at_exactly_capacity_with_the_most_recent_surviving()
            throws Exception {
        // Replaces a genuinely vacuous assertion. The first version asserted
        // `isLessThanOrEqualTo(3)` and `isNotEmpty()`, which three distinct binds satisfy with NO
        // eviction at all (capacity 2 plus a pinned active project) — exactly the shape TQ-004
        // names. Exact size and exact surviving keys, the same discipline the cache's own tests use.
        newFacade(2);
        Path a = indexedProject("route-a");
        Path b = indexedProject("route-b");
        Path c = indexedProject("route-c");

        facade.indexStatus(a);
        facade.indexStatus(b);
        facade.indexStatus(c);

        assertThat(facade.boundServiceCountForTest()).isEqualTo(2);
        assertThat(facade.boundProjectKeysForTest())
                .as("the two most recently used survive; the eldest was evicted and released")
                .containsExactly(abs(b), abs(c));
    }
}
