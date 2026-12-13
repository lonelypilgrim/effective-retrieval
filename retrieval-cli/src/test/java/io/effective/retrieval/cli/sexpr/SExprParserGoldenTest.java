package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.sexpr.SExprForm.KeyValue;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 184 (T009/US1): golden AST for the 8 worked grammar §4 examples + backtick/no-target cases. */
class SExprParserGoldenTest {

    @Test
    void findExample() {
        SExprForm form = SExprParser.parse("(find PatientService :kind java.class)");
        assertThat(form).isEqualTo(new SExprForm("find", 2, "PatientService", 7, null, null,
                List.of(new KeyValue("kind", 22, "java.class", 28))));
    }

    @Test
    void relatedExample() {
        SExprForm form = SExprParser.parse("(related PatientServiceImpl#savePatient :depth 2)");
        assertThat(form).isEqualTo(new SExprForm("related", 2, "PatientServiceImpl#savePatient", 10, null, null,
                List.of(new KeyValue("depth", 41, "2", 48))));
    }

    @Test
    void changePacketExample() {
        SExprForm form = SExprParser.parse("(change-packet PatientServiceImpl#savePatient :budget 4096)");
        assertThat(form).isEqualTo(new SExprForm("change-packet", 2, "PatientServiceImpl#savePatient", 16,
                null, null, List.of(new KeyValue("budget", 47, "4096", 55))));
    }

    @Test
    void traceExampleKeepsOrderedKeyValues() {
        SExprForm form = SExprParser.parse("(trace PatientServiceImpl#savePatient :to obs_table :depth 6)");
        assertThat(form.op()).isEqualTo("trace");
        assertThat(form.target()).isEqualTo("PatientServiceImpl#savePatient");
        assertThat(form.keyValues()).containsExactly(
                new KeyValue("to", 39, "obs_table", 43),
                new KeyValue("depth", 53, "6", 60));
    }

    @Test
    void validateExample() {
        SExprForm form = SExprParser.parse("(validate PatientServiceImpl#savePatient :intent rename)");
        assertThat(form.op()).isEqualTo("validate");
        assertThat(form.target()).isEqualTo("PatientServiceImpl#savePatient");
        assertThat(form.keyValues()).containsExactly(new KeyValue("intent", 42, "rename", 50));
    }

    @Test
    void testsForExampleHasNoKeyValues() {
        SExprForm form = SExprParser.parse("(tests-for PatientServiceImpl#savePatient)");
        assertThat(form).isEqualTo(new SExprForm("tests-for", 2, "PatientServiceImpl#savePatient", 12,
                null, null, List.of()));
    }

    @Test
    void riskProjectRootBacktickExampleHasNoTarget() {
        SExprForm form = SExprParser.parse("(risk :projectRoot `/srv/openmrs`)");
        assertThat(form.op()).isEqualTo("risk");
        assertThat(form.target()).isNull();
        assertThat(form.keyValues()).containsExactly(new KeyValue("projectRoot", 7, "/srv/openmrs", 20));
    }

    @Test
    void explainActionExampleParses() {
        SExprForm form = SExprParser.parse("(explain :action inspect :verbose true)");
        assertThat(form.op()).isEqualTo("explain");
        assertThat(form.target()).isNull();
        assertThat(form.keyValues()).containsExactly(
                new KeyValue("action", 10, "inspect", 18),
                new KeyValue("verbose", 26, "true", 35));
    }

    @Test
    void backtickTargetWithSpacesStripsDelimiters() {
        SExprForm form = SExprParser.parse("(find `Order Service` :kind java.class)");
        assertThat(form.target()).isEqualTo("Order Service");
        assertThat(form.keyValues()).containsExactly(new KeyValue("kind", 23, "java.class", 29));
    }

    @Test
    void keyOnlyNoTargetParsesTargetAsNull() {
        SExprForm form = SExprParser.parse("(find :kind java.class)");
        assertThat(form.target()).isNull();
        assertThat(form.keyValues()).containsExactly(new KeyValue("kind", 7, "java.class", 13));
    }
}
