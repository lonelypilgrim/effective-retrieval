package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher;
import io.effective.retrieval.javaparse.enrich.BytecodeContractFixtures;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (T041, contracts/diagnostics.md): the diagnostic-contract golden for the {@code
 * java-parse}-produced codes. Each code is driven on a TARGETED fixture and asserted with exact
 * {@code code}, {@code severity}, {@code producer}, and the contract's key {@code details} — and the
 * details payloads are GENUINELY DISTINCT per code (TQ-001), not renamed copies. The two {@code
 * java-source}-produced codes ({@code java.recall.typed-miss}, {@code
 * java.parse.symbol-solver.runtime-jdk-only}) are asserted in the java-source module where their
 * producers live.
 */
class DiagnosticsContractTest {

    private ProjectProfile profile(Map<String, Object> pluginSettings, Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen-1");
    }

    private Diagnostic single(List<Diagnostic> diagnostics, String code) {
        List<Diagnostic> matching = diagnostics.stream().filter(d -> code.equals(d.code())).toList();
        assertThat(matching).as("exactly one %s", code).hasSize(1);
        return matching.get(0);
    }

    // --- language-level + host-fallback (resolver) -----------------------------------------

    @Test
    void languageLevelInfoCarriesLevelAndSource() {
        List<Diagnostic> out = new JavaLanguageLevelResolver()
                .resolve("21", Optional.empty(), 21, "gen-1").diagnostics();
        Diagnostic d = single(out, JavaParseDiagnosticCodes.LANGUAGE_LEVEL);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(d.details()).containsEntry("level", "21").containsEntry("source", "PROFILE");
    }

