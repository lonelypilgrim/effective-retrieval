package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T033 (FR-010/FR-010b): the {@link SymbolSolverEnricher} adapter resolves the SAME
 * project-local targets/confidence as the existing AST symbol-solver lane (parity, via the shared
 * {@link JavaCallProjectIndex}), and emits {@code java.parse.symbol-solver.runtime-jdk-only} when the
 * owner is satisfied only by host-JDK reflection.
 *
 * <p><b>Scope note (post-impl gate):</b> these tests exercise the SPI adapter <i>in isolation</i> — the
 * validated extensibility seam. Routing the LIVE opt-in call-link lane through this adapter (so the
 * {@code runtime-jdk-only} diagnostic reaches the manifest in a real run) is DEFERRED to the symbol-solver
 * SPI-integration follow-up, consistent with the decision (D10) not to rewire the package-private
 * symbol-solver internals in this feature. The adapter is off by default; the live lane's behavior is
 * unchanged.
 */
class SymbolSolverEnricherParityTest {

    private ProjectProfile profile(Path project, boolean symbolSolver) {
        Map<String, Object> settings = symbolSolver
                ? Map.of("java-source", Map.of("symbolSolver", true)) : Map.of();
        return new ProjectProfile("test", project, List.of(), List.of("target/**"), settings,
                List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private void writeFixture(Path project) throws IOException {
        String pkg = "com.example.ss";
        write(project, "Battery.java",
                "package " + pkg + ";\npublic class Battery { public int charge(){return 1;} }\n");
        write(project, "Calculator.java", "package " + pkg + ";\npublic class Calculator {\n"
                + " public int add(int a){return a;}\n public int add(int a,int b){return a+b;}\n}\n");
        write(project, "BatteryUser.java", "package " + pkg + ";\npublic class BatteryUser {\n"
                + " private final Battery battery = new Battery();\n"
                + " public int use(){ return battery.charge(); }\n}\n");
    }

    private void write(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/ss").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private List<Artifact> artifacts(Path project) throws IOException {
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile(project, false))
                .artifacts();
    }

    @Test
    void resolvesSameProjectLocalTargetAsAstLaneAtInferred(@TempDir Path project) throws IOException {
        writeFixture(project);
        List<Artifact> artifacts = artifacts(project);

        // The AST lane resolves BatteryUser#use()'s `battery.charge()` to Battery#charge() at INFERRED.
        List<Diagnostic> astDiagnostics = new ArrayList<>();
        LinkContext context = new LinkContext(profile(project, true), q -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        Link astLink = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> l.sourceId().endsWith("BatteryUser#use()"))
                .findFirst().orElseThrow();
        assertThat(astLink.targetId()).isEqualTo("java.method:com.example.ss.Battery#charge()");
        assertThat(astLink.confidence()).isEqualTo(Confidence.INFERRED);

        // The SPI adapter, keyed by owner FQN + method + descriptor, surfaces the SAME project-local
        // owner at the SAME confidence (parity), with symbol-solver provenance.
        SymbolSolverEnricher adapter = new SymbolSolverEnricher(JavaCallProjectIndex.from(artifacts),
                astDiagnostics::add, "gen");
        Optional<MethodFacts> facts = adapter.resolveCall(
                new CallQuery("com.example.ss.Battery", "charge", ""));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.example.ss.Battery");
        assertThat(facts.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(facts.orElseThrow().provenance().origin()).isEqualTo("symbol-solver");
        assertThat(facts.orElseThrow().provenance().note()).isEmpty();
    }

    @Test
    void overloadResolvesByDescriptorArity(@TempDir Path project) throws IOException {
        writeFixture(project);
        SymbolSolverEnricher adapter = new SymbolSolverEnricher(
                JavaCallProjectIndex.from(artifacts(project)), new ArrayList<Diagnostic>()::add, "gen");

        // Calculator.add has two overloads (arity 1 and 2). Resolution is arity-SENSITIVE: both existing
        // arities resolve to Calculator, but a non-existent arity (3) yields empty rather than fuzzily
        // matching an existing overload — proving genuine descriptor disambiguation, not name-only matching.
        Optional<MethodFacts> arity1 = adapter.resolveCall(new CallQuery("com.example.ss.Calculator", "add", "int"));
        Optional<MethodFacts> arity2 = adapter.resolveCall(new CallQuery("com.example.ss.Calculator", "add", "int,int"));
        assertThat(arity1).isPresent();
        assertThat(arity2).isPresent();
        assertThat(arity1.orElseThrow().declaringTypeFqn()).isEqualTo("com.example.ss.Calculator");
        assertThat(arity2.orElseThrow().declaringTypeFqn()).isEqualTo("com.example.ss.Calculator");
        assertThat(adapter.resolveCall(new CallQuery("com.example.ss.Calculator", "add", "int,int,int")))
                .as("no 3-arg add overload exists -> arity-sensitive resolution returns empty, not a fuzzy match")
                .isEmpty();
    }

    @Test
    void externalOwnerEmitsRuntimeJdkOnlyDiagnostic(@TempDir Path project) throws IOException {
        writeFixture(project);
        List<Diagnostic> sink = new ArrayList<>();
        SymbolSolverEnricher adapter = new SymbolSolverEnricher(
                JavaCallProjectIndex.from(artifacts(project)), sink::add, "gen");

        Optional<MethodFacts> facts = adapter.resolveCall(
                new CallQuery("java.util.List", "add", "Object"));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().provenance().note()).contains("runtime-jdk-only");
        List<Diagnostic> jdk = sink.stream()
                .filter(d -> JavaParseDiagnosticCodes.SYMBOL_SOLVER_RUNTIME_JDK_ONLY.equals(d.code()))
                .toList();
        assertThat(jdk).hasSize(1);
        assertThat(jdk.get(0).details()).containsKey("target");
    }

    @Test
    void noMemberMatchYieldsEmpty(@TempDir Path project) throws IOException {
        writeFixture(project);
        SymbolSolverEnricher adapter = new SymbolSolverEnricher(
                JavaCallProjectIndex.from(artifacts(project)), new ArrayList<Diagnostic>()::add, "gen");
        // Project-local owner, but no such method => empty (FR-017), no fabrication.
        assertThat(adapter.resolveCall(new CallQuery("com.example.ss.Battery", "noSuchMethod", "")))
                .isEmpty();
    }
}
