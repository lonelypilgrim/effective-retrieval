package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.DegradationCauses;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Kind;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Prepared;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 533 (T008, SC-001): the CLI gate over the T007 fixtures. Each cell runs the real command over a real
 * project. The HEAD baseline for a cell is HEAD's own renderer applied to the exact status the command saw:
 * {@code renderStatus} for text and {@code statusPayload} for JSON. Neither changes in this feature, so a cell's
 * stdout equals what HEAD printed for the same status.
 *
 * <p>Lives in {@code retrieval-tests}, not {@code retrieval-cli}: the fixtures are here, and this module depends on
 * the CLI rather than the other way round. It shares the CLI's package to reach those package-private renderers.
 */
class DegradedExitTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> NEW_KEYS = Set.of("ok", "degraded", "degradedCauses");

    static Stream<Arguments> indexCells() {
        List<Arguments> cells = new ArrayList<>();
        for (Kind kind : List.of(Kind.CLEAN, Kind.EXTRACTION_INCOMPLETE, Kind.IMPLAUSIBLE, Kind.COVERAGE_VIOLATION,
                Kind.FAILED_INDEX)) {
            for (boolean reindex : new boolean[] {false, true}) {
                for (boolean degradedOk : new boolean[] {false, true}) {
                    for (boolean json : new boolean[] {false, true}) {
                        cells.add(Arguments.of(kind, reindex, degradedOk, json));
                    }
                }
            }
        }
        return cells.stream();
    }

    @ParameterizedTest(name = "{0} reindex={1} degradedOk={2} json={3}")
    @MethodSource("indexCells")
    void indexExitsByThePublishedState(Kind kind, boolean reindex, boolean degradedOk, boolean json,
                                       @TempDir Path dir) throws Exception {
        Prepared prepared = DegradedIndexFixtures.prepareForIndex(kind, dir);
        Optional<String> prior = manifestGeneration(prepared.root());
        List<String> args = new ArrayList<>(reindex ? List.of("index", "reindex") : List.of("index"));
        args.add(prepared.root().toString());
        if (degradedOk) {
            args.add("--degraded-ok");
        }
        args.addAll(List.of("--format", json ? "json" : "plain"));

        Run run = run(prepared, args);

        RetrievalStatus seen = run.facade.indexed;
        assertThat(seen.freshness()).as("the fixture reached its producing state").isEqualTo(kind.producing());
        assertCell(kind, "index", run, seen, degradedOk, json, prior, statusPayload("index", seen));
    }

    @ParameterizedTest(name = "{0} degradedOk={1} json={2}")
    @MethodSource("importCells")
    void snapshotImportExitsByTheInstalledState(Kind kind, boolean degradedOk, boolean json, @TempDir Path dir)
            throws Exception {
        Prepared prepared = DegradedIndexFixtures.prepareForImport(kind, dir);
        Optional<String> prior = manifestGeneration(prepared.root());
        List<String> args = new ArrayList<>(List.of("snapshot", "import", "--project-root",
                prepared.root().toString(), "--in", prepared.bundle().toString(), "--overwrite"));
        if (degradedOk) {
            args.add("--degraded-ok");
        }
        args.addAll(List.of("--format", json ? "json" : "plain"));

        Run run = run(prepared, args);

        RetrievalStatus seen = run.facade.imported;
        String expectedState = kind == Kind.CLEAN ? "FRESH" : kind.producing();
        assertThat(seen.freshness()).as("the fixture reached its producing state").isEqualTo(expectedState);
        assertCell(kind, "imported index", run, seen, degradedOk, json, prior, null);
    }

    static Stream<Arguments> importCells() {
        List<Arguments> cells = new ArrayList<>();
        for (Kind kind : List.of(Kind.CLEAN, Kind.DEGRADED_IMPORT, Kind.FAILED_IMPORT)) {
            for (boolean degradedOk : new boolean[] {false, true}) {
                for (boolean json : new boolean[] {false, true}) {
                    cells.add(Arguments.of(kind, degradedOk, json));
                }
            }
        }
        return cells.stream();
    }

    /**
     * Read-only commands keep HEAD's exit in every state and never exit 3 (FR-006). Their handlers do not change in
     * this feature; the cell checks the one thing that could: that no new exit or stderr line reaches them.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    void readOnlyCommandsNeverExitThree(Kind kind, @TempDir Path dir) throws Exception {
        Prepared prepared = DegradedIndexFixtures.prepare(kind, dir);
        Path bundle = dir.resolve("read-only-export.bundle");
        for (List<String> args : List.of(
                List.of("status"),
                List.of("status", "--format", "json"),
                List.of("index", "status"),
                List.of("index", "status", "--format", "json"),
                List.of("index", "diagnose"),
                List.of("snapshot", "export", "--project-root", prepared.root().toString(), "--out",
                        bundle.toString()))) {
            Run run = run(prepared, args);
            assertThat(run.exit).as(kind + " " + args).isIn(0, 1).isNotEqualTo(JavaRetrievalCli.DEGRADED);
            assertThat(run.stderr).as(kind + " " + args).doesNotContain("--degraded-ok");
        }
    }

    @Test
    void theFlagIsAnUnknownOptionOnReadOnlyCommands(@TempDir Path dir) throws Exception {
        Prepared prepared = DegradedIndexFixtures.prepare(Kind.EXTRACTION_INCOMPLETE, dir);
        for (List<String> args : List.of(List.of("status", "--degraded-ok"),
                List.of("index", "status", "--degraded-ok"),
                List.of("snapshot", "export", "--project-root", prepared.root().toString(), "--degraded-ok"))) {
            Run run = run(prepared, args);
            assertThat(run.exit).as(args.toString()).isEqualTo(2);
            assertThat(run.stderr).as(args.toString()).contains("Unknown option: --degraded-ok");
        }
    }

    @Test
    void theHelpNamesTheFlagAndExitThree(@TempDir Path dir) throws Exception {
        Prepared prepared = DegradedIndexFixtures.prepare(Kind.CLEAN, dir);
        Run usage = run(prepared, List.of());
        assertThat(usage.stderr).contains(JavaRetrievalCli.DEGRADED_EXIT_HELP);
        assertThat(JavaRetrievalCli.DEGRADED_EXIT_HELP).contains("--degraded-ok", "exit 3", "PARTIAL", "INVALID");
        Run snapshot = run(prepared, List.of("snapshot", "--format", "plain"));
        assertThat(snapshot.stdout).contains("snapshot import --project-root <path> [--in <bundle-path>] "
                + "[--overwrite] [--degraded-ok] [--format json|text]", JavaRetrievalCli.DEGRADED_EXIT_HELP);
    }

    // ---- the per-cell assertions ----

    private static void assertCell(Kind kind, String subject, Run run, RetrievalStatus seen, boolean degradedOk,
                                   boolean json, Optional<String> prior, java.util.Map<String, Object> headPayload)
            throws Exception {
        boolean failed = "FAILED".equals(seen.freshness());
        boolean degraded = DegradationCauses.isDegraded(seen.freshness());
        int expectedExit = failed ? 1 : degraded && !degradedOk ? JavaRetrievalCli.DEGRADED : 0;
        assertThat(run.exit).as("exit").isEqualTo(expectedExit);

        // Published (or refused) before the exit was chosen.
        Optional<String> after = manifestGeneration(run.root);
        if (failed) {
            assertThat(after).as("a FAILED run publishes nothing").isEqualTo(prior);
        } else {
            assertThat(after).as("the generation is published").contains(seen.artifactGenerationId());
        }

        List<String> causes = DegradationCauses.of(seen);
        assertThat(causes).as("the fixture's exact causes")
                .containsExactlyElementsOf(degraded ? kind.causes() : List.of());
        String expectedStderr = degraded
                ? subject + " is " + seen.freshness() + " (" + String.join(", ", kind.causes()) + "); "
                        + (degradedOk ? "accepted by --degraded-ok" : "exit 3 — pass --degraded-ok to accept")
                        + System.lineSeparator()
                : "";
        assertThat(run.stderr).as("stderr").isEqualTo(expectedStderr);

        if (!json) {
            String prefix = subject.equals("index") ? "" : "snapshot import: ";
            assertThat(run.stdout).as("text stdout is HEAD's rendering")
                    .isEqualTo(prefix + JavaRetrievalCli.renderStatus(seen) + System.lineSeparator());
            return;
        }
        JsonNode body = JSON.readTree(run.stdout.strip());
        assertThat(body.path("ok").asBoolean()).as("ok is exit == 0").isEqualTo(expectedExit == 0);
        if (degraded) {
            assertThat(body.path("degraded").asBoolean()).isTrue();
            List<String> wire = new ArrayList<>();
            body.path("degradedCauses").forEach(c -> wire.add(c.asText()));
            assertThat(wire).containsExactlyElementsOf(kind.causes())
                    .doesNotContain("index.degraded_cause_unrecorded");
        } else {
            assertThat(body.has("degraded")).isFalse();
            assertThat(body.has("degradedCauses")).isFalse();
        }
        if (headPayload != null) {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            CliJson.writeStrict(new PrintStream(head, true, StandardCharsets.UTF_8), headPayload);
            assertThat(withoutNewKeys(body)).as("the rest of the payload is HEAD's")
                    .isEqualTo(withoutNewKeys(JSON.readTree(head.toString(StandardCharsets.UTF_8).strip())));
        } else {
            Set<String> keys = new LinkedHashSet<>();
            body.fieldNames().forEachRemaining(keys::add);
            keys.removeAll(NEW_KEYS);
            // CliJson omits a null value, so a FAILED import (no generation) has no generationId, as at HEAD.
            List<String> headKeys = seen.artifactGenerationId() == null
                    ? List.of("command", "bundlePath", "freshness", "diagnosticCount", "diagnostics")
                    : List.of("command", "bundlePath", "freshness", "generationId", "diagnosticCount", "diagnostics");
            assertThat(keys).as("import keeps HEAD's keys").containsExactlyElementsOf(headKeys);
            assertThat(body.path("freshness").asText()).isEqualTo(seen.freshness());
        }
    }

    private static JsonNode withoutNewKeys(JsonNode node) {
        ObjectNode copy = node.deepCopy();
        for (Iterator<String> it = copy.fieldNames(); it.hasNext(); ) {
            if (NEW_KEYS.contains(it.next())) {
                it.remove();
            }
        }
        return copy;
    }

    // ---- running the CLI ----

    private static Run run(Prepared prepared, List<String> args) {
        RetrievalService service = prepared.factory().create(prepared.root());
        Capturing facade = new Capturing(service);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), facade,
                    new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
            return new Run(prepared.root(), exit, out.toString(StandardCharsets.UTF_8),
                    err.toString(StandardCharsets.UTF_8), facade);
        } finally {
            service.release();
        }
    }

    private static Optional<String> manifestGeneration(Path root) {
        return new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root))
                .map(IndexingManifest::generationId);
    }

    private static java.util.Map<String, Object> statusPayload(String command, RetrievalStatus status) {
        return JavaRetrievalCli.statusPayload(command, status);
    }

    private record Run(Path root, int exit, String stdout, String stderr, Capturing facade) {
    }

    /** The real facade, recording the status each producing command returned. */
    private static final class Capturing extends RetrievalCliFacade {
        private RetrievalStatus indexed;
        private RetrievalStatus imported;

        Capturing(RetrievalService service) {
            super(service);
        }

        @Override
        public RetrievalStatus index(Path projectRoot, boolean force) {
            indexed = super.index(projectRoot, force);
            return indexed;
        }

        @Override
        public RetrievalStatus importSnapshot(Path bundleSource, boolean overwrite) {
            imported = super.importSnapshot(bundleSource, overwrite);
            return imported;
        }
    }
}