    @Test
    void hostFallbackWarnCarriesLevelAndMayOveraccept() {
        // No profile, no Maven signal ⇒ RUNTIME_JDK fallback honesty WARN.
        List<Diagnostic> out = new JavaLanguageLevelResolver()
                .resolve(null, Optional.empty(), 21, "gen-1").diagnostics();
        Diagnostic d = single(out, JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("level", "21").containsEntry("note", "may-overaccept");
    }

    // --- unsupported_backend (ParseService) ------------------------------------------------

    @Test
    void unsupportedBackendWarnNamesJavaparser(@TempDir Path dir) {
        ParseService svc = ParseService.forRun(ParseRunState.create(),
                profile(Map.of("java-parse", Map.of("backend", "openrewrite")), dir),
                Optional.of(17), 17, "gen-1");
        Diagnostic d = single(svc.diagnostics(), JavaParseDiagnosticCodes.UNSUPPORTED_BACKEND);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("requested", "openrewrite")
                .containsEntry("supported", "javaparser");
    }

    @Test
    void parseCacheInfoCarriesConfigurationOnly(@TempDir Path dir) {
        // Feature 484 (contracts/parse-cache-info.md). Share 0.5 is set explicitly and the heap is
        // injected, so the record is pinned independently of the provisional default share and of
        // the test JVM's -Xmx. The budget is recomputed here in integer arithmetic.
        long heap = 4_294_967_296L;
        // Feature 486: the test JVM compacts, so the record carries the compacted ratio and clause.
        assertThat(AstCompaction.forProcess().mode()).isEqualTo(AstCompaction.Mode.NODES);
        int ratio = ParseService.RETAINED_BYTES_PER_SOURCE_BYTE_COMPACTED;
        long ceiling = heap / 2 / ratio;
        String prefix = "Java parse cache admits parsed units first-fit without eviction until at most "
                + ceiling + " source bytes are resident (0.5 of 4294967296 max heap bytes ÷ " + ratio
                + " retained bytes per source byte), less the share of heap already occupied when the run"
                + " starts, and nothing when more than half of it is occupied; parsed trees share empty node lists; ";
        String noSignal = "no full-collection signal under this collector";
        String fullGc = "a full garbage collection releases the cache";
        String hint = "Raise java-parse.parseCacheHeapShare (at most 0.9) to admit more units, or set "
                + "java-parse.parseCacheMaxEntries to cap them (1 keeps a single unit).";

        Diagnostic uncapped = parseCacheInfo(dir, 0, heap);
        Diagnostic capped = parseCacheInfo(dir, 3, heap);
        // R12: a probe with a full-collection count, and one occupying 3 GiB, which the record ignores.
        Diagnostic valved = parseCacheInfo(dir, 0, new FixedProbe(heap, 3L << 30, 0));

        assertThat(uncapped.message()).isEqualTo(prefix + noSignal + "; no entry cap.");
        assertThat(capped.message()).isEqualTo(prefix + noSignal + "; entry cap 3 units.");
        assertThat(valved.message()).isEqualTo(prefix + fullGc + "; no entry cap.");
        assertThat(uncapped.details()).containsEntry("pressureRelease", "unavailable");
        assertThat(valved.details()).containsEntry("pressureRelease", "full-gc");
        for (Diagnostic d : List.of(uncapped, capped, valved)) {
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
            assertThat(d.recommendedAction()).isEqualTo(hint);
            assertThat(d.details().keySet()).containsExactlyInAnyOrder("policy", "budgetCeilingSourceBytes",
                    "maxHeapBytes", "heapShare", "retainedBytesPerSourceByte", "parseCacheMaxEntries",
                    "pressureRelease", "astCompaction");
            assertThat(d.details()).containsEntry("policy", "first-fit-admission")
                    .containsEntry("budgetCeilingSourceBytes", ceiling)
                    .containsEntry("maxHeapBytes", heap)
                    .containsEntry("heapShare", 0.5)
                    .containsEntry("retainedBytesPerSourceByte", ratio)
                    .containsEntry("astCompaction", "nodes");
            // Configuration only: the pre-484 key and every receipt counter stay out (FR-009).
            assertThat(d.details()).doesNotContainKeys("unbounded", "requests", "hits", "backendParses",
                    "refusalAnswers", "admittedUnits", "admittedSourceBytes", "notAdmitted", "failures",
                    "entryCap", "budgetSourceBytes", "occupiedHeapBytes", "pressureReleases", "releasedUnits");
        }
        assertThat(uncapped.details()).containsEntry("parseCacheMaxEntries", 0);
        assertThat(capped.details()).containsEntry("parseCacheMaxEntries", 3);

        Diagnostic defaults = single(ParseService.forRun(ParseRunState.create(), profile(Map.of(), dir),
                Optional.of(17), 17, "gen-1").diagnostics(), JavaParseDiagnosticCodes.PARSE_CACHE);
        assertThat(defaults.details())
                .as("the default is no entry cap (was 512 before feature 484)")
                .containsEntry("parseCacheMaxEntries", 0);
    }

    private Diagnostic parseCacheInfo(Path dir, int maxEntries, long heap) {
        return parseCacheInfo(dir, maxEntries, HeapProbe.fixed(heap));
    }

    private Diagnostic parseCacheInfo(Path dir, int maxEntries, HeapProbe probe) {
        ParseService svc = ParseService.forRun(ParseRunState.create(),
                profile(Map.of("java-parse", Map.of("parseCacheMaxEntries", maxEntries,
                        "parseCacheHeapShare", 0.5)), dir),
                Optional.of(17), 17, "gen-1", probe);
        return single(svc.diagnostics(), JavaParseDiagnosticCodes.PARSE_CACHE);
    }

    private record FixedProbe(long maxHeapBytes, long occupiedHeapBytes, long fullCollections)
            implements HeapProbe {
    }

    @Test
    void fileTooLargeInfoCarriesBytesAndCap(@TempDir Path dir) throws IOException {
        Path huge = dir.resolve("Huge.java");
        Files.writeString(huge, "package p; class Huge {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        ParseService svc = ParseService.forRun(ParseRunState.create(), profile(Map.of(), dir),
                Optional.of(17), 17, "gen-1");
        svc.parse(huge);
        Diagnostic d = single(svc.diagnostics(), JavaParseDiagnosticCodes.FILE_TOO_LARGE);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(d.details()).containsEntry("capBytes", ParseService.PARSE_SKIP_MIN_BYTES)
                .containsKey("bytes")
                .containsKey("path");
    }

    // --- malformed_settings (settings) -----------------------------------------------------

    @Test
    void malformedSettingsWarnCarriesKeyValueDefaulted() {
        List<Diagnostic> out = new ArrayList<>();
        JavaParseSettings.from(profile(Map.of("java-parse",
                Map.of("languageLevel", List.of("x"))), Path.of(".")), out::add);
        Diagnostic d = single(out, JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsKey("key").containsKey("value").containsKey("defaulted");
        assertThat(d.details()).containsEntry("key", "java-parse.languageLevel")
                .containsEntry("defaulted", "auto");
    }

    // --- asm.enabled / asm.skipped (enricher) ----------------------------------------------

    @Test
    void asmEnabledInfoCarriesRootsAndRootCount(@TempDir Path dir) throws IOException {
        BytecodeContractFixtures.compileChildExtendsBase(dir);
        List<Diagnostic> out = new ArrayList<>();
        AsmBytecodeEnricher.forRun(enricherContext(dir, out));
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details()).containsKey("roots").containsEntry("rootCount", 1);
    }

    @Test
    void asmSkippedInfoCarriesNoRootsReason(@TempDir Path dir) {
        List<Diagnostic> out = new ArrayList<>();
        AsmBytecodeEnricher.forRun(enricherContext(dir, out));
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details()).containsEntry("reason", "no-roots");
    }

