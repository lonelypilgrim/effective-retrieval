package io.effective.retrieval.javaparse.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T028 (FR-007/FR-017): the Enricher SPI fact-confidence ceiling and join-determinism
 * contract, exercised independently of any concrete enricher via a deterministic fake that follows the
 * documented zero-match / multi-match rules.
 */
class EnricherSpiContractTest {

    @Test
    void typeFactsRejectsConfidenceStrongerThanInferred() {
        assertThatThrownBy(() -> new TypeFacts("p.T", Optional.empty(), List.of(), List.of(),
                EnricherProvenance.bytecode("p/T.class", false), Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INFERRED");
        assertThatThrownBy(() -> new TypeFacts("p.T", Optional.empty(), List.of(), List.of(),
                EnricherProvenance.bytecode("p/T.class", false), Confidence.MANUAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void methodFactsRejectsConfidenceStrongerThanInferred() {
        assertThatThrownBy(() -> new MethodFacts("p.T", "()V",
                EnricherProvenance.symbolSolver(null), Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INFERRED");
    }

    @Test
    void typeFactsAcceptsInferredAndHeuristic() {
        TypeFacts inferred = new TypeFacts("p.T", Optional.of("p.Base"), List.of("p.I"), List.of("p.A"),
                EnricherProvenance.bytecode("p/T.class", false), Confidence.INFERRED);
        assertThat(inferred.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(inferred.superType()).contains("p.Base");
        assertThat(new TypeFacts("p.T", Optional.empty(), List.of(), List.of(),
                EnricherProvenance.bytecode("p/T.class", false), Confidence.HEURISTIC).confidence())
                .isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void zeroMatchYieldsEmpty() {
        FakeEnricher enricher = new FakeEnricher(List.of("p.Known"));
        assertThat(enricher.resolveType(new TypeQuery("p.Absent"))).isEmpty();
    }

    @Test
    void singleMatchResolves() {
        FakeEnricher enricher = new FakeEnricher(List.of("p.Known"));
        Optional<TypeFacts> facts = enricher.resolveType(new TypeQuery("p.Known"));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void multiMatchSkipsWithDiagnosticAndNeverReturnsAmbiguousFact() {
        List<Diagnostic> emitted = new ArrayList<>();
        // The same FQN appears twice (duplicate-FQN / overload erasure case): the deterministic rule is
        // SKIP + diagnostic, never an arbitrary winner (FR-017).
        FakeEnricher enricher = new FakeEnricher(List.of("p.Dup", "p.Dup"), emitted);
        Optional<TypeFacts> facts = enricher.resolveType(new TypeQuery("p.Dup"));
        assertThat(facts).isEmpty();
        assertThat(emitted).hasSize(1);
        assertThat(emitted.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(emitted.get(0).details()).containsEntry("fqn", "p.Dup");
    }

    @Test
    void identicalInputYieldsIdenticalOutput() {
        FakeEnricher a = new FakeEnricher(List.of("p.Known"));
        FakeEnricher b = new FakeEnricher(List.of("p.Known"));
        assertThat(a.resolveType(new TypeQuery("p.Known")))
                .isEqualTo(b.resolveType(new TypeQuery("p.Known")));
    }

    /** A minimal SPI implementation following the FR-017 zero/multi-match rules deterministically. */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final List<String> knownFqns;
        private final List<Diagnostic> sink;

        FakeEnricher(List<String> knownFqns) {
            this(knownFqns, new ArrayList<>());
        }

        FakeEnricher(List<String> knownFqns, List<Diagnostic> sink) {
            this.knownFqns = knownFqns;
            this.sink = sink;
        }

        @Override
        public EnricherId id() {
            return EnricherId.ASM_BYTECODE;
        }

        @Override
        public boolean isAvailable(EnricherContext context) {
            return true;
        }

        @Override
        public Optional<TypeFacts> resolveType(TypeQuery query) {
            long matches = knownFqns.stream().filter(query.fqn()::equals).count();
            if (matches == 0) {
                return Optional.empty();
            }
            if (matches > 1) {
                sink.add(new Diagnostic("java.parse.asm.root-collision", DiagnosticSeverity.INFO,
                        "Ambiguous type facts for " + query.fqn(), List.of(), "fixture", List.of(),
                        "Resolve the duplicate type.", "gen-1", "java-parse",
                        Map.of("fqn", query.fqn())));
                return Optional.empty();
            }
            return Optional.of(new TypeFacts(query.fqn(), Optional.of("p.Base"), List.of(), List.of(),
                    EnricherProvenance.bytecode(query.fqn().replace('.', '/') + ".class", false),
                    Confidence.INFERRED));
        }

        @Override
        public Optional<MethodFacts> resolveCall(CallQuery query) {
            return Optional.empty();
        }
    }
}
