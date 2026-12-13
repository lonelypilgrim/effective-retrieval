package io.effective.retrieval.javaparse;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 241 (T039/FR-012, contracts/java-parse-settings.md): {@link JavaParseSettings} parsing.
 * Each knob is parsed to its typed value; a malformed/wrong-typed value per key emits exactly one
 * {@code java.parse.malformed_settings} WARN naming the key + the defaulted fallback (never aborts);
 * an absent block leaves every setting at auto. Distinct case per knob (TQ-001), exact assertions
 * (TQ-003).
 */
class JavaParseSettingsTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen");
    }

    private ProjectProfile parseBlock(Map<String, Object> block) {
        return profile(Map.of(JavaParseSettings.KEY, block));
    }

    // --- absent / auto defaults -------------------------------------------------------------

    @Test
    void nullProfileIsAllAutoNoDiagnostic() {
        JavaParseSettings settings = JavaParseSettings.from(null, diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.backend()).isEqualTo("javaparser");
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(settings.symbolSolverOverride()).isEmpty();
        assertThat(settings.bytecodeRoots()).isEmpty();
        assertThat(settings.dependencyJars()).isEmpty();
        assertThat(settings.parseCacheMaxEntries())
                .as("feature 484: no entry cap by default (was 512)").isZero();
        assertThat(settings.parseCacheHeapShare()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void absentBlockIsAllAutoNoDiagnostic() {
        JavaParseSettings settings = JavaParseSettings.from(profile(Map.of()), diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(settings.symbolSolverOverride()).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void emptyBlockIsAllAutoNoDiagnostic() {
        JavaParseSettings settings = JavaParseSettings.from(parseBlock(Map.of()), diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.backend()).isEqualTo("javaparser");
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(diagnostics).isEmpty();
    }

    // --- languageLevel ----------------------------------------------------------------------

    @Test
    void explicitLanguageLevelParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("languageLevel", "JAVA_21")), diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("JAVA_21");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedLanguageLevelTypeIsAutoPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("languageLevel", List.of("JAVA_21"))), diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.get(0);
        assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(d.details()).containsEntry("key", "java-parse.languageLevel");
        assertThat(d.details()).containsEntry("defaulted", "auto");
    }

    // --- backend ----------------------------------------------------------------------------

    @Test
    void explicitBackendParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("backend", "javaparser")), diagnostics::add);
        assertThat(settings.backend()).isEqualTo("javaparser");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedBackendTypeIsDefaultPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("backend", 42)), diagnostics::add);
        assertThat(settings.backend()).isEqualTo("javaparser");
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.backend");
        assertThat(diagnostics.get(0).details()).containsEntry("defaulted", "javaparser");
    }

    // --- enrichers.asm ----------------------------------------------------------------------

    @Test
    void asmOnParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("asm", "on"))), diagnostics::add);
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.ON);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void asmOffParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("asm", "off"))), diagnostics::add);
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.OFF);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void asmAutoExplicitParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("asm", "auto"))), diagnostics::add);
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void unknownAsmValueIsAutoPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("asm", "maybe"))), diagnostics::add);
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.enrichers.asm");
        assertThat(diagnostics.get(0).details()).containsEntry("defaulted", "auto");
    }

    @Test
    void malformedEnrichersSubmapIsAutoPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", "not-a-map")), diagnostics::add);
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(settings.symbolSolverOverride()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.enrichers");
    }

    // --- enrichers.symbolSolver -------------------------------------------------------------

    @Test
    void symbolSolverOnParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("symbolSolver", "on"))), diagnostics::add);
        assertThat(settings.symbolSolverOverride()).contains(Boolean.TRUE);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void symbolSolverOffParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("symbolSolver", "off"))), diagnostics::add);
        assertThat(settings.symbolSolverOverride()).contains(Boolean.FALSE);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void unknownSymbolSolverValueIsAbsentOverridePlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("enrichers", Map.of("symbolSolver", "perhaps"))), diagnostics::add);
        assertThat(settings.symbolSolverOverride()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.enrichers.symbolSolver");
        assertThat(diagnostics.get(0).details()).containsEntry("defaulted", "off");
    }

    // --- bytecodeRoots / dependencyJars -----------------------------------------------------

    @Test
    void bytecodeRootsListParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("bytecodeRoots", List.of("target/classes", "build/classes"))),
                diagnostics::add);
        assertThat(settings.bytecodeRoots()).containsExactly("target/classes", "build/classes");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void dependencyJarsListParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("dependencyJars", List.of("libs/a.jar"))), diagnostics::add);
        assertThat(settings.dependencyJars()).containsExactly("libs/a.jar");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedBytecodeRootsTypeIsEmptyPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("bytecodeRoots", "target/classes")), diagnostics::add);
        assertThat(settings.bytecodeRoots()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.bytecodeRoots");
        assertThat(diagnostics.get(0).details()).containsEntry("defaulted", "[]");
    }

    @Test
    void nonStringDependencyJarElementIsEmptyPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("dependencyJars", List.of("a.jar", 7))), diagnostics::add);
        assertThat(settings.dependencyJars()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.dependencyJars");
    }

    @Test
    void wholeBlockNotAMapIsAllAutoPlusOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                profile(Map.of(JavaParseSettings.KEY, "not-a-map")), diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse");
    }

    // --- parseCacheMaxEntries ---------------------------------------------------------------

    @Test
    void explicitParseCacheMaxEntriesParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseCacheMaxEntries", 1024)), diagnostics::add);
        assertThat(settings.parseCacheMaxEntries()).isEqualTo(1024);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void zeroParseCacheMaxEntriesMeansNoEntryCap() {
        // Feature 484: 0 is "no entry cap"; the byte budget still bounds the cache. It no longer
        // means an unbounded cache, but it is still accepted silently.
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseCacheMaxEntries", 0)), diagnostics::add);
        assertThat(settings.parseCacheMaxEntries()).isEqualTo(0);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aMalformedCacheBoundNamesTheNoCapSentinelInItsMessage() {
        JavaParseSettings.from(parseBlock(Map.of("parseCacheMaxEntries", -3)), diagnostics::add);
        assertThat(diagnostics).singleElement().satisfies(d -> assertThat(d.message())
                .contains("expected a non-negative integer (0 = no entry cap) but observed Integer"));
    }

    // --- parseCacheHeapShare (feature 484, FR-010) ------------------------------------------

    @Test
    void aHeapShareInsideTheRangeIsAcceptedSilently() {
        for (double share : new double[] {0.25, 0.9}) {
            JavaParseSettings settings = JavaParseSettings.from(
                    parseBlock(Map.of("parseCacheHeapShare", share)), diagnostics::add);
            assertThat(settings.parseCacheHeapShare()).as("share %s", share).isEqualTo(share);
        }
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aHeapShareOutsideTheRangeWarnsAndDefaults() {
        // 0 is rejected rather than read as "cache nothing" (parseCacheMaxEntries: 1 already says
        // that; 347 FR-007a forbids a second sentinel). 0.91 is past the cap, -0.1 is meaningless.
        for (double share : new double[] {0, 0.91, -0.1}) {
            diagnostics.clear();
            JavaParseSettings settings = JavaParseSettings.from(
                    parseBlock(Map.of("parseCacheHeapShare", share)), diagnostics::add);
            assertThat(settings.parseCacheHeapShare()).as("share %s", share)
                    .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
            assertThat(diagnostics).as("share %s", share).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
                assertThat(d.details()).containsEntry("key", "java-parse.parseCacheHeapShare")
                        .containsEntry("defaulted",
                                Double.toString(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE));
                assertThat(d.message()).contains("expected a decimal greater than 0 and at most 0.9");
            });
        }
    }

    @Test
    void aNonFiniteHeapShareWarnsAndDefaults() {
        // Diff gate r1 (Opus): NaN fails every comparison and Infinity passes "> 0", so each needs
        // its own pin, written both as a number and as a string.
        for (Object share : new Object[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                "NaN", "Infinity", "-Infinity"}) {
            diagnostics.clear();
            JavaParseSettings settings = JavaParseSettings.from(
                    parseBlock(Map.of("parseCacheHeapShare", share)), diagnostics::add);
            assertThat(settings.parseCacheHeapShare()).as("share %s", share)
                    .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
            assertThat(diagnostics).as("share %s", share).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
                assertThat(d.details()).containsEntry("key", "java-parse.parseCacheHeapShare");
            });
        }
    }

    @Test
    void malformedParseCacheMaxEntriesDefaultsWithOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseCacheMaxEntries", -1)), diagnostics::add);
        assertThat(settings.parseCacheMaxEntries())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseCacheMaxEntries");
    }

    // --- parseUncacheMinBytes / parseMaxFileBytes (feature 347) -----------------------------
    //
    // These two carry the sentinel trap that makes the whole size-band feature safe or useless: a
    // bare `size >= threshold` implementation INVERTS both keys at 0 — uncache would cache nothing
    // and a disabled cap would refuse every file. The sentinel is therefore a documented contract
    // value with its own case here, not an implementation detail of ParseService.

    @Test
    void anEmptyBlockFallsBackToBothSizeBandDefaults() {
        // Feature 379 (US3): the subject here is the FALLBACK, not the number. Asserting the
        // relation -- the parsed value IS the declared default -- keeps this test about the
        // behaviour it names, so a deliberate change to the shipped default does not break it.
        // The shipped VALUE is pinned in exactly one place: theShippedParseCapDefaultIsDeliberate().
        JavaParseSettings settings = JavaParseSettings.from(parseBlock(Map.of()), diagnostics::add);
        assertThat(settings.parseUncacheMinBytes())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).isEmpty();
    }

    /**
     * Feature 379 (US3, SC-008): <b>the one deliberate value pin on the parse cap default.</b>
     *
     * <p>Ten assertions used to pin {@code 131072} as a literal while their subject was
     * fallback <i>behaviour</i>. That is the state-pin defect feature 378 measured at 74 sites
     * across nine modules: the next legitimate change to the default breaks ten tests that were
     * never about the number. Those ten now assert the <b>relation</b> — the parsed value is the
     * declared default — and the <b>value</b> is pinned here, once, on purpose.
     *
     * <p><b>If this test fails, that is the pin working.</b> Do not change the expectation to make
     * it pass. Change it only as part of a deliberate decision to ship a different default, and
     * record that decision first. The decision record for the current value, 524288, is feature
     * 379's pre-registered cap-ladder campaign, whose verdict was {@code RAISE-DEFAULT} at that rung:
     * {@code specs/379-parse-skip-cap-recall-recovery/measurements/verdict.json}. It superseded the
     * 131072 that feature 347 introduced.
     */
    @Test
    void theShippedParseCapDefaultIsDeliberate() {
        assertThat(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES)
                .as("The shipped java-parse.parseMaxFileBytes default is a DELIBERATE value, "
                        + "pinned in exactly one place. Changing it is a decision, not a fix: see "
                        + "specs/379-parse-skip-cap-recall-recovery/measurements/verdict.json and "
                        + "update this pin in the same change that moves the constant.")
                .isEqualTo(524_288L);
    }

    /**
     * Feature 379 (US3 AS3, RC-005): {@code FR-012a} as a <b>relation between the two constants</b>.
     *
     * <p>The uncache threshold must sit strictly below the parse cap or the band between them cannot
     * exist, and {@code JavaParseSettings} treats an inverted pair as malformed configuration and
     * restores both defaults. Asserting that as a comparison of two literals would break the next
     * time either default legitimately moves — which is exactly the defect this story exists to
     * remove — so it is asserted as the ordering it actually is, and holds at 128, 256 or 512 KiB.
     */
    @Test
    void theUncacheDefaultSitsStrictlyBelowTheCapDefaultWhateverTheyBecome() {
        assertThat(JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES)
                .as("FR-012a: with uncache at or above the cap there is no band, and the loader "
                        + "would reject the shipped defaults as a malformed configuration")
                .isLessThan(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
    }

    /**
     * The {@code 0} never-refuse sentinel is <b>exempt</b> from that ordering, and the exemption is
     * asserted rather than assumed: the loader guards the inversion rule with
     * {@code parseMaxFileBytes > 0}, so a disabled cap next to any uncache threshold is a valid
     * configuration and must emit no diagnostic. Without this case the sentinel path is covered by
     * nothing, and a future tightening of the ordering rule would break "never refuse" silently.
     */
    @Test
    void theNeverRefuseSentinelIsExemptFromTheOrderingRule() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 999_999, "parseMaxFileBytes", 0)),
                diagnostics::add);

        assertThat(settings.parseMaxFileBytes()).isZero();
        assertThat(settings.parseUncacheMinBytes()).isEqualTo(999_999L);
        assertThat(diagnostics)
                .as("0 is a documented sentinel, not an inverted pair")
                .isEmpty();
    }

    @Test
    void explicitSizeBandValuesParsed() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 131072, "parseMaxFileBytes", 524288)),
                diagnostics::add);
        assertThat(settings.parseUncacheMinBytes()).isEqualTo(131072L);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(524288L);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void zeroParseMaxFileBytesMeansNeverRefuse() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseMaxFileBytes", 0)), diagnostics::add);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(0L);
        // Zero is a documented sentinel, not a malformed value: no diagnostic.
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void zeroParseUncacheMinBytesDisablesTheRuleRatherThanCachingNothing() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 0)), diagnostics::add);
        assertThat(settings.parseUncacheMinBytes()).isEqualTo(0L);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedSizeBandValueDefaultsWithOneWarnNamingTheKey() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseMaxFileBytes", "not-a-number")), diagnostics::add);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseMaxFileBytes");
    }

    @Test
    void negativeSizeBandValueDefaultsWithOneWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", -1)), diagnostics::add);
        assertThat(settings.parseUncacheMinBytes()).isEqualTo(65536L);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseUncacheMinBytes");
    }

    @Test
    void invertedSizeBandRestoresBothDefaultsWithOneWarn() {
        // Uncache at or above the cap leaves no band at all. Honouring one of two contradictory
        // numbers would silently give the operator a configuration they did not write.
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 200000, "parseMaxFileBytes", 100000)),
                diagnostics::add);
        assertThat(settings.parseUncacheMinBytes())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.parseUncacheMinBytes");
    }

    @Test
    void equalSizeBandBoundsAreAlsoInverted() {
        // Equal bounds are the boundary case of the same defect: the band is empty, so a file is
        // either cached or refused with nothing in between.
        //
        // Feature 379 (US3) found this assertion could not fail for the right reason: the equal
        // pair under test WAS the shipped default, so "both defaults restored" and "the explicit
        // value honoured" produced identical readings. The pair is now deliberately NOT any
        // default, and the assertion is the relation.
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 300000, "parseMaxFileBytes", 300000)),
                diagnostics::add);
        assertThat(settings.parseUncacheMinBytes())
                .isEqualTo(JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES);
        assertThat(diagnostics).hasSize(1);
    }

    @Test
    void uncacheDisabledIsNotTreatedAsInvertedAgainstAnyCap() {
        // 0 disables the uncache RULE; it is not "below the cap by accident" and must not warn.
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("parseUncacheMinBytes", 0, "parseMaxFileBytes", 4096)),
                diagnostics::add);
        assertThat(settings.parseUncacheMinBytes()).isEqualTo(0L);
        assertThat(settings.parseMaxFileBytes()).isEqualTo(4096L);
        assertThat(diagnostics).isEmpty();
    }

    // --- multiple malformed keys ⇒ one WARN each, never aborts ------------------------------

    @Test
    void multipleMalformedKeysEmitOneWarnEachAndAllDefault() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(new java.util.LinkedHashMap<>(Map.of(
                        "languageLevel", List.of("x"),
                        "backend", 1,
                        "bytecodeRoots", "nope"))),
                diagnostics::add);
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.backend()).isEqualTo("javaparser");
        assertThat(settings.bytecodeRoots()).isEmpty();
        assertThat(diagnostics).hasSize(3);
        assertThat(diagnostics).allSatisfy(d ->
                assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.MALFORMED_SETTINGS));
    }
}
