package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 456 (FR-005, edge cases): which {@code #} member parts are signature forms. A signature form is
 * {@code name(params)}: a non-empty name with no parenthesis, then the member part's only {@code (}, and a
 * single {@code )} as its last character. Everything else keeps the pre-456 reading, where the whole member
 * part is the simple name and there is no signature.
 */
class SymbolNameFormSignatureTest {

    private static SymbolNameForm.Interpretation only(String raw) {
        List<SymbolNameForm.Interpretation> forms = SymbolNameForm.classify(raw);
        assertThat(forms).as("interpretations of %s", raw).hasSize(1);
        return forms.get(0);
    }

    private static void assertSignature(String raw, String typePart, String simpleName, String signature) {
        SymbolNameForm.Interpretation form = only(raw);
        assertThat(form.formKind()).as("kind of %s", raw).isEqualTo(SymbolNameForm.FormKind.MEMBER);
        assertThat(form.typePart()).as("type part of %s", raw).isEqualTo(typePart);
        assertThat(form.simpleName()).as("simple name of %s", raw).isEqualTo(simpleName);
        assertThat(form.signature()).as("signature of %s", raw).isEqualTo(signature);
    }

    private static void assertLiteral(String raw, String memberPart) {
        SymbolNameForm.Interpretation form = only(raw);
        assertThat(form.simpleName()).as("simple name of %s", raw).isEqualTo(memberPart);
        assertThat(form.signature()).as("signature of %s", raw).isNull();
    }

    @Test
    void aParameterListIsSplitFromTheName() {
        assertSignature("PatientService#getPatient(Integer)", "PatientService", "getPatient", "getPatient(Integer)");
        assertSignature("demo.PatientService#getPatient(Integer)", "demo.PatientService", "getPatient",
                "getPatient(Integer)");
        assertSignature("T#names()", "T", "names", "names()");
        assertSignature("#getPatient(Integer)", null, "getPatient", "getPatient(Integer)");
        assertSignature("T#merge(Map<String, Integer>,int)", "T", "merge", "merge(Map<String, Integer>,int)");
        assertSignature("T#<init>(String)", "T", "<init>", "<init>(String)");
        assertSignature("T#run(java.lang.String...)", "T", "run", "run(java.lang.String...)");
    }

    @Test
    void whitespaceBeforeTheParenthesisIsNotPartOfTheName() {
        assertSignature("T#getPatient (Integer)", "T", "getPatient", "getPatient (Integer)");
    }

    @Test
    void malformedParameterTextKeepsTheLiteralReading() {
        assertLiteral("T#m(", "m(");
        assertLiteral("T#(Integer)", "(Integer)");
        assertLiteral("T#m(a)b", "m(a)b");
        assertLiteral("T#m)(", "m)(");
        assertLiteral("T#m(a)(b)", "m(a)(b)");
        assertLiteral("T#m(a))", "m(a))");
        assertLiteral("T#m((a)", "m((a)");
        assertLiteral("T# (Integer)", "(Integer)");
    }

    @Test
    void formsWithoutAParameterListHaveNoSignature() {
        assertLiteral("T#getPatient", "getPatient");
        for (SymbolNameForm.Interpretation form : SymbolNameForm.classify("pkg.T.getPatient")) {
            assertThat(form.signature()).isNull();
        }
        for (SymbolNameForm.Interpretation form : SymbolNameForm.classify("PatientService")) {
            assertThat(form.signature()).isNull();
        }
    }

    @Test
    void theFourArgumentConstructorMeansNoSignature() {
        SymbolNameForm.Interpretation form = new SymbolNameForm.Interpretation(
                SymbolNameForm.FormKind.MEMBER, "m", null, "T");
        assertThat(form.signature()).isNull();
    }
}
