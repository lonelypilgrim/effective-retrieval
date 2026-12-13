package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.CompilationUnit;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484 (was {@code LruParseCacheTest}): first-fit admission without eviction. A unit is kept
 * while its source bytes fit the remaining budget and the optional entry cap is not reached; a unit
 * that does not fit is returned to its caller and re-parsed from disk on the next request (the 241
 * contract's "reparse permitted" still holds for those). Nothing resident is ever evicted or cleared
 * before the run-state release.
 *
 * <p>Budgets are made exact by injecting the heap: with {@code parseCacheHeapShare: 0.5} and a heap
 * of {@code budget × the run's retained ratio × 2}, the derived budget is {@code budget}.
 */
class AdmissionParseCacheTest {

    private static final String CACHE_SLOT = "java-parse.parse-cache";

    private static ProjectProfile profile(int maxEntries) {
        return profile(maxEntries, null);
    }

    private static ProjectProfile profile(int maxEntries, Double heapShare) {
        Map<String, Object> block = new HashMap<>();
        block.put("parseCacheMaxEntries", maxEntries);
        if (heapShare != null) {
            block.put("parseCacheHeapShare", heapShare);
        }
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, block), List.of(), Map.of(), "gen-1");
    }

    /** A service whose byte budget is exactly {@code budget} source bytes. */
    private static ParseService withBudget(ParseRunState state, int maxEntries, long budget) {
        long heap = budget * ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode()) * 2;
        ParseService service = ParseService.forRun(state, profile(maxEntries, 0.5), Optional.of(17), 25,
                "gen-1", Math.max(1, heap));
        assertThat(cache(state).budgetSourceBytes()).as("injected budget").isEqualTo(budget);
        return service;
    }

    private static AdmissionParsedUnitCache cache(ParseRunState state) {
        return state.get(CACHE_SLOT);
    }

    /** A parseable file of exactly {@code bytes} bytes (ASCII, so chars = bytes). */
    private static Path fileOfSize(Path dir, String type, int bytes) throws IOException {
        String head = "package p; class " + type + " {}\n//";
        Path file = dir.resolve(type + ".java");
        Files.writeString(file, head + "x".repeat(bytes - head.length()), StandardCharsets.US_ASCII);
        assertThat(Files.size(file)).isEqualTo(bytes);
        return file;
    }

    private static String key(Path file) {
        return file.toAbsolutePath().normalize() + "@JAVA_17";
    }

    @Test
    void aCapOfTwoStopsAdmittingButNeverEvicts(@TempDir Path dir) throws IOException {
        // Pre-484 this was the eviction test: A was evicted by C and re-parsed. Now A and B stay and
        // C is the one returned without being kept; C's re-parse still yields an equivalent AST.
        Path a = dir.resolve("A.java");
        Path b = dir.resolve("B.java");
        Path c = dir.resolve("C.java");
        Files.writeString(a, "package p; class A { void m() {} }");
        Files.writeString(b, "package p; class B {}");
        Files.writeString(c, "package p; class C { void n() {} }");
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, profile(2), Optional.of(17), 25, "gen-1");

        ParsedUnit firstA = service.parse(a);
        service.parse(b);
        ParsedUnit firstC = service.parse(c);
        ParsedUnit secondA = service.parse(a);
        ParsedUnit secondC = service.parse(c);

        assertThat(secondA).as("A was admitted first and is never evicted").isSameAs(firstA);
        assertThat(secondC).as("C did not fit the cap, so it is re-parsed").isNotSameAs(firstC);
        assertThat(secondC.success()).isTrue();
        assertThat(secondC.compilationUnit().orElseThrow().getType(0).getNameAsString()).isEqualTo("C");
        assertThat(secondC.compilationUnit().orElseThrow().getType(0).getMethods().get(0).getRange())
                .isPresent();
        assertThat(service.backendParseInvocations()).isEqualTo(4);
        assertThat(cache(state)).containsOnlyKeys(key(a), key(b));
        assertThat(cache(state).admittedUnits()).isEqualTo(2);
        assertThat(cache(state).notAdmitted()).isEqualTo(2);
    }

    @Test
    void residentHitIsStillTheSameInstance(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Stay.java");
        Files.writeString(file, "package p; class Stay {}");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(2),
                Optional.of(17), 25, "gen-1");

        ParsedUnit first = service.parse(file);
        ParsedUnit second = service.parse(file);

        assertThat(second).isSameAs(first);
        assertThat(service.backendParseInvocations()).isEqualTo(1);
    }

    @Test
    void zeroMeansNoEntryCapButTheBudgetStillApplies(@TempDir Path dir) throws IOException {
        // Pre-484, 0 meant an unbounded LRU. It now means "no entry cap"; the byte budget still
        // bounds the cache. Five 100-byte files against a 300-byte budget: the first three stay.
        ParseRunState state = ParseRunState.create();
        ParseService service = withBudget(state, 0, 300);
        Path[] files = new Path[5];
        ParsedUnit[] first = new ParsedUnit[5];
        for (int i = 0; i < 5; i++) {
            files[i] = fileOfSize(dir, "T" + i, 100);
            first[i] = service.parse(files[i]);
        }

        assertThat(service.parse(files[0])).isSameAs(first[0]);
        assertThat(service.parse(files[2])).isSameAs(first[2]);
        assertThat(service.parse(files[3])).isNotSameAs(first[3]);
        assertThat(service.backendParseInvocations()).isEqualTo(6);
        assertThat(cache(state).entryCap()).isZero();
        assertThat(cache(state).admittedUnits()).isEqualTo(3);
        assertThat(cache(state).admittedSourceBytes()).isEqualTo(300);
    }

    @Test
    void aSpentBudgetStillAdmitsALaterFileThatFits(@TempDir Path dir) throws IOException {
        // First-fit, not first-refusal: 6000 is admitted, 5000 does not fit the remaining 4000, and
        // 3000 still does. Stopping at the first miss would leave 4000 bytes of budget unused.
        ParseRunState state = ParseRunState.create();
        ParseService service = withBudget(state, 0, 10_000);
        Path six = fileOfSize(dir, "Six", 6000);
        Path five = fileOfSize(dir, "Five", 5000);
        Path three = fileOfSize(dir, "Three", 3000);

        service.parse(six);
        service.parse(five);
        service.parse(three);

        AdmissionParsedUnitCache cache = cache(state);
        assertThat(cache).containsOnlyKeys(key(six), key(three));
        assertThat(cache.admittedUnits()).isEqualTo(2);
        assertThat(cache.admittedSourceBytes()).isEqualTo(9000);
        assertThat(cache.notAdmitted()).isEqualTo(1);
    }

    @Test
    void aReachedEntryCapRefusesAdmissionEvenWithBudgetLeft(@TempDir Path dir) throws IOException {
        ParseRunState state = ParseRunState.create();
        ParseService service = withBudget(state, 1, 10_000);
        Path one = fileOfSize(dir, "One", 100);
        Path two = fileOfSize(dir, "Two", 100);

        ParsedUnit firstOne = service.parse(one);
        service.parse(two);

        assertThat(service.parse(one)).isSameAs(firstOne);
        assertThat(cache(state)).containsOnlyKeys(key(one));
        assertThat(cache(state).admittedSourceBytes()).isEqualTo(100);
        assertThat(cache(state).notAdmitted()).isEqualTo(1);
    }

    @Test
    void aRefusalMarkerIsKeptEvenWithAZeroBudget(@TempDir Path dir) throws IOException {
        // Markers count toward neither limit (FR-001): with nothing admissible, the refusal is still
        // remembered, so the second request costs no read and no second FILE_TOO_LARGE.
        Path huge = dir.resolve("Huge.java");
        Files.writeString(huge, "package p; class Huge {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        ParseRunState state = ParseRunState.create();
        ParseService service = withBudget(state, 0, 0);

        ParsedUnit first = service.parse(huge);
        ParsedUnit again = service.parse(huge);

        assertThat(first.skippedTooLarge()).isTrue();
        assertThat(again).isSameAs(first);
        assertThat(cache(state)).containsOnlyKeys(key(huge));
        assertThat(cache(state).admittedUnits()).isZero();
        assertThat(cache(state).admittedSourceBytes()).isZero();
        assertThat(service.backendParseInvocations()).isZero();
    }

    @Test
    void emitsParseCacheConfigurationDiagnostic() {
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(8),
                Optional.of(17), 25, "gen-1");
        assertThat(service.diagnostics())
                .filteredOn(d -> JavaParseDiagnosticCodes.PARSE_CACHE.equals(d.code()))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.details()).containsEntry("parseCacheMaxEntries", 8)
                            .containsEntry("policy", "first-fit-admission")
                            .doesNotContainKey("unbounded");
                    assertThat(d.message()).endsWith("; entry cap 8 units.");
                });
    }

    @Test
    void aLargeFileIsAdmittedAndLeavesResidentUnitsInPlace(@TempDir Path dir) throws IOException {
        // Pre-484 a file at or above the uncache threshold wiped the cache and was never kept. The
        // wipe is gone: the large unit is admitted beside the small one.
        Path small = dir.resolve("Small.java");
        Path large = dir.resolve("Large.java");
        Files.writeString(small, "package p; class Small {}");
        Files.writeString(large, "package p; class Large {}\n//" + "x".repeat((int) ParseService.UNCACHE_MIN_BYTES));
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, profile(8), Optional.of(17), 25, "gen-1");

        ParsedUnit firstSmall = service.parse(small);
        ParsedUnit firstLarge = service.parse(large);

        assertThat(firstLarge.success()).isTrue();
        assertThat(firstLarge.compilationUnit().orElseThrow().getType(0).getRange()).isPresent();
        assertThat(cache(state)).containsOnlyKeys(key(small), key(large));
        assertThat(service.parse(large)).isSameAs(firstLarge);
        assertThat(service.parse(small)).isSameAs(firstSmall);
        assertThat(service.backendParseInvocations()).isEqualTo(2);
    }

    @Test
    void aLargeUnitIsServedCommentLessOnEveryRequest(@TempDir Path dir) throws IOException {
        // FR-003/FR-004: admission does not change what a large file's unit contains. It is parsed
        // without comment attribution (347 FR-014), and the resident instance a later plugin gets is
        // that same comment-less unit, not a re-parse with comments.
        Path large = dir.resolve("Doc.java");
        String head = "package p;\n/** The type's javadoc. */\nclass Doc {}\n//";
        Files.writeString(large, head + "x".repeat((int) ParseService.UNCACHE_MIN_BYTES));
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(0),
                Optional.of(17), 25, "gen-1");

        ParsedUnit first = service.parse(large);
        ParsedUnit second = service.parse(large);

        CompilationUnit cu = first.compilationUnit().orElseThrow();
        assertThat(cu.getAllContainedComments()).isEmpty();
        assertThat(cu.getType(0).getJavadocComment()).isEmpty();
        assertThat(second).isSameAs(first);
        assertThat(second.compilationUnit().orElseThrow().getAllContainedComments()).isEmpty();
        assertThat(service.backendParseInvocations()).isEqualTo(1);
    }

    @Test
    void oversizedFileIsSkippedWithoutBackendParse(@TempDir Path dir) throws IOException {
        Path huge = dir.resolve("Huge.java");
        Files.writeString(huge, "package p; class Huge {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(8),
                Optional.of(17), 25, "gen-1");

        ParsedUnit unit = service.parse(huge);
        ParsedUnit again = service.parse(huge);

        assertThat(unit.success()).isFalse();
        assertThat(unit.skippedTooLarge()).isTrue();
        assertThat(again).isSameAs(unit);
        assertThat(service.backendParseInvocations()).isZero();
        assertThat(service.diagnostics())
                .filteredOn(d -> JavaParseDiagnosticCodes.FILE_TOO_LARGE.equals(d.code()))
                .hasSize(1)
                .first()
                .satisfies(d -> assertThat(d.details()).containsEntry("capBytes", ParseService.PARSE_SKIP_MIN_BYTES));
    }
}
