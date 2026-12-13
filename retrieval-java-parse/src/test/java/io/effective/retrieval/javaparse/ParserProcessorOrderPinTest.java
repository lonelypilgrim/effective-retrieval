package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (T045, FR-014(c)) — the band's configuration depends on the POSITIONAL order of
 * JavaParser's internal post-processors, so a version bump must fail loudly here rather than
 * silently strip a different one.
 *
 * <p>{@code ParserConfiguration} builds its processor list in the constructor: unicode escapes,
 * line endings, comment attribution, language level (validator + post-processor), symbol resolver,
 * lexical preservation.
 *
 * <p><b>Feature 347 does NOT remove that processor.</b> An earlier revision did — copying the source
 * branch — and the first final review proved it changes {@code var} typing and therefore {@code calls}
 * edges in files the run does not refuse. {@code stripLanguageLevelProcessor} is retained with no
 * production caller precisely so this pin keeps identifying WHICH processor index 3 is: if a
 * JavaParser upgrade reorders that list, this fails loudly instead of a future change stripping
 * something else by the same index and rediscovering the same defect.
 */
class ParserProcessorOrderPinTest {

    /** Pinned to the version this feature measured against. */
    private static final int LANGUAGE_LEVEL_PROCESSOR_INDEX = 3;

    @Test
    void theLanguageLevelProcessorIsStillAtTheIndexTheBandRemoves() {
        ParserConfiguration configuration = new ParserConfiguration();
        var processors = configuration.getProcessors();

        assertThat(processors)
                .as("the configuration still installs at least the six processors 347 assumes")
                .hasSizeGreaterThanOrEqualTo(LANGUAGE_LEVEL_PROCESSOR_INDEX + 1);

        // Removing the processor at the pinned index must remove the LANGUAGE-LEVEL one, which is
        // observable through behaviour: with it gone, a construct the configured language level
        // forbids is no longer rejected.
        ParserConfiguration stripped = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_1_4);
        JavaParserBackend.stripLanguageLevelProcessor(stripped);
        var strippedProcessors = stripped.getProcessors();

        assertThat(strippedProcessors)
                .as("exactly one processor is removed")
                .hasSize(processors.size() - 1);

        // A lambda at language level 1.4 is rejected by the language-level VALIDATOR and by nothing
        // else, so its presence or absence identifies which processor was removed. (`var` was the
        // first probe tried and is useless here: at 1.4 it parses as a type name and raises nothing.)
        String lambdaAtJava14 = "class A { Runnable r = () -> {}; }";
        String withValidator = new com.github.javaparser.JavaParser(
                new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_1_4))
                .parse(lambdaAtJava14)
                .getProblems().toString();
        String withoutValidator = new com.github.javaparser.JavaParser(stripped)
                .parse(lambdaAtJava14)
                .getProblems().toString();

        assertThat(withValidator)
                .as("with the language-level processor present, a lambda is rejected at language "
                        + "level 1.4 — this is the behaviour that identifies the processor")
                .contains("Lambdas are not supported");
        assertThat(withoutValidator)
                .as("and with index %d removed, it is not — proving index %d IS the language-level "
                        + "processor in this JavaParser version. If this flips, re-pin the index "
                        + "deliberately; do not adjust the number to make the test pass.",
                        LANGUAGE_LEVEL_PROCESSOR_INDEX, LANGUAGE_LEVEL_PROCESSOR_INDEX)
                .doesNotContain("Lambdas are not supported");
    }
}
