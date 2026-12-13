package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseProblemException;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.Problem;
import com.github.javaparser.ast.CompilationUnit;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (data-model): the {@link ParsedUnit} success/failure value-object contract and the
 * {@link ParseContext} null-rejection + accessor contract. These pin the seam's result/config shapes
 * directly (not through {@link ParseService}).
 */
class ParsedUnitAndContextTest {

    private CompilationUnit parseOk(String source) {
        ParseResult<CompilationUnit> result =
                new JavaParser(new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21))
                        .parse(source);
        return result.getResult().orElseThrow();
    }

    private List<Problem> parseProblems(String source) {
        ParseResult<CompilationUnit> result =
                new JavaParser(new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21))
                        .parse(source);
        return result.getProblems();
    }

    @Test
    void successUnitExposesCompilationUnitAndNoProblems() {
        CompilationUnit cu = parseOk("package p; class Good {}");
        ParsedUnit unit = ParsedUnit.success(java.nio.file.Path.of("Good.java"), cu);

        assertThat(unit.success()).isTrue();
        assertThat(unit.compilationUnit()).contains(cu);
        assertThat(unit.problems()).isEmpty();
        assertThat(unit.sourcePath()).isEqualTo(java.nio.file.Path.of("Good.java"));
    }

    @Test
    void failureUnitHasNoCompilationUnitAndCarriesProblems() {
        List<Problem> problems = parseProblems("package p; class Bad { @@@ }");
        assertThat(problems).isNotEmpty();
        ParsedUnit unit = ParsedUnit.failure(java.nio.file.Path.of("Bad.java"), problems);

        assertThat(unit.success()).isFalse();
        assertThat(unit.compilationUnit()).isEmpty();
        assertThat(unit.problems()).hasSameSizeAs(problems);
        assertThat(unit.skippedTooLarge()).isFalse();
    }

    @Test
    void tooLargeUnitIsASkipNotASyntaxFailure() {
        ParsedUnit unit = ParsedUnit.tooLarge(java.nio.file.Path.of("Huge.java"));
        assertThat(unit.success()).isFalse();
        assertThat(unit.skippedTooLarge()).isTrue();
        assertThat(unit.compilationUnit()).isEmpty();
        assertThat(unit.problems()).isEmpty();
    }

    @Test
    void failureUnitNullProblemsNormalizeToEmptyImmutableList() {
        ParsedUnit unit = ParsedUnit.failure(java.nio.file.Path.of("Bad.java"), null);
        assertThat(unit.problems()).isEmpty();
        assertThatThrownBy(() -> unit.problems().add(null))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void problemsListIsImmutable() {
        List<Problem> problems = parseProblems("class C { void m( }");
        // Guard against the fixture not actually producing problems.
        ParsedUnit unit;
        try {
            unit = ParsedUnit.failure(java.nio.file.Path.of("C.java"), problems);
        } catch (ParseProblemException ex) {
            unit = ParsedUnit.failure(java.nio.file.Path.of("C.java"), List.of());
        }
        ParsedUnit finalUnit = unit;
        assertThatThrownBy(() -> finalUnit.problems().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void parseContextExposesLevelSourceAndRunState() {
        ParseRunState runState = ParseRunState.create();
        ParseContext context = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE, runState);

        assertThat(context.resolvedLevel()).isEqualTo(LanguageLevel.JAVA_21);
        assertThat(context.source()).isEqualTo(LanguageLevelSource.PROFILE);
        assertThat(context.runState()).isSameAs(runState);
        assertThat(context.parseCacheMaxEntries())
                .as("feature 484: the default is no entry cap; the byte budget bounds the cache")
                .isZero();
    }

    @Test
    void budgetIsMaxHeapTimesShareOverTheRetainedRatio() {
        // Feature 484 FR-005. 4 GiB × 0.4 = 1_717_986_918.4 source-equivalent heap bytes; the budget
        // is that over the retained ratio, floored. Computed here in integer arithmetic (× 2 / 5, then
        // ÷ ratio), not with the production expression, so the two must agree independently.
        long heap = 4_294_967_296L;
        ParseContext context = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 0, JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES,
                JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES, 0.4, heap);

        assertThat(context.budgetCeilingSourceBytes())
                .isEqualTo(heap * 2 / 5 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode()));
        assertThat(context.maxHeapBytes()).isEqualTo(heap);
        assertThat(context.parseCacheHeapShare()).isEqualTo(0.4);
        // Research R12: the effective budget is the same formula over the heap left free.
        long gib = 1L << 30;
        assertThat(context.budgetFor(0)).isEqualTo(context.budgetCeilingSourceBytes());
        assertThat(context.budgetFor(gib))
                .isEqualTo((heap - gib) * 2 / 5 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode()));
        assertThat(context.budgetFor(heap)).isZero();
        assertThat(context.budgetFor(heap + gib)).as("occupancy above the heap clamps, no underflow").isZero();
        assertThat(context.budgetFor(Long.MAX_VALUE)).isZero();
    }

    @Test
    void aHeapMoreThanHalfOccupiedAtCacheCreationCachesNothing() {
        // Feature 484 FR-005c: above half the maximum heap occupied, the budget is 0. Exactly half
        // still gets the formula; the ceiling (occupancy 0) is unaffected.
        assertThat(ParseService.OCCUPANCY_CUTOFF_SHARE).isEqualTo(0.5);
        long heap = 4_294_967_296L;
        long half = heap / 2;
        ParseContext context = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 0, JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES,
                JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES, 0.4, heap);

        assertThat(context.budgetFor(half)).as("exactly half still caches")
                .isEqualTo(half * 2 / 5 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode())).isPositive();
        assertThat(context.budgetFor(half + 1)).as("one byte above half").isZero();
        assertThat(context.budgetFor(heap - 1)).isZero();
        assertThat(context.budgetCeilingSourceBytes())
                .isEqualTo(heap * 2 / 5 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode()));

        // An odd heap: half is 2^31 + 0.5, so 2^31 + 0 caches and 2^31 + 1 does not.
        ParseContext odd = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 0, JavaParseSettings.DEFAULT_PARSE_UNCACHE_MIN_BYTES,
                JavaParseSettings.DEFAULT_PARSE_MAX_FILE_BYTES, 0.4, heap + 1);
        assertThat(odd.budgetFor(half)).isPositive();
        assertThat(odd.budgetFor(half + 1)).isZero();
    }

    @Test
    void theShorterConstructorsChainToTheDefaultShareAndTheRuntimeHeap() {
        // Research R4: the three pre-484 constructors stay, and reach the budget through the defaults.
        ParseContext three = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create());
        ParseContext four = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 7);
        ParseContext six = new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 7, 1024, 4096);
        long heap = Runtime.getRuntime().maxMemory();

        for (ParseContext c : List.of(three, four, six)) {
            assertThat(c.parseCacheHeapShare()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE);
            assertThat(c.maxHeapBytes()).isEqualTo(heap);
            assertThat(c.pressureReleaseAvailable()).as("no probe: the valve is not announced").isFalse();
            assertThat(c.budgetCeilingSourceBytes()).isEqualTo((long) Math.floor(
                    heap * JavaParseSettings.DEFAULT_PARSE_CACHE_HEAP_SHARE
                            / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode())));
        }
        assertThat(four.parseCacheMaxEntries()).isEqualTo(7);
        assertThat(six.parseUncacheMinBytes()).isEqualTo(1024);
        assertThat(six.parseMaxFileBytes()).isEqualTo(4096);
    }

    @Test
    void aShareOrHeapOutsideTheValidRangeIsACallerError() {
        // Operator input is validated by JavaParseSettings with a WARN; a bad value reaching the
        // constructor is a programming error and must not silently produce a zero or huge budget.
        for (double share : new double[] {0.0, -0.1, 0.91, Double.NaN}) {
            assertThatThrownBy(() -> new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                    ParseRunState.create(), 0, 1, 2, share, 1L << 30))
                    .as("share %s", share)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 0, 1, 2, 0.4, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE,
                ParseRunState.create(), 0, 1, 2, 0.9, 1L << 30).parseCacheHeapShare())
                .as("0.9 is the inclusive upper bound")
                .isEqualTo(0.9);
    }

    @Test
    void parseContextRejectsNullLevelSourceAndRunState() {
        ParseRunState runState = ParseRunState.create();
        assertThatThrownBy(() -> new ParseContext(null, LanguageLevelSource.PROFILE, runState))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParseContext(LanguageLevel.JAVA_21, null, runState))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParseContext(LanguageLevel.JAVA_21, LanguageLevelSource.PROFILE, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void languageLevelSourceEnumHasFourPrecedenceTiers() {
        // The four resolver tiers in precedence order; pinned so a new tier forces a conscious update.
        assertThat(LanguageLevelSource.values()).containsExactly(
                LanguageLevelSource.PROFILE,
                LanguageLevelSource.MAVEN,
                LanguageLevelSource.RUNTIME_JDK,
                LanguageLevelSource.PARSER_LATEST);
    }
}
