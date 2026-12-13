package io.effective.retrieval.javaparse.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (contracts/enricher-spi.md): the SPI value-object NORMALIZATION + immutability + null-arg
 * contracts (distinct from {@link EnricherSpiContractTest}, which covers the confidence ceiling and
 * join-determinism). Each test pins a documented canonical-constructor behavior: null collections become
 * empty, returned collections are defensively copied (immutable), null Optionals normalize to empty, and
 * the required identity fields reject null.
 */
class EnricherValueObjectTest {

    // --- TypeFacts -------------------------------------------------------------------------

    @Test
    void typeFactsNormalizesNullCollectionsAndOptionalsToEmpty() {
        TypeFacts facts = new TypeFacts("p.T", null, null, null,
                EnricherProvenance.bytecode("p/T.class", false), Confidence.INFERRED);
        assertThat(facts.superType()).isEmpty();
        assertThat(facts.interfaces()).isEmpty();
        assertThat(facts.annotations()).isEmpty();
    }

    @Test
    void typeFactsDefensivelyCopiesAndFreezesItsLists() {
        List<String> interfaces = new ArrayList<>(List.of("p.I"));
        List<String> annotations = new ArrayList<>(List.of("p.A"));
        TypeFacts facts = new TypeFacts("p.T", Optional.of("p.Base"), interfaces, annotations,
                EnricherProvenance.bytecode("p/T.class", false), Confidence.INFERRED);

        // Mutating the source lists after construction does not affect the stored facts (defensive copy).
        interfaces.add("p.Leak");
        annotations.clear();
        assertThat(facts.interfaces()).containsExactly("p.I");
        assertThat(facts.annotations()).containsExactly("p.A");
        // The returned lists are immutable.
        assertThatThrownBy(() -> facts.interfaces().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void typeFactsRejectsNullFqnProvenanceAndConfidence() {
        assertThatThrownBy(() -> new TypeFacts(null, Optional.empty(), List.of(), List.of(),
                EnricherProvenance.bytecode("p/T.class", false), Confidence.INFERRED))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new TypeFacts("p.T", Optional.empty(), List.of(), List.of(),
                null, Confidence.INFERRED))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new TypeFacts("p.T", Optional.empty(), List.of(), List.of(),
                EnricherProvenance.bytecode("p/T.class", false), null))
                .isInstanceOf(NullPointerException.class);
    }

    // --- MethodFacts -----------------------------------------------------------------------

    @Test
    void methodFactsNormalizesNullDescriptorToEmpty() {
        MethodFacts facts = new MethodFacts("p.T", null,
                EnricherProvenance.symbolSolver(null), Confidence.INFERRED);
        assertThat(facts.descriptor()).isEmpty();
    }

    @Test
    void methodFactsRejectsNullDeclaringTypeProvenanceAndConfidence() {
        assertThatThrownBy(() -> new MethodFacts(null, "int",
                EnricherProvenance.symbolSolver(null), Confidence.INFERRED))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new MethodFacts("p.T", "int", null, Confidence.INFERRED))
                .isInstanceOf(NullPointerException.class);
    }

    // --- EnricherProvenance ----------------------------------------------------------------

    @Test
    void bytecodeFactoryRecordsOriginPathAndStaleness() {
        EnricherProvenance stale = EnricherProvenance.bytecode("/out/A.class", true);
        assertThat(stale.origin()).isEqualTo("bytecode");
        assertThat(stale.bytecodePath()).contains("/out/A.class");
        assertThat(stale.sourceNewerThanBytecode()).isTrue();
        assertThat(stale.note()).isEmpty();
    }

    @Test
    void symbolSolverFactoryRecordsOriginAndNoteAndNoBytecodePath() {
        EnricherProvenance jdk = EnricherProvenance.symbolSolver("runtime-jdk-only");
        assertThat(jdk.origin()).isEqualTo("symbol-solver");
        assertThat(jdk.bytecodePath()).isEmpty();
        assertThat(jdk.sourceNewerThanBytecode()).isFalse();
        assertThat(jdk.note()).contains("runtime-jdk-only");
    }

    @Test
    void symbolSolverFactoryNullNoteNormalizesToEmpty() {
        assertThat(EnricherProvenance.symbolSolver(null).note()).isEmpty();
    }

    @Test
    void bytecodeFactoryNullPathNormalizesToEmptyOptional() {
        EnricherProvenance p = EnricherProvenance.bytecode(null, false);
        assertThat(p.bytecodePath()).isEmpty();
    }

    @Test
    void provenanceCanonicalConstructorRejectsNullOriginButNormalizesOptionals() {
        assertThatThrownBy(() -> new EnricherProvenance(null, Optional.empty(), false, Optional.empty()))
                .isInstanceOf(NullPointerException.class);
        EnricherProvenance normalized = new EnricherProvenance("custom", null, false, null);
        assertThat(normalized.bytecodePath()).isEmpty();
        assertThat(normalized.note()).isEmpty();
    }

    // --- query records ---------------------------------------------------------------------

    @Test
    void callQueryNormalizesNullDescriptorAndRejectsNullIdentity() {
        CallQuery query = new CallQuery("p.Owner", "m", null);
        assertThat(query.descriptor()).isEmpty();
        assertThatThrownBy(() -> new CallQuery(null, "m", "int")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new CallQuery("p.Owner", null, "int"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void typeQueryRejectsNullFqn() {
        assertThat(new TypeQuery("p.T").fqn()).isEqualTo("p.T");
        assertThatThrownBy(() -> new TypeQuery(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void enricherIdWireNamesAreStable() {
        assertThat(EnricherId.ASM_BYTECODE.wireName()).isEqualTo("asm-bytecode");
        assertThat(EnricherId.SYMBOL_SOLVER.wireName()).isEqualTo("symbol-solver");
    }
}
