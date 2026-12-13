package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-010/FR-017): the {@link SymbolSolverEnricher} member-selection branches NOT in
 * {@link SymbolSolverEnricherParityTest} — zero-arg resolution by empty descriptor, ambiguous
 * same-arity overload → empty (no fabrication), single-candidate fallback when arity does not match,
 * the always-empty {@code resolveType}/always-true {@code isAvailable} contract, and the null-sink
 * resilience on the runtime-jdk-only path.
 */
class SymbolSolverEnricherResolutionTest {

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of("target/**"), Map.of(),
                List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private void write(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/ss").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private SymbolSolverEnricher enricher(Path project, List<Diagnostic> sink) throws IOException {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project)).artifacts();
        return new SymbolSolverEnricher(JavaCallProjectIndex.from(artifacts), sink::add, "gen");
    }

    @Test
    void zeroArgMethodResolvesByEmptyDescriptor(@TempDir Path project) throws IOException {
        write(project, "Engine.java",
                "package com.ss; public class Engine { public void start(){} }\n");
        MethodFacts facts = enricher(project, new ArrayList<>())
                .resolveCall(new CallQuery("com.ss.Engine", "start", "")).orElseThrow();
        assertThat(facts.declaringTypeFqn()).isEqualTo("com.ss.Engine");
        assertThat(facts.descriptor()).isEmpty();
        assertThat(facts.provenance().origin()).isEqualTo("symbol-solver");
        assertThat(facts.provenance().note()).isEmpty();
    }

    @Test
    void ambiguousSameArityOverloadYieldsEmpty(@TempDir Path project) throws IOException {
        // Two one-arg overloads of the same name: arity alone cannot disambiguate and there is more than
        // one candidate, so the lane returns empty (FR-017, no fabricated target).
        write(project, "Printer.java", "package com.ss; public class Printer {\n"
                + " public void print(int x){}\n public void print(String s){}\n}\n");
        assertThat(enricher(project, new ArrayList<>())
                .resolveCall(new CallQuery("com.ss.Printer", "print", "int")))
                .isEmpty();
    }

    @Test
    void singleCandidateResolvesEvenWhenArityDoesNotMatch(@TempDir Path project) throws IOException {
        // Exactly one candidate by name: when no candidate matches the descriptor arity, the lane falls
        // back to the sole candidate (candidates.size()==1) rather than returning empty.
        write(project, "Single.java", "package com.ss; public class Single {\n"
                + " public int compute(int a, int b){return a+b;}\n}\n");
        MethodFacts facts = enricher(project, new ArrayList<>())
                .resolveCall(new CallQuery("com.ss.Single", "compute", "int")).orElseThrow();
        assertThat(facts.declaringTypeFqn()).isEqualTo("com.ss.Single");
    }

    @Test
    void resolveTypeIsAlwaysEmptyForTheSymbolSolverLane(@TempDir Path project) throws IOException {
        write(project, "Battery.java", "package com.ss; public class Battery {}\n");
        // The call lane resolves methods/constructors; it contributes NO type facts.
        assertThat(enricher(project, new ArrayList<>())
                .resolveType(new TypeQuery("com.ss.Battery"))).isEmpty();
    }

    @Test
    void isAvailableIsAlwaysTrueOnceConstructed(@TempDir Path project) throws IOException {
        write(project, "Battery.java", "package com.ss; public class Battery {}\n");
        // Availability is decided by the caller constructing it at all; once built it always answers.
        assertThat(enricher(project, new ArrayList<>()).isAvailable(null)).isTrue();
    }

    @Test
    void noCandidateOfThatNameOnProjectOwnerYieldsEmpty(@TempDir Path project) throws IOException {
        write(project, "Battery.java",
                "package com.ss; public class Battery { public int charge(){return 1;} }\n");
        // Project-local owner exists, but the named method does not => empty (distinct from external owner).
        assertThat(enricher(project, new ArrayList<>())
                .resolveCall(new CallQuery("com.ss.Battery", "discharge", "")))
                .isEmpty();
    }

    @Test
    void nullDiagnosticSinkDoesNotThrowOnRuntimeJdkOnlyPath(@TempDir Path project) throws IOException {
        write(project, "Battery.java", "package com.ss; public class Battery {}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project)).artifacts();
        // A null sink is replaced with a no-op; an external owner must not NPE while emitting the
        // runtime-jdk-only diagnostic, and still returns facts noted runtime-jdk-only.
        SymbolSolverEnricher adapter =
                new SymbolSolverEnricher(JavaCallProjectIndex.from(artifacts), null, null);
        Optional<MethodFacts> facts =
                assertThatCodeReturns(() -> adapter.resolveCall(new CallQuery("java.util.Map", "get", "Object")));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().provenance().note()).contains("runtime-jdk-only");
    }

    private static Optional<MethodFacts> assertThatCodeReturns(
            java.util.function.Supplier<Optional<MethodFacts>> call) {
        Optional<MethodFacts>[] holder = new Optional[] {Optional.empty()};
        assertThatCode(() -> holder[0] = call.get()).doesNotThrowAnyException();
        return holder[0];
    }
}
