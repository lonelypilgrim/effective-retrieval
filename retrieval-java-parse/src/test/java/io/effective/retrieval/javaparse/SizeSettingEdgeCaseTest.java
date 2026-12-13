package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 — the value shapes the size settings and the byte scan accept or reject, and the
 * degenerate needle inputs.
 *
 * <p>Separate from {@code JavaParseSettingsTest} (which pins the documented contract) and
 * {@code ParseSizeBandTest} (which pins behaviour at the thresholds): this covers the input space a
 * profile can actually contain — YAML gives numbers as {@code Integer}, {@code Long} or {@code
 * String} depending on how they are written — and the caller mistakes the scan has to survive.
 */
class SizeSettingEdgeCaseTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profile(Map<String, Object> block) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, block), List.of(), Map.of(), "gen");
    }

    private JavaParseSettings settings(Map<String, Object> block) {
        return JavaParseSettings.from(profile(block), diagnostics::add);
    }

    @Test
    void aByteCountWrittenAsAStringIsAccepted() {
        Map<String, Object> block = new HashMap<>();
        block.put("parseUncacheMinBytes", "32768");
        block.put("parseMaxFileBytes", "262144");
        JavaParseSettings parsed = settings(block);
        assertThat(parsed.parseUncacheMinBytes()).isEqualTo(32_768L);
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(262_144L);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aByteCountWrittenAsAStringWithSurroundingSpaceIsAccepted() {
        JavaParseSettings parsed = settings(Map.of("parseMaxFileBytes", "  262144  "));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(262_144L);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aFractionalByteCountIsMalformedRatherThanTruncated() {
        // A silently truncated 131071.9 would give an operator a cap they did not write.
        JavaParseSettings parsed = settings(Map.of("parseMaxFileBytes", 131_071.9));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
    }

    @Test
    void aBlankStringIsMalformed() {
        JavaParseSettings parsed = settings(Map.of("parseUncacheMinBytes", "   "));
        assertThat(parsed.parseUncacheMinBytes()).isEqualTo(65_536L);
        assertThat(diagnostics).hasSize(1);
    }

    @Test
    void aNonNumericTypeIsMalformed() {
        JavaParseSettings parsed = settings(Map.of("parseMaxFileBytes", List.of(1, 2, 3)));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseMaxFileBytes");
    }

    @Test
    void aVeryLargeCapIsAcceptedRatherThanOverflowing() {
        // Larger than any int; the setting is a long precisely so an operator can disable the cap in
        // practice without using the 0 sentinel.
        JavaParseSettings parsed = settings(Map.of("parseMaxFileBytes", 10_000_000_000L));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(10_000_000_000L);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aNullNeedleEntryIsIgnoredRatherThanThrowing(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file, new String[] {null, "Service"})).isFalse();
    }

    @Test
    void aNeedleSetOfOnlyBlanksMatchesEverything(@TempDir Path dir) throws IOException {
        // Degenerate input: nothing to look for means the caller cannot rule the file out.
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file, new String[] {null, ""})).isTrue();
    }

    @Test
    void aNullNeedleArrayMatchesEverything(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file, (String[]) null)).isTrue();
    }

    @Test
    void anEmptyFileMatchesNothing(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Empty.java");
        Files.writeString(file, "");
        SourceNeedles.Scan scan = SourceNeedles.scan(file, 0, "Service");
        assertThat(scan.mayMatch()).isFalse();
        assertThat(scan.bytesRead()).isZero();
    }

    @Test
    void aNeedleLongerThanTheFileIsNotFound(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Tiny.java");
        Files.writeString(file, "ab");
        assertThat(SourceNeedles.containsAny(file, "a-very-long-needle")).isFalse();
    }

    @Test
    void anUnreadableFileDuringTheSizeCheckFallsThrough(@TempDir Path dir) {
        SourceNeedles.Scan scan = SourceNeedles.scan(dir.resolve("missing.java"), 131_072, "Service");
        assertThat(scan.mayMatch())
                .as("an IO problem must not be reported as 'cannot match', which would drop the file")
                .isTrue();
        assertThat(scan.skippedForSize()).isFalse();
    }

    @Test
    void aCacheBoundWrittenAsAStringIsAccepted() {
        // YAML gives a quoted number as a String; the int and long readers must agree on that.
        JavaParseSettings parsed = settings(Map.of("parseCacheMaxEntries", "256"));
        assertThat(parsed.parseCacheMaxEntries()).isEqualTo(256);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aNegativeCacheBoundWrittenAsAStringIsMalformed() {
        JavaParseSettings parsed = settings(Map.of("parseCacheMaxEntries", "-4"));
        assertThat(parsed.parseCacheMaxEntries())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
        assertThat(diagnostics).hasSize(1);
    }

    @Test
    void aNonNumericCacheBoundStringIsMalformed() {
        JavaParseSettings parsed = settings(Map.of("parseCacheMaxEntries", "many"));
        assertThat(parsed.parseCacheMaxEntries())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("value", "'many'");
    }

    @Test
    void aNullValueForASizeKeyIsMalformedAndNamedAsSuch() {
        // A YAML key written with no value arrives as null. Asserting only the default would pass
        // whether or not the WARN exists, so the WARN itself is the assertion: an operator who typed
        // the line and got it wrong must be told, while an ABSENT key stays silent.
        Map<String, Object> block = new HashMap<>();
        block.put("parseMaxFileBytes", null);
        JavaParseSettings parsed = settings(block);

        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseMaxFileBytes");
        assertThat(diagnostics.get(0).details()).containsEntry("value", "null");
    }

    @Test
    void aNullValueForTheCACHEKeyIsMalformedToo() {
        // Same rule, the OTHER parser. `parseCacheMaxEntries` goes through parseNonNegativeInt and
        // `parseMaxFileBytes` through parseNonNegativeLong, and only the Long one implemented the
        // present-but-null rule — so the identical operator mistake, on two keys of the same block,
        // warned for one and was swallowed for the other. Asserting it here for both is what stops
        // that divergence reopening.
        Map<String, Object> block = new HashMap<>();
        block.put("parseCacheMaxEntries", null);
        JavaParseSettings parsed = settings(block);

        assertThat(parsed.parseCacheMaxEntries()).as("the default, no entry cap").isZero();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details())
                .containsEntry("key", "java-parse.parseCacheMaxEntries")
                .containsEntry("value", "null");
        assertThat(diagnostics.get(0).message()).contains("expected a non-negative integer (0 = no entry cap)");
    }

    @Test
    void anAbsentSizeKeyStaysSilent() {
        // The other half of the rule above: absence is not a mistake.
        JavaParseSettings parsed = settings(Map.of("parseCacheMaxEntries", 8));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void theNoEntryCapDiagnosticDoesNotSayZeroOrUnbounded() {
        // Pre-484 the sentence said "UNBOUNDED" for 0, so an operator would not read "an LRU of 0" as
        // "nothing is cached". 0 now means no ENTRY cap while the byte budget still applies, so the
        // sentence must say exactly that: neither "unbounded" (false now) nor a cap of 0.
        List<io.effective.retrieval.core.api.model.Diagnostic> run = new java.util.ArrayList<>();
        io.effective.retrieval.javaparse.ParseService.forRun(
                io.effective.retrieval.core.api.plugin.ParseRunState.create(),
                profile(Map.of("parseCacheMaxEntries", 0)), java.util.Optional.of(17), 25, "gen")
                .diagnostics().forEach(run::add);

        assertThat(run)
                .filteredOn(d -> JavaParseDiagnosticCodes.PARSE_CACHE.equals(d.code()))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.message()).endsWith("; no entry cap.")
                            .doesNotContainIgnoringCase("unbounded").doesNotContain("entry cap 0");
                    assertThat(d.details()).containsEntry("parseCacheMaxEntries", 0)
                            .doesNotContainKey("unbounded");
                });
    }

    @Test
    void aHeapShareWrittenAsAStringIsAccepted() {
        JavaParseSettings parsed = settings(Map.of("parseCacheHeapShare", "0.5"));
        assertThat(parsed.parseCacheHeapShare()).isEqualTo(0.5);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aNonNumericBlankOrNullHeapShareWarnsAndDefaults() {
        Map<String, Object> nullValue = new HashMap<>();
        nullValue.put("parseCacheHeapShare", null);
        List<Map<String, Object>> blocks = List.of(Map.of("parseCacheHeapShare", "half"),
                Map.of("parseCacheHeapShare", "  "), nullValue);
        List<String> observed = List.of("'half'", "'  '", "null");
        for (int i = 0; i < blocks.size(); i++) {
            diagnostics.clear();
            String shown = observed.get(i);
            JavaParseSettings parsed = settings(blocks.get(i));
            assertThat(parsed.parseCacheHeapShare())
                    .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
            assertThat(diagnostics).as(shown).singleElement().satisfies(d ->
                    assertThat(d.details()).containsEntry("key", "java-parse.parseCacheHeapShare")
                            .containsEntry("value", shown));
        }
    }

    @Test
    void aMapValueForASizeKeyIsDescribedByItsShape() {
        JavaParseSettings parsed = settings(Map.of("parseMaxFileBytes", Map.of("bytes", 1)));
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details())
                .as("the diagnostic names the SHAPE that was found, so an operator can see they "
                        + "wrote a mapping where a number belongs")
                .containsEntry("value", "Map");
    }

    @Test
    void aNullDiagnosticSinkIsTolerated() {
        // Callers outside the indexing run (tools, tests) pass no sink; settings parsing must not
        // require one to read a value.
        // Both size keys move together: a cap below the default uncache threshold is an inverted
        // pair and correctly reverts both (FR-012a). Setting only the cap here would test the
        // inversion rule, not the null sink.
        assertThat(JavaParseSettings.from(
                        profile(Map.of("parseUncacheMinBytes", 2048, "parseMaxFileBytes", 4096)), null)
                .parseMaxFileBytes())
                .isEqualTo(4096L);
    }

    @Test
    void anAbsentBlockIsAllDefaults() {
        JavaParseSettings parsed = JavaParseSettings.from(
                new ProjectProfile("t", Path.of("."), List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "gen"),
                diagnostics::add);
        assertThat(parsed.parseCacheMaxEntries())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
        assertThat(parsed.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aNegativeCacheBoundIsClampedRatherThanBreakingTheCache() {
        AdmissionParsedUnitCache cache = new AdmissionParsedUnitCache(-1, -5);
        assertThat(cache.entryCap())
                .as("a negative cap is meaningless; it clamps to the no-cap sentinel rather than "
                        + "producing a cache that refuses every unit")
                .isZero();
        assertThat(cache.budgetSourceBytes()).as("a negative budget clamps to 0").isZero();
    }
}
