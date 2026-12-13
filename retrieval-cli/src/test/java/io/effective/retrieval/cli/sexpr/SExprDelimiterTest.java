package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T022/US3, SC-004): backtick-delimited values (spaces/punctuation) and bare-atom targets
 * ({@code # . :}) parse to the exact AST; double-quote → {@code bad_delimiter}; the backtick value
 * survives compilation as ONE argv element.
 */
class SExprDelimiterTest {

    @Test
    void backtickValuePreservesSpacesAndStripsDelimitersAndIsOneArgvElement() {
        SExprForm form = SExprParser.parse("(risk Foo#bar :projectRoot `/srv/openmrs/path with spaces`)");
        assertThat(form.target()).isEqualTo("Foo#bar");
        assertThat(form.keyValues()).singleElement()
                .isEqualTo(new SExprForm.KeyValue("projectRoot", 15, "/srv/openmrs/path with spaces", 28));

        SExprValidator.validate(form);
        String[] argv = SExprCompiler.compile(form).argv();
        assertThat(argv).containsExactly("risk", "Foo#bar", "--project-root", "/srv/openmrs/path with spaces");
    }

    @Test
    void bareAtomTargetWithHashParsesUnquoted() {
        SExprForm form = SExprParser.parse("(related PatientServiceImpl#savePatient :depth 2)");
        assertThat(form.target()).isEqualTo("PatientServiceImpl#savePatient");
    }

    @Test
    void doubleQuoteDelimiterIsBadDelimiter() {
        assertThatThrownBy(() -> SExprParser.parse("(find \"PatientService\")"))
                .isInstanceOf(SExprParseException.class)
                .extracting(ex -> ((SExprParseException) ex).parseError())
                .isEqualTo(new ParseError("bad_delimiter", 7,
                        "use backticks `` ` `` for quoted values, or a bare atom"));
    }

    @Test
    void backtickValueBeginningWithDashesPassesAsOneElement() {
        // Parity note (error-codes.md): a `--`-prefixed backtick value tokenizes to ONE element; whether it
        // lands as a flag value or trips Options.parse "Missing value" is the existing CLI semantics — the
        // S-expr layer never re-splits. Here it is one argv element by construction.
        SExprForm form = SExprParser.parse("(find X :kind `--weird`)");
        SExprValidator.validate(form);
        assertThat(SExprCompiler.compile(form).argv())
                .containsExactly("search", "X", "--kind", "--weird");
    }
}