    @Test
    void asmSkippedDisabledByProfileReason(@TempDir Path dir) throws IOException {
        BytecodeContractFixtures.compileChildExtendsBase(dir);
        List<Diagnostic> out = new ArrayList<>();
        JavaParseSettings off = JavaParseSettings.from(
                profile(Map.of("java-parse", Map.of("enrichers", Map.of("asm", "off"))), dir), d -> { });
        AsmBytecodeEnricher.forRun(enricherContext(dir, out), off);
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(d.details()).containsEntry("reason", "disabled-by-profile");
    }

    // --- asm.root-collision (enricher) -----------------------------------------------------

    @Test
    void asmRootCollisionInfoCarriesFqnChosenPrecedence(@TempDir Path dir) throws IOException {
        // Same FQN compiled into two roots ⇒ collision diagnostic.
        Path rootA = BytecodeContractFixtures.compileBaseInto(dir, "target/classes");
        Path rootB = BytecodeContractFixtures.compileBaseInto(dir, "build/classes");
        List<Diagnostic> out = new ArrayList<>();
        JavaParseSettings explicit = JavaParseSettings.from(profile(Map.of("java-parse",
                Map.of("bytecodeRoots", List.of(rootA.toString(), rootB.toString()))), dir), d -> { });
        AsmBytecodeEnricher.forRun(enricherContext(dir, out), explicit);
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_ROOT_COLLISION);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details()).containsEntry("fqn", "com.ex.Base")
                .containsKey("chosen").containsKey("precedence");
    }

    // --- asm.roots-capped (resolver via low cap) -------------------------------------------

    @Test
    void asmRootsCappedInfoCarriesCapAndSeen(@TempDir Path dir) throws IOException {
        List<Diagnostic> out = new ArrayList<>();
        io.effective.retrieval.javaparse.enrich.BytecodeRootResolver resolver =
                BytecodeContractFixtures.cappedResolver(1);
        List<Path> roots = List.of(Files.createDirectories(dir.resolve("a")),
                Files.createDirectories(dir.resolve("b")));
        resolver.resolve(dir, roots, List.of(), "gen-1", out::add);
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.details()).containsEntry("cap", 1).containsEntry("seen", 2);
    }

    // --- asm.stale (enricher) --------------------------------------------------------------

    @Test
    void asmStaleWarnCarriesFqnSourcePathBytecodePath(@TempDir Path dir) throws IOException {
        Path classes = BytecodeContractFixtures.compileStaleBase(dir);
        List<Diagnostic> out = new ArrayList<>();
        JavaParseSettings explicit = JavaParseSettings.from(profile(Map.of("java-parse",
                Map.of("bytecodeRoots", List.of(classes.toString()))), dir), d -> { });
        AsmBytecodeEnricher.forRun(enricherContext(dir, out), explicit);
        Diagnostic d = single(out, JavaParseDiagnosticCodes.ASM_STALE);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("fqn", "com.ex.Base")
                .containsKey("sourcePath").containsKey("bytecodePath");
    }

    private EnricherContext enricherContext(Path projectRoot, List<Diagnostic> sink) {
        return new EnricherContext(projectRoot, profile(Map.of(), projectRoot),
                ParseRunState.create(), sink::add);
    }
}
