package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.CompilationUnit;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484, research R12 (spec FR-005, FR-005a, FR-005b; TQ-013, TQ-014): the budget is a share of
 * the heap left free when the run's cache is created, and a full collection during the run releases
 * the cached units.
 *
 * <p>Every reading comes from an injected {@link HeapProbe}, so the figures are exact on any test JVM
 * and collector. The default probe the service uses in production is covered by
 * {@link RuntimeHeapProbeTest}.
 */
class ParseCachePressureTest {

    private static final String CACHE_SLOT = "java-parse.parse-cache";
    private static final long GIB = 1L << 30;
    private static final long HEAP = 4 * GIB;

    /** A probe whose readings the test sets. */
    private static final class Probe implements HeapProbe {
        final long max;
        long occupied;
        long fullCollections;

        Probe(long max, long occupied, long fullCollections) {
            this.max = max;
            this.occupied = occupied;
            this.fullCollections = fullCollections;
        }

        @Override
        public long maxHeapBytes() {
            return max;
        }

        @Override
        public long occupiedHeapBytes() {
            return occupied;
        }

        @Override
        public long fullCollections() {
            return fullCollections;
        }
    }

    private static ProjectProfile profile() {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, Map.of("parseCacheHeapShare", 0.5)), List.of(), Map.of(), "gen-1");
    }

    private static ParseService service(ParseRunState state, HeapProbe probe) {
        // Feature 486: uncompacted, so the arithmetic below keeps 484's pinned ratio of 24.
        return ParseService.forRun(state, profile(), Optional.of(17), 25, "gen-1", probe, AstCompaction.NONE);
    }

    private static AdmissionParsedUnitCache cache(ParseRunState state) {
        return state.get(CACHE_SLOT);
    }

    private static Path write(Path dir, String type, String body) throws IOException {
        Path file = dir.resolve(type + ".java");
        Files.writeString(file, body, StandardCharsets.US_ASCII);
        return file;
    }

    private static Path small(Path dir, String type) throws IOException {
        return write(dir, type, "package p;\n/** " + type + " doc. */\nclass " + type + " { void m() {} }\n");
    }

    private static List<Diagnostic> refusals(ParseService service) {
        return service.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.FILE_TOO_LARGE.equals(d.code())).toList();
    }

    private static Diagnostic info(ParseService service) {
        return service.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.PARSE_CACHE.equals(d.code())).findFirst().orElseThrow();
    }

    @Test
    void theEffectiveBudgetIsTheShareOfTheHeapLeftFreeAtCacheCreation() {
        // (4 GiB - 1 GiB) x 0.5 / 24 = 67,108,864 source bytes. The ceiling is the same formula at
        // occupancy 0: floor(4 GiB x 0.5 / 24) = 89,478,485.
        assertThat(ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_UNCOMPACTED).as("the arithmetic below assumes 24").isEqualTo(24);
        ParseRunState state = ParseRunState.create();
        service(state, new Probe(HEAP, GIB, -1));

        assertThat(cache(state).budgetSourceBytes()).isEqualTo(67_108_864L);
        assertThat(cache(state).occupiedHeapBytes()).isEqualTo(GIB);
        assertThat(cache(state).receipt()).endsWith(" budgetSourceBytes=67108864 entryCap=0"
                + " occupiedHeapBytes=1073741824 pressureReleases=0 releasedUnits=0");
    }

    @Test
    void theInfoRecordCarriesTheCeilingWhateverTheOccupancy() {
        // FR-009: identical runs must produce identical manifests, so the occupancy-dependent figure
        // is never in the INFO record.
        ParseService idle = service(ParseRunState.create(), new Probe(HEAP, 0, -1));
        ParseService busy = service(ParseRunState.create(), new Probe(HEAP, 3 * GIB, -1));

        assertThat(info(busy).message()).isEqualTo(info(idle).message());
        assertThat(info(busy).details()).isEqualTo(info(idle).details())
                .containsEntry("budgetCeilingSourceBytes", 89_478_485L);
    }

    @Test
    void occupancyAtOrAboveTheMaximumHeapLeavesAZeroBudgetAndAdmitsNothing(@TempDir Path dir) throws IOException {
        Path a = small(dir, "A");
        for (long occupied : new long[] {HEAP, HEAP + GIB, Long.MAX_VALUE}) {
            ParseRunState state = ParseRunState.create();
            ParseService svc = service(state, new Probe(HEAP, occupied, -1));

            ParsedUnit first = svc.parse(a);
            ParsedUnit second = svc.parse(a);

            assertThat(cache(state).budgetSourceBytes()).as("occupancy %d", occupied).isZero();
            assertThat(first.success()).isTrue();
            assertThat(second).as("nothing was admitted, so the second request re-parses").isNotSameAs(first);
            assertThat(svc.backendParseInvocations()).isEqualTo(2);
            assertThat(cache(state).admittedUnits()).isZero();
            assertThat(cache(state).notAdmitted()).isEqualTo(2);
        }
    }

    @Test
    void aHeapMoreThanHalfOccupiedAtCacheCreationCachesNothingAndChangesNoOutput(@TempDir Path dir)
            throws IOException {
        // FR-005c: 2 GiB + 1 byte occupied of 4 GiB. The formula alone would give a budget of
        // 44,739,242 source bytes; the cutoff makes it 0. The INFO record and the parsed trees are the
        // same as an uncrowded run's.
        Path a = small(dir, "A");
        long occupied = HEAP / 2 + 1;
        ParseRunState crowdedState = ParseRunState.create();
        ParseService crowded = service(crowdedState, new Probe(HEAP, occupied, 0));
        ParseService idle = service(ParseRunState.create(), new Probe(HEAP, 0, 0));

        ParsedUnit first = crowded.parse(a);
        ParsedUnit second = crowded.parse(a);

        assertThat(second).as("nothing was admitted, so the second request re-parses").isNotSameAs(first);
        assertThat(crowded.backendParseInvocations()).isEqualTo(2);
        assertThat(cache(crowdedState).admittedUnits()).isZero();
        assertThat(cache(crowdedState).receipt()).isEqualTo("java-parse parse-cache receipt: requests=2 hits=0"
                + " backendParses=2 refusalAnswers=0 admittedUnits=0 admittedSourceBytes=0 notAdmitted=2"
                + " failures=0 budgetSourceBytes=0 entryCap=0 occupiedHeapBytes=" + occupied
                + " pressureReleases=0 releasedUnits=0");
        assertThat(first.compilationUnit().orElseThrow().toString())
                .isEqualTo(idle.parse(a).compilationUnit().orElseThrow().toString());
        assertThat(info(crowded).message()).isEqualTo(info(idle).message())
                .contains(", and nothing when more than half of it is occupied; ");
        assertThat(info(crowded).details()).isEqualTo(info(idle).details());
    }

    @Test
    void anEmptyFileIsNotAdmittedAtAZeroBudget(@TempDir Path dir) throws IOException {
        // T048 fold: 0 + 0 bytes does not exceed a 0 budget, so without a guard an empty file was
        // admitted while the cutoff said nothing is cached.
        Path empty = write(dir, "Empty", "");
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, new Probe(HEAP, HEAP / 2 + 1, -1));

        ParsedUnit first = svc.parse(empty);

        assertThat(first.success()).as("an empty file parses").isTrue();
        assertThat(svc.parse(empty)).isNotSameAs(first);
        assertThat(cache(state).admittedUnits()).isZero();
        assertThat(cache(state)).isEmpty();
    }

    @Test
    void aHeapExactlyHalfOccupiedStillCaches(@TempDir Path dir) throws IOException {
        // (4 GiB - 2 GiB) x 0.5 / 24 = 44,739,242 source bytes.
        Path a = small(dir, "A");
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, new Probe(HEAP, HEAP / 2, 0));

        ParsedUnit first = svc.parse(a);

        assertThat(cache(state).budgetSourceBytes()).isEqualTo(44_739_242L);
        assertThat(svc.parse(a)).isSameAs(first);
    }

    @Test
    void aFullCollectionReleasesTheParsedUnitsAndKeepsTheRefusalMarkers(@TempDir Path dir) throws IOException {
        // A and B are admitted and H is refused (a marker). Then a full collection is counted. C's
        // backend parse notices it: A and B are removed, C is not admitted, H's marker stays.
        Path a = small(dir, "A");
        Path b = small(dir, "B");
        Path c = small(dir, "C");
        Path h = write(dir, "H", "package p; class H {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        Probe probe = new Probe(HEAP, 0, 5);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        ParsedUnit firstA = svc.parse(a);
        svc.parse(b);
        ParsedUnit marker = svc.parse(h);
        assertThat(cache(state)).containsOnlyKeys(key(a), key(b), key(h));

        probe.fullCollections = 6;
        svc.parse(c);

        assertThat(cache(state)).as("only the refusal marker survives").containsOnlyKeys(key(h));
        assertThat(cache(state).pressureReleases()).isEqualTo(1);
        assertThat(cache(state).releasedUnits()).isEqualTo(2);

        // The refused file is still answered by its marker: no parse, and no second INFO.
        assertThat(svc.parse(h)).isSameAs(marker);
        assertThat(refusals(svc)).hasSize(1);
        // A released file is parsed again and not kept.
        ParsedUnit againA = svc.parse(a);
        assertThat(againA).isNotSameAs(firstA);
        assertThat(svc.parse(a)).as("admission stays closed after a release").isNotSameAs(againA);

        assertThat(svc.backendParseInvocations()).isEqualTo(5);
        assertThat(cache(state).receipt()).isEqualTo("java-parse parse-cache receipt: requests=7 hits=0"
                + " backendParses=5 refusalAnswers=2 admittedUnits=2 admittedSourceBytes="
                + (Files.size(a) + Files.size(b)) + " notAdmitted=3 failures=0 budgetSourceBytes=89478485"
                + " entryCap=0 occupiedHeapBytes=0 pressureReleases=1 releasedUnits=2");
    }

    @Test
    void aCountRisingAfterTheLastBackendParseReleasesAtTheNextHit(@TempDir Path dir) throws IOException {
        // SC-007's first run (2026-11-22): the one full GC came after every file had been parsed, so
        // every later request was a hit and a release checked only at a backend parse never fired.
        Path a = small(dir, "A");
        Path b = small(dir, "B");
        Probe probe = new Probe(HEAP, 0, 0);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        ParsedUnit firstA = svc.parse(a);
        svc.parse(b);
        assertThat(svc.parse(a)).as("a hit before the collection").isSameAs(firstA);

        probe.fullCollections = 1;
        ParsedUnit againA = svc.parse(a);

        assertThat(againA).as("the hit became a backend parse").isNotSameAs(firstA);
        assertThat(againA.compilationUnit().orElseThrow().toString())
                .isEqualTo(firstA.compilationUnit().orElseThrow().toString());
        assertThat(cache(state)).isEmpty();
        assertThat(svc.backendParseInvocations()).isEqualTo(3);
        assertThat(cache(state).receipt()).isEqualTo("java-parse parse-cache receipt: requests=4 hits=1"
                + " backendParses=3 refusalAnswers=0 admittedUnits=2 admittedSourceBytes="
                + (Files.size(a) + Files.size(b)) + " notAdmitted=1 failures=0 budgetSourceBytes=89478485"
                + " entryCap=0 occupiedHeapBytes=0 pressureReleases=1 releasedUnits=2");
    }

    @Test
    void aRefusalAnswerAfterTheCountRisesAlsoReleasesAndTheMarkerStillAnswers(@TempDir Path dir)
            throws IOException {
        Path a = small(dir, "A");
        Path h = write(dir, "H", "package p; class H {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        Probe probe = new Probe(HEAP, 0, 0);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        svc.parse(a);
        ParsedUnit marker = svc.parse(h);

        probe.fullCollections = 1;

        assertThat(svc.parse(h)).isSameAs(marker);
        assertThat(cache(state).pressureReleases()).isEqualTo(1);
        assertThat(cache(state).releasedUnits()).isEqualTo(1);
        assertThat(cache(state)).containsOnlyKeys(key(h));
        assertThat(svc.backendParseInvocations()).isEqualTo(1);
        assertThat(refusals(svc)).hasSize(1);
    }

    @Test
    void aLaterCollectionReleasesNothingMoreAndNoCumulativeCounterMovesBack(@TempDir Path dir) throws IOException {
        Path a = small(dir, "A");
        Path b = small(dir, "B");
        Path c = small(dir, "C");
        Probe probe = new Probe(HEAP, 0, 0);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        svc.parse(a);
        svc.parse(b);
        probe.fullCollections = 1;
        svc.parse(c);
        long admittedBytes = Files.size(a) + Files.size(b);

        probe.fullCollections = 2;
        svc.parse(a);
        probe.fullCollections = 9;
        svc.parse(b);

        assertThat(cache(state).pressureReleases()).isEqualTo(1);
        assertThat(cache(state).releasedUnits()).isEqualTo(2);
        assertThat(cache(state).admittedUnits()).isEqualTo(2);
        assertThat(cache(state).admittedSourceBytes()).isEqualTo(admittedBytes);
        assertThat(cache(state).notAdmitted()).isEqualTo(3);
        assertThat(cache(state)).isEmpty();
    }

    @Test
    void withoutAFullCollectionSignalNothingIsEverReleased(@TempDir Path dir) throws IOException {
        // A collector with no full-collection bean reports -1 at cache creation. The valve stays
        // inactive even if a later reading changes.
        Path a = small(dir, "A");
        Path b = small(dir, "B");
        Probe probe = new Probe(HEAP, 0, -1);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        ParsedUnit firstA = svc.parse(a);

        probe.fullCollections = 100;
        svc.parse(b);

        assertThat(svc.parse(a)).isSameAs(firstA);
        assertThat(cache(state)).containsOnlyKeys(key(a), key(b));
        assertThat(cache(state).pressureReleases()).isZero();
        assertThat(info(svc).details()).containsEntry("pressureRelease", "unavailable");
    }

    @Test
    void anActiveValveIsNamedInTheInfoRecordAndAnUnchangedCountReleasesNothing(@TempDir Path dir) throws IOException {
        Path a = small(dir, "A");
        Path b = small(dir, "B");
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, new Probe(HEAP, 0, 3));

        ParsedUnit firstA = svc.parse(a);
        svc.parse(b);

        assertThat(svc.parse(a)).isSameAs(firstA);
        assertThat(cache(state).pressureReleases()).isZero();
        assertThat(info(svc).details()).containsEntry("pressureRelease", "full-gc");
        assertThat(info(svc).message()).contains("; a full garbage collection releases the cache; ");
    }

    @Test
    void aFileReParsedAfterAReleaseHasTheSameCommentModeAndTree(@TempDir Path dir) throws IOException {
        // Output cannot depend on when the valve fired: a removed unit's replacement is parsed in the
        // same comment-attribution mode and prints the same tree.
        Path small = small(dir, "Small");
        String head = "package p;\n/** The type's javadoc. */\nclass Large { int f; }\n//";
        Path large = write(dir, "Large", head + "x".repeat((int) ParseService.UNCACHE_MIN_BYTES));
        Path trigger = small(dir, "Trigger");
        Probe probe = new Probe(HEAP, 0, 0);
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, probe);
        CompilationUnit smallBefore = svc.parse(small).compilationUnit().orElseThrow();
        CompilationUnit largeBefore = svc.parse(large).compilationUnit().orElseThrow();

        probe.fullCollections = 1;
        svc.parse(trigger);
        CompilationUnit smallAfter = svc.parse(small).compilationUnit().orElseThrow();
        CompilationUnit largeAfter = svc.parse(large).compilationUnit().orElseThrow();

        assertThat(cache(state).releasedUnits()).isEqualTo(2);
        assertThat(smallAfter).isNotSameAs(smallBefore);
        assertThat(smallAfter.toString()).isEqualTo(smallBefore.toString());
        assertThat(smallAfter.getAllContainedComments()).hasSize(1).isEqualTo(smallBefore.getAllContainedComments());
        assertThat(largeAfter).isNotSameAs(largeBefore);
        assertThat(largeAfter.toString()).isEqualTo(largeBefore.toString());
        assertThat(largeAfter.getAllContainedComments()).as("still comment-less").isEmpty();
        assertThat(largeBefore.getAllContainedComments()).isEmpty();
    }

    private static String key(Path file) {
        return file.toAbsolutePath().normalize() + "@JAVA_17";
    }
}
