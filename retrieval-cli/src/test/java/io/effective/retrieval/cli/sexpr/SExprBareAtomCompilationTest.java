package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (FR-007, SC-004): bare-atom identifiers containing {@code # . :} survive parse →
 * compilation as a single, unmodified argv element; whitespace runs and leading/trailing whitespace are
 * tolerated and do not alter the compiled argv.
 */
class SExprBareAtomCompilationTest {

    private static String[] argv(String expr) {
        SExprForm form = SExprParser.parse(expr);
        SExprValidator.validate(form);
        return SExprCompiler.compile(form).argv();
    }

    @Test
    void methodIdentifierWithHashSurvivesAsOneElement() {
        assertThat(argv("(tests-for PatientServiceImpl#savePatient)"))
                .containsExactly("recommend-tests", "PatientServiceImpl#savePatient");
    }

    @Test
    void tableIdentifierWithDotAndColonSurvives() {
        assertThat(argv("(find db.table:obs :kind db.table)"))
                .containsExactly("search", "db.table:obs", "--kind", "db.table");
    }

    @Test
    void qualifiedClassNameWithDotsSurvives() {
        assertThat(argv("(find java.class:com.example.OrderService)"))
                .containsExactly("search", "java.class:com.example.OrderService");
    }

    @Test
    void traceBetweenTwoHashIdentifiers() {
        assertThat(argv("(trace A#m :to B#n :depth 3)"))
                .containsExactly("traverse", "A#m", "B#n", "--max-depth", "3");
    }

    @Test
    void leadingAndTrailingWhitespaceDoesNotAlterArgv() {
        String[] padded = argv("   (find X :kind java.class)   ");
        String[] tight = argv("(find X :kind java.class)");
        assertThat(padded).containsExactly(tight);
        assertThat(padded).containsExactly("search", "X", "--kind", "java.class");
    }

    @Test
    void internalWhitespaceRunsCollapse() {
        String[] spaced = argv("(find    X     :kind     java.class)");
        assertThat(spaced).containsExactly("search", "X", "--kind", "java.class");
    }

    @Test
    void backtickValueWithGrammarPunctuationSurvivesAsOneElement() {
        // A value containing spaces AND grammar punctuation (parens/colon) must be backtick-wrapped.
        assertThat(argv("(risk R :projectRoot `/srv (prod): openmrs`)"))
                .containsExactly("risk", "R", "--project-root", "/srv (prod): openmrs");
    }
}
