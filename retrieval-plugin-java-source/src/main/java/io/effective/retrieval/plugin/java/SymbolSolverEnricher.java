package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Feature 241 (T038, FR-010/FR-010b, contracts/enricher-spi.md): the symbol-solver
 * {@link JavaSemanticEnricher}. It ADAPTS the existing in-place {@link JavaSymbolSolverCallResolver}
 * lane (package-private, NOT relocated — D10) to the neutral SPI by reusing the SAME
 * {@link JavaCallProjectIndex} member-selection the AST lane uses, so the SPI surfaces the same
 * project-local resolution targets (parity).
 *
 * <p>Default OFF. {@code resolveCall} keys on owner FQN + method name + descriptor:
 * <ul>
 *   <li>a project-local owner whose member matches ⇒ {@link MethodFacts} at {@code INFERRED} with
 *       symbol-solver provenance;</li>
 *   <li>an owner that is NOT a project-local type (the resolution is satisfied only by host/JDK
 *       reflection) ⇒ a {@code java.parse.symbol-solver.runtime-jdk-only} INFO diagnostic + facts whose
 *       provenance note records {@code runtime-jdk-only} (FR-010b);</li>
 *   <li>no member match ⇒ empty (FR-017).</li>
 * </ul>
 * Type facts are not contributed by this lane (the call lane resolves methods/constructors), so
 * {@code resolveType} returns empty.
 *
 * <p><b>Wiring status (241):</b> this adapter is the validated SPI seam (unit-tested), but the LIVE opt-in
 * symbol-solver lane in {@link JavaCallLinkExtractor} does not yet route through it — so in 241 the
 * {@code runtime-jdk-only} diagnostic is exercised by tests, not emitted into the manifest in a real run.
 * Routing the live lane through this adapter is DEFERRED to the symbol-solver SPI-integration follow-up
 * (consistent with D10). The adapter is off by default, so no production behavior depends on it here.
 */
final class SymbolSolverEnricher implements JavaSemanticEnricher {

    private final JavaCallProjectIndex index;
    private final Consumer<Diagnostic> diagnosticSink;
    private final String generationId;

    SymbolSolverEnricher(JavaCallProjectIndex index, Consumer<Diagnostic> diagnosticSink, String generationId) {
        this.index = index;
        this.diagnosticSink = diagnosticSink == null ? d -> { } : diagnosticSink;
        this.generationId = generationId == null || generationId.isBlank() ? "artifacts-1" : generationId;
    }

    @Override
    public EnricherId id() {
        return EnricherId.SYMBOL_SOLVER;
    }

    @Override
    public boolean isAvailable(EnricherContext context) {
        // The lane is opt-in (default OFF); availability is decided by the caller constructing this
        // enricher at all. Once constructed it can always answer queries against the project index.
        return true;
    }

    @Override
    public Optional<TypeFacts> resolveType(TypeQuery query) {
        return Optional.empty();
    }

    @Override
    public Optional<MethodFacts> resolveCall(CallQuery query) {
        Optional<Artifact> ownerType = index.type(query.ownerFqn());
        if (ownerType.isEmpty()) {
            // The owner is not a project-local type: the existing lane resolves such calls only through
            // the running JDK's ReflectionTypeSolver. Surface that honestly (FR-010b).
            diagnosticSink.accept(new Diagnostic(JavaParseDiagnosticCodes.SYMBOL_SOLVER_RUNTIME_JDK_ONLY,
                    DiagnosticSeverity.INFO,
                    "Symbol-solver resolution for " + query.ownerFqn() + "#" + query.methodName()
                            + " was satisfied only by host-JDK reflection.", List.of(), query.ownerFqn(),
                    List.of(), "No project artifact backs this target; treated as external.",
                    generationId, JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("target", query.ownerFqn() + "#" + query.methodName())));
            return Optional.of(new MethodFacts(query.ownerFqn(), query.descriptor(),
                    EnricherProvenance.symbolSolver("runtime-jdk-only"), Confidence.INFERRED));
        }
        Optional<Artifact> member = pickMember(query);
        if (member.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new MethodFacts(query.ownerFqn(), query.descriptor(),
                EnricherProvenance.symbolSolver(null), Confidence.INFERRED));
    }

    /**
     * Select the project member for the call using the SAME index lookups the AST lane uses
     * ({@link JavaCallProjectIndex#methodCandidates}, arity from the descriptor). A unique arity match
     * resolves; a zero/ambiguous match yields empty (FR-017), mirroring the AST lane's determinism.
     */
    private Optional<Artifact> pickMember(CallQuery query) {
        List<Artifact> candidates = index.methodCandidates(query.ownerFqn(), query.methodName());
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        int arity = arity(query.descriptor());
        List<Artifact> byArity = candidates.stream()
                .filter(c -> JavaCallProjectIndex.parameterCount(c) == arity)
                .toList();
        if (byArity.size() == 1) {
            return Optional.of(byArity.get(0));
        }
        return candidates.size() == 1 ? Optional.of(candidates.get(0)) : Optional.empty();
    }

    /** The argument count encoded in the descriptor (comma-joined param types; blank ⇒ 0). */
    private static int arity(String descriptor) {
        if (descriptor == null || descriptor.isBlank()) {
            return 0;
        }
        return descriptor.split(",", -1).length;
    }
}
