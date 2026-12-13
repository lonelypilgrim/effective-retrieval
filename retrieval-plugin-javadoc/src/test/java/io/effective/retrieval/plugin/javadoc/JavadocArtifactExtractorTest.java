package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import org.junit.jupiter.api.Test;

/**
 * T014 (SC-001/SC-004b, FR-002/FR-003/FR-005/FR-006, data-model.md) — index the real-JDK matrix
 * apidocs; assert the EXACT full javadoc.class + javadoc.method id-set, producer/sourceLocation/
 * confidence, the doc-trust trio, a bounded body, and a SPECIFIC non-trivial 1-based evidence line.
 */
class JavadocArtifactExtractorTest {

    @Test
    void exactClassIdSet() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS)).containsExactly(
                "javadoc.class:org.example.matrix.Api",
                "javadoc.class:org.example.matrix.Other",
                "javadoc.class:org.example.matrix.Other.Inner",
                "javadoc.class:org.example.matrix.Outer",
                "javadoc.class:org.example.matrix.Outer.Inner",
                "javadoc.class:org.example.matrix.Patient",
                "javadoc.class:org.example.matrix.dep.OnlyDoc");
    }

    @Test
    void exactMethodIdSetWithErasedSimpleParams() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD)).containsExactly(
                "javadoc.method:org.example.matrix.Api#describe()",
                "javadoc.method:org.example.matrix.Api#find(String)",
                "javadoc.method:org.example.matrix.Api#find(int)",
                "javadoc.method:org.example.matrix.Api#foo(Inner)",
                "javadoc.method:org.example.matrix.Api#greet(String)",
                "javadoc.method:org.example.matrix.Api#handle(Inner)",
                "javadoc.method:org.example.matrix.Api#matrix(int[][])",
                "javadoc.method:org.example.matrix.Api#save(List)",
                "javadoc.method:org.example.matrix.Api#sum(int[])",
                "javadoc.method:org.example.matrix.Api#tag(String[])",
                "javadoc.method:org.example.matrix.Patient#getName()",
                "javadoc.method:org.example.matrix.dep.OnlyDoc#orphan()");
    }

    @Test
    void constructorsAreSkippedWithNoDiagnostic() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD))
                .noneMatch(id -> id.contains("<init>"));
        // Patient has a documented constructor; no method/diagnostic should be minted for it.
        assertThat(ex.artifacts())
                .noneMatch(a -> a.id().equals("javadoc.method:org.example.matrix.Patient#Patient(String)"));
    }

    @Test
    void everyArtifactCarriesProducerRelativePathAndDocTrustTrio() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        for (Artifact a : ex.artifacts()) {
            assertThat(a.producer()).isEqualTo("javadoc");
            assertThat(a.sourceLocation()).startsWith("apidocs/org/example/matrix/").endsWith(".html");
            assertThat(a.fields().get("docKind")).isEqualTo("javadoc");
            assertThat(a.fields().get("docStatus")).isEqualTo("active");
            assertThat(a.fields().get("docTrust")).isEqualTo("AUTHORITATIVE");
        }
    }

    @Test
    void knownMethodHasExactEvidenceLineNonTrivialAndNotApproximate() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        Artifact greet = ex.byId("javadoc.method:org.example.matrix.Api#greet(String)");
        Evidence evidence = greet.evidence().get(0);
        // SC-004b: the ACTUAL 1-based HTML line of the greet section (217 in the real fixture), not 1.
        assertThat(evidence.lineStart()).isEqualTo(217);
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(greet.fields().get("lineApproximate")).isEqualTo(false);
        assertThat((String) greet.fields().get("docBody")).isNotBlank().contains("String param");
        assertThat(greet.fields().get("contentTruncated")).isEqualTo(false);
    }

    @Test
    void classArtifactHasBoundedBodyAndExactLine() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        Artifact api = ex.byId("javadoc.class:org.example.matrix.Api");
        assertThat(api.evidence().get(0).lineStart()).isEqualTo(89);
        assertThat(api.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat((String) api.fields().get("docBody")).contains("matrix API surface");
        // A class artifact carries NO Block-2 javadoc-method fields.
        assertThat(api.fields()).doesNotContainKeys("params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void methodArtifactCarriesBlock2Fields() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        Artifact greet = ex.byId("javadoc.method:org.example.matrix.Api#greet(String)");
        assertThat(greet.fields().get("anchorId")).isEqualTo("greet(java.lang.String)");
        assertThat((String) greet.fields().get("params")).contains("name");
        assertThat((String) greet.fields().get("returns")).contains("greeting");
    }
}
