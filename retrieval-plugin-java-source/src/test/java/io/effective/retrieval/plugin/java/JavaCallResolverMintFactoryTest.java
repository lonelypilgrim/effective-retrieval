package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import org.junit.jupiter.api.Test;

/**
 * Feature 243 (FR-007): the {@link JavaCallResolver.Resolution#minted} factory originates a minted-edge
 * resolution (no prior Resolution exists at the drop branch), and the evidence factory maps its
 * {@code bytecode-minted} marker into BOTH the {@code targetPrecision} and {@code resolutionStrategy}
 * link fields (the factory hardwires {@code resolutionStrategy = targetPrecision}).
 */
class JavaCallResolverMintFactoryTest {

    private static final String SRC = "java.method:com.ex.Caller#run()";
    private static final String TGT = "java.method:com.ex.Base#greet()";

    @Test
    void mintedResolutionCarriesBytecodeMintedInferredEmittingContract() {
        JavaCallResolver.Resolution r = JavaCallResolver.Resolution.minted(SRC, TGT, "method",
                "descriptor ()V", "minted reason");

        assertThat(r.state()).isEqualTo(JavaCallResolver.State.EXACT_MEMBER);
        assertThat(r.emitsLink()).isTrue();
        assertThat(r.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(r.targetPrecision()).isEqualTo("bytecode-minted");
        assertThat(r.candidateCount()).isZero();
        assertThat(r.candidateIds()).isEmpty();
        assertThat(r.sourceId()).isEqualTo(SRC);
        assertThat(r.targetId()).isEqualTo(TGT);
        assertThat(r.reason()).isEqualTo("minted reason");
        assertThat(r.callKind()).isEqualTo("method");
    }

    @Test
    void mintedLinkMapsBytecodeMintedIntoBothPrecisionAndStrategyAtRealLine() {
        JavaCallResolver.Resolution r = JavaCallResolver.Resolution.minted(SRC, TGT, "method",
                "descriptor ()V", "minted reason");
        Expression node = StaticJavaParser.parseExpression("a.greet()"); // parsed → range at line 1
        JavaCallEvidenceFactory.CallSite cs = new JavaCallEvidenceFactory.CallSite(node,
                "com/ex/Caller.java", "a.greet()");

        Link link = new JavaCallEvidenceFactory().link(r, cs, "gen-1");

        assertThat(link.id()).isEqualTo(SRC + ":calls:" + TGT + ":L1");
        assertThat(link.type()).isEqualTo("calls");
        assertThat(link.sourceId()).isEqualTo(SRC);
        assertThat(link.targetId()).isEqualTo(TGT);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.fields())
                .containsEntry("targetPrecision", "bytecode-minted")
                .containsEntry("resolutionStrategy", "bytecode-minted")
                .containsEntry("candidateCount", 0);
        assertThat(link.evidence()).singleElement()
                .satisfies(ev -> {
                    assertThat(ev.lineStart()).isEqualTo(1);
                    assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
                });
    }
}
