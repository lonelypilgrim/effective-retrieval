package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 273 (CG1) US3 — the ASM bytecode-confirmed inheritance path. Mirrors the
 * {@link CallSiteRetargetIntegrationTest} harness (compile a fixture to {@code target/classes}, share ONE
 * {@link ParseRunState} across the artifact + link extractors). The artifact extractor populates the
 * {@code enrichedSuperType}/{@code enrichedInterfaces} fields from bytecode; the inheritance extractor reads
 * them to disambiguate a source-unresolvable simple name to a PROJECT FQN.
 *
 * <p>CRITICAL invariant (topology-invariance, VERIFIED): ASM mints NO artifact for a bytecode-only type, so
 * a genuinely-external supertype always takes the honesty path even with ASM on (T031a). The bytecode path
 * mints an edge ONLY when the confirmed FQN is a real PROJECT artifact (T031/T032a).
 */
class JavaInheritanceBytecodeConfirmedTest {

    private ProjectProfile profile(Path root, String asmMode) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", asmMode))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-273");
    }

    private record Run(List<Link> links, LinkContext context) {
    }

    private Run run(Path project, Map<String, String> sources, boolean compile, String asmMode)
            throws IOException {
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            Path file = project.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue());
            files.add(file);
        }
        if (compile) {
            compile(project, files);
        }
        ProjectProfile profile = profile(project, asmMode);
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        // Build the ASM enricher exactly as JavaSourceRetrievalPlugin.artifactExtractors() does, so the class
        // artifacts gain the enrichedSuperType/enrichedInterfaces fields the inheritance extractor reads.
        io.effective.retrieval.javaparse.spi.EnricherContext enricherContext =
                new io.effective.retrieval.javaparse.spi.EnricherContext(project, profile, shared, d -> { });
        io.effective.retrieval.javaparse.JavaParseSettings parseSettings =
                io.effective.retrieval.javaparse.JavaParseSettings.from(profile, d -> { });
        io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher enricher =
                io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher.forRun(enricherContext, parseSettings);
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc, enricher).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> links = new JavaInheritanceLinkExtractor().extract(ctx);
        return new Run(links, ctx);
    }

    private static void compile(Path project, List<Path> sources) throws IOException {
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-d", out.toString()));
        sources.forEach(s -> args.add(s.toString()));
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }
    }

    private static List<Link> ofType(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).toList();
    }

    private static List<Diagnostic> diags(LinkContext ctx, String code) {
        return ctx.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    // A subtype whose superclass simple name `Base` is AMBIGUOUS to the (conservative) source resolver: Sub
    // lives in package p1 (so p1.Base is same-package) AND wildcard-imports p2 (so p2.Base is also a
    // candidate). The source resolver sees TWO reachable candidates and refuses (never guesses). javac
    // applies same-package precedence and compiles `extends Base` to p1.Base, so bytecode confirms p1.Base —
    // and a PROJECT artifact exists for it → the edge mints INFERRED / bytecode-confirmed.
    private Map<String, String> ambiguousButBytecodeConfirmable() {
        return new java.util.LinkedHashMap<>(Map.of(
                "src/main/java/p1/Base.java", "package p1;\npublic class Base { public void hook() {} }\n",
                "src/main/java/p2/Base.java", "package p2;\npublic class Base {}\n",
                "src/main/java/p1/Sub.java",
                "package p1;\nimport p2.*;\npublic class Sub extends Base {}\n"));
    }

    @Test
    void bytecodeConfirmsAmbiguousSupertypeToProjectFqn(@TempDir Path project) throws IOException {
        Run run = run(project, ambiguousButBytecodeConfirmable(), true, "on");

        List<Link> e = ofType(run.links(), "extends");
        assertThat(e).extracting(Link::id).containsExactly(
                "java.class:p1.Sub:extends:java.class:p1.Base");
        Link edge = e.get(0);
        assertThat(edge.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(edge.fields()).containsEntry("provenance", "bytecode-confirmed");
    }

    @Test
    void bytecodeConfirmedEdgeIsObservablyDistinctFromSourceDerived(@TempDir Path project) throws IOException {
        // Add a plain source-derived edge alongside the bytecode-confirmed one; assert they differ in BOTH
        // confidence and provenance.
        Map<String, String> sources = ambiguousButBytecodeConfirmable();
        sources.put("src/main/java/p1/Plain.java", "package p1;\npublic class Plain extends Sub {}\n");
        Run run = run(project, sources, true, "on");

        Link confirmed = ofType(run.links(), "extends").stream()
                .filter(l -> l.targetId().equals("java.class:p1.Base")).findFirst().orElseThrow();
        Link source = ofType(run.links(), "extends").stream()
                .filter(l -> l.targetId().equals("java.class:p1.Sub")).findFirst().orElseThrow();
        assertThat(confirmed.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(confirmed.fields()).containsEntry("provenance", "bytecode-confirmed");
        assertThat(source.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(source.fields()).containsEntry("provenance", "source-derived");
    }

    @Test
    void genuinelyExternalSupertypeTakesHonestyPathEvenWithAsmOn(@TempDir Path project) throws IOException {
        // ASM confirms java.util.AbstractList's FQN, but there is NO project artifact for it → zero edges +
        // exactly one diagnostic (topology-invariance: bytecode confirmation never licenses a dangling edge).
        Run run = run(project, Map.of("src/main/java/com/acme/Impl.java",
                "package com.acme;\nimport java.util.AbstractList;\n"
                        + "public abstract class Impl extends AbstractList<String> {}\n"), true, "on");

        assertThat(ofType(run.links(), "extends")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(1);
    }

    @Test
    void projectTypeWithUnmaterializedMethodTableTypeEdgePresentOverrideDropped(@TempDir Path project)
            throws IOException {
        // BaseWithArtifact IS a project java.class but declares no method matching Impl#m(); Impl#m() carries
        // @Override → zero overrides edge + exactly one override-target-unresolved, AND the type-level extends
        // edge IS present (SC-010 type half must not regress). A sibling non-@Override method yields NO
        // diagnostic (anti-cardinality). NOT compiled — @Override on a non-override is parseable but not
        // javac-valid, and this case exercises the SOURCE-side FR-018 honesty path (no bytecode needed).
        Run run = run(project, Map.of(
                "src/main/java/com/acme/BaseWithArtifact.java",
                "package com.acme;\npublic class BaseWithArtifact {}\n",
                "src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl extends BaseWithArtifact {\n"
                        + "    @Override public void m() {}\n    public void sibling() {}\n}\n"), false, "off");

        assertThat(ofType(run.links(), "overrides")).isEmpty();
        assertThat(ofType(run.links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:com.acme.Impl:extends:java.class:com.acme.BaseWithArtifact");
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.OVERRIDE_TARGET_UNRESOLVED)).hasSize(1);
    }

    @Test
    void overrideThroughBytecodeDisambiguatedSupertype(@TempDir Path project) throws IOException {
        // The supertype FQN is known only via bytecode (ambiguous source simple name) AND its super method IS
        // a materialized project java.method; the subtype carries @Override → exactly one overrides edge,
        // proving the override walk uses the SAME shared resolver (incl. the bytecode branch).
        Map<String, String> sources = new java.util.LinkedHashMap<>(Map.of(
                "src/main/java/p1/Base.java", "package p1;\npublic class Base { public void hook() {} }\n",
                "src/main/java/p2/Base.java", "package p2;\npublic class Base {}\n",
                "src/main/java/p1/Sub.java",
                "package p1;\nimport p2.*;\n"
                        + "public class Sub extends Base {\n    @Override public void hook() {}\n}\n"));
        Run run = run(project, sources, true, "on");

        assertThat(ofType(run.links(), "overrides")).extracting(Link::id).containsExactly(
                "java.method:p1.Sub#hook():overrides:java.method:p1.Base#hook()");
    }

    @Test
    void bytecodeConfirmsAmbiguousInterfaceToProjectFqn(@TempDir Path project) throws IOException {
        // The implements-side mirror of bytecodeConfirmsAmbiguousSupertypeToProjectFqn.
        Map<String, String> sources = new java.util.LinkedHashMap<>(Map.of(
                "src/main/java/p1/Iface.java", "package p1;\npublic interface Iface {}\n",
                "src/main/java/p2/Iface.java", "package p2;\npublic interface Iface {}\n",
                "src/main/java/p1/Impl.java",
                "package p1;\nimport p2.*;\npublic class Impl implements Iface {}\n"));
        Run run = run(project, sources, true, "on");

        List<Link> i = ofType(run.links(), "implements");
        assertThat(i).extracting(Link::id).containsExactly(
                "java.class:p1.Impl:implements:java.interface:p1.Iface");
        assertThat(i.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(i.get(0).fields()).containsEntry("provenance", "bytecode-confirmed");
    }

    @Test
    void asmInactiveExternalSupertypeYieldsZeroEdgesPlusDiagnostic(@TempDir Path project) throws IOException {
        // Control: same external-supertype fixture with ASM off → source-only → zero edges + diagnostic.
        // SomeExternalBase has no project artifact and won't javac-compile, so this is NOT compiled (the
        // case is purely about the ASM-off source-only fallback).
        Run run = run(project, Map.of("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl extends SomeExternalBase {}\n"), false, "off");

        assertThat(ofType(run.links(), "extends")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(1);
    }

    @Test
    void sourceResolvableSupertypeStaysSourceDerivedEvenWithAsmActive(@TempDir Path project)
            throws IOException {
        // ASM is active, but the supertype resolves cleanly FROM SOURCE (unambiguous same-package) → the
        // source branch wins and the edge is EXACT / source-derived (the bytecode branch only RESCUES
        // source misses; it never re-labels a source-resolved edge).
        Run run = run(project, Map.of(
                "src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n",
                "src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n"), true, "on");

        Link e = ofType(run.links(), "extends").stream()
                .filter(l -> l.id().equals("java.class:com.acme.B:extends:java.class:com.acme.A"))
                .findFirst().orElseThrow();
        assertThat(e.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(e.fields()).containsEntry("provenance", "source-derived");
    }

    @Test
    void bytecodeConfirmedEdgeIsByteIdenticalAcrossRuns(@TempDir Path a, @TempDir Path b) throws IOException {
        // Determinism: the bytecode-confirmed edge set (id|confidence|provenance) is identical across two
        // independent compiled runs of the same project.
        java.util.function.Function<List<Link>, List<String>> projection = links -> links.stream()
                .map(l -> l.id() + "|" + l.confidence() + "|" + l.fields().get("provenance"))
                .sorted().toList();
        List<String> first = projection.apply(run(a, ambiguousButBytecodeConfirmable(), true, "on").links());
        List<String> second = projection.apply(run(b, ambiguousButBytecodeConfirmable(), true, "on").links());
        assertThat(first).isNotEmpty().isEqualTo(second);
    }
}
