package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.SimpleName;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 367 — FR-012 / SC-007, the three decidable boundary conditions, plus R-1's own oracle.
 *
 * <p><b>These are source-level checks and that is deliberate.</b> R-2's general clause "or any other
 * foreign endpoint-kind literal" is withdrawn as undecidable: checking it needs a denylist of foreign
 * kinds, which is the closed-set defect R-2 forbids, and two of ER's four route producers take their
 * kind from a per-project {@code retrieval-profile.yml} so the set is not even enumerable. FR-012's
 * condition (iii) — {@code T-bound-3} below — is what generalises: it holds for a fifth producer nobody
 * has written yet.
 *
 * <p>Cells: {@code T-bound-1} <b>pins</b> (no {@code jaxrs.endpoint} literal), {@code T-bound-3}
 * <b>drives</b> (the selection expression tests no kind), {@code T-bound-4} <b>pins</b> (R-1: there is
 * exactly one rendezvous and this is the exact set of files that names the field).
 */
class SpringHttpInvokesBoundaryTest {

    private static final Path MODULE_MAIN = Path.of("src/main/java");
    private static final Path EXTRACTOR = MODULE_MAIN.resolve(
            "io/effective/retrieval/plugin/spring/SpringHttpInvokesLinkExtractor.java");

    // ===== T-bound-1 (pins): FR-012 (i) / SC-007 (i) =====

    /**
     * T-bound-1 — <b>pins</b>. No production source in this module contains the literal
     * {@code jaxrs.endpoint}. A two-kind allowlist is the defect the roadmap row names, one entry
     * longer, and this is the cheapest way it could arrive.
     *
     * <p>This is NOT R-1's check — {@code T-bound-4} is. The two ids used to be the same and the
     * oracles are different: this one forbids a foreign kind literal here, that one pins the population
     * of files that read the join field anywhere in the tree.
     */
    @Test
    void tBound1_noJaxrsEndpointLiteralInThisModulesProductionSources() throws IOException {
        List<Path> sources = productionSources(MODULE_MAIN).toList();
        // Anti-vacuity: an empty scan would make the emptiness below true by construction.
        assertThat(sources).extracting(path -> path.getFileName().toString())
                .contains("SpringHttpInvokesLinkExtractor.java", "SpringEndpointArtifactExtractor.java");

        List<Path> offenders = sources.stream()
                .filter(SpringHttpInvokesBoundaryTest::containsJaxrsEndpointLiteral)
                .toList();

        assertThat(offenders).isEmpty();
    }

    // ===== T-bound-3 (drives): FR-012 (iii) / SC-007 (iii) =====

    /**
     * T-bound-3 — <b>drives</b>. The candidate-selection expression is the INITIALIZER of the
     * {@code endpoints} local in {@code extractLinks}, and it must contain no reference to a kind.
     *
     * <p><b>The scope is the initializer, not the method and not the class, and that is load-bearing.</b>
     * W4 legitimately introduces {@code endpoint.kind()} in {@code link(...)} and {@code ambiguous(...)}
     * — FR-004 REQUIRES it — so a check written over {@code extractLinks} as a whole, or over the file,
     * would forbid what the same feature mandates and would be deleted by the first person it
     * inconveniences.
     */
    @Test
    void tBound3_theSelectionExpressionContainsNoKindIdentifier() throws IOException {
        Expression selection = selectionExpression();

        List<String> kindReferences = selection.findAll(SimpleName.class).stream()
                .map(SimpleName::asString)
                .filter("kind"::equals)
                .toList();

        assertThat(kindReferences)
                .as("FR-012(iii): no finite kind allowlist can satisfy a predicate that never asks for a "
                        + "kind. Selection expression was: %s", selection)
                .isEmpty();
    }

    /**
     * T-bound-3, clause (ii) — the "kind test moved one call deeper" hole. A predicate that delegates to
     * {@code SpringHttpInvokesLinkExtractor.isEndpoint(artifact)} or to a new module type would satisfy
     * clause (i) while testing the kind one frame down, so the selection expression is additionally
     * pinned to name exactly one type declared in this module and to call exactly one method on it.
     */
    @Test
    void tBound3_theSelectionExpressionCallsOnlyStringListFieldOnSpringBeanIndex() throws IOException {
        Expression selection = selectionExpression();
        Set<String> moduleTypes = moduleDeclaredTypeSimpleNames();
        assertThat(moduleTypes).contains("SpringBeanIndex", "SpringEndpointArtifactExtractor");

        Set<String> namedModuleTypes = new TreeSet<>(selection.findAll(NameExpr.class).stream()
                .map(name -> name.getNameAsString())
                .filter(moduleTypes::contains)
                .toList());
        Set<String> callsOnSpringBeanIndex = new TreeSet<>(selection.findAll(MethodCallExpr.class).stream()
                .filter(call -> call.getScope()
                        .filter(scope -> scope instanceof NameExpr named
                                && "SpringBeanIndex".equals(named.getNameAsString()))
                        .isPresent())
                .map(MethodCallExpr::getNameAsString)
                .toList());
        List<String> unqualifiedCalls = selection.findAll(MethodCallExpr.class).stream()
                .filter(call -> call.getScope().isEmpty())
                .map(MethodCallExpr::getNameAsString)
                .toList();

        assertThat(namedModuleTypes)
                .as("the selection may name exactly one type declared in this module, and it is the "
                        + "accessor the MATCH predicate already reads through (FR-001: selection and "
                        + "matching cannot drift). Selection expression was: %s", selection)
                .containsExactly("SpringBeanIndex");
        assertThat(callsOnSpringBeanIndex).containsExactly("stringListField");
        assertThat(unqualifiedCalls)
                .as("an unqualified call is a call on this extractor itself — the one-call-deeper hole")
                .isEmpty();
    }

    // ===== T-bound-4 (pins): R-1 / TQ-007 — its own oracle, NOT T-bound-1's =====

    /**
     * T-bound-4 — <b>pins</b> R-1: the client-to-endpoint rendezvous is owned here. The oracle is an
     * EXACT-SET assertion over the QUOTED LITERAL {@code "urlPatterns"} across every production source in
     * the repository: fourteen sites in twelve files, four of them in this module (a writer, a
     * {@code summarize} display, THE join and — feature 522 — the native Feign request-line join, a separate
     * verb-checked contract over the same kind-agnostic population), and the eight files outside it are the
     * OTHER three of the four route writers, the three plugin/renderer {@code summarize} displays, the one
     * generic read model and the cluster-state structural validator. The JAX-RS display plugin also
     * projects its own route fields for embedding (#629). Four plus eight is twelve — the counts
     * are stated so a future edit to the set cannot leave the prose behind.
     *
     * <p><b>The quoted literal, never the bare identifier.</b> The identifier also names locals and
     * record components in the cluster pipeline, in {@code web-xml} and in {@code UrlSpecificityMatcher};
     * a bare-identifier scan pins unrelated files and rots on the first refactor. A NINTH
     * outside consumer fails this test, which is the point: a copied join cannot land silently.
     */
    @Test
    void tBound4_theQuotedUrlPatternsLiteralAppearsInExactlyTheKnownProductionFiles() throws IOException {
        Path repoRoot = repositoryRoot();
        List<Path> holders = repositoryProductionSources(repoRoot)
                .filter(SpringHttpInvokesBoundaryTest::containsUrlPatternsLiteral)
                .sorted()
                .toList();

        List<String> relative = holders.stream()
                .map(path -> repoRoot.relativize(path).toString().replace('\\', '/'))
                .toList();

        assertThat(relative).containsExactlyInAnyOrder(
                // the four route WRITERS
                "retrieval-plugin-spring-beans/src/main/java/io/effective/retrieval/plugin/spring/"
                        + "SpringEndpointArtifactExtractor.java",
                "retrieval-plugin-jaxrs/src/main/java/io/effective/retrieval/plugin/jaxrs/"
                        + "JaxrsEndpointArtifactExtractor.java",
                "retrieval-plugin-entrypoint-xml/src/main/java/io/effective/retrieval/plugin/entrypointxml/"
                        + "EntrypointXmlArtifactExtractor.java",
                "retrieval-plugin-annotation-entrypoint/src/main/java/io/effective/retrieval/plugin/"
                        + "annotationentrypoint/AnnotationEntrypointArtifactExtractor.java",
                // the display-only `summarize` sites
                "retrieval-plugin-spring-beans/src/main/java/io/effective/retrieval/plugin/spring/"
                        + "SpringBeansRetrievalPlugin.java",
                "retrieval-plugin-jaxrs/src/main/java/io/effective/retrieval/plugin/jaxrs/"
                        + "JaxrsRetrievalPlugin.java",
                "retrieval-plugin-annotation-entrypoint/src/main/java/io/effective/retrieval/plugin/"
                        + "annotationentrypoint/AnnotationEntrypointRetrievalPlugin.java",
                "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/render/ClusterPacketRenderer.java",
                // the one pre-existing generic READ — a read model, not a link extractor
                "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/trace/"
                        + "EntrypointTraceReadModel.java",
                // Feature429 validates the existing serialized cluster collection; it performs no join.
                "retrieval-cluster-core/src/main/java/io/effective/retrieval/cluster/core/ClusterStateCodec.java",
                // THE join
                "retrieval-plugin-spring-beans/src/main/java/io/effective/retrieval/plugin/spring/"
                        + "SpringHttpInvokesLinkExtractor.java",
                // Feature 522: the native Feign @RequestLine join (normalised paths, verb-checked), landed
                // visibly here rather than through a shared constant that would hide a second reader
                "retrieval-plugin-spring-beans/src/main/java/io/effective/retrieval/plugin/spring/"
                        + "FeignRequestLineLinkExtractor.java");
        assertThat(occurrenceCount(holders))
                .as("fourteen sites in twelve files; EntrypointTraceReadModel and JaxrsRetrievalPlugin each carry two")
                .isEqualTo(14);
    }

    // ===== harness =====

    /**
     * The initializer of the {@code endpoints} local declared in {@code extractLinks} — the candidate
     * selection expression FR-012(iii) binds, resolved structurally so a reformatting cannot move it.
     */
    private static Expression selectionExpression() throws IOException {
        // BLEEDING_EDGE, not the default: the extractor uses instanceof patterns, and the default
        // language level rejects them with a ParseProblemException that reads like a test failure.
        CompilationUnit unit = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
                .parse(EXTRACTOR)
                .getResult()
                .orElseThrow(() -> new AssertionError("could not parse " + EXTRACTOR));
        MethodDeclaration extractLinks = unit.findAll(MethodDeclaration.class).stream()
                .filter(method -> "extractLinks".equals(method.getNameAsString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("extractLinks not found in " + EXTRACTOR));
        VariableDeclarator endpoints = extractLinks.findAll(VariableDeclarator.class).stream()
                .filter(variable -> "endpoints".equals(variable.getNameAsString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the `endpoints` local is gone from extractLinks; "
                        + "FR-012(iii) binds the candidate-selection expression and this test can no "
                        + "longer find it — re-point it rather than deleting it"));
        return endpoints.getInitializer()
                .orElseThrow(() -> new AssertionError("`endpoints` has no initializer"));
    }

    /** Every top-level type simple name declared in this module's production sources. */
    private static Set<String> moduleDeclaredTypeSimpleNames() throws IOException {
        return new TreeSet<>(productionSources(MODULE_MAIN)
                .map(path -> path.getFileName().toString().replace(".java", ""))
                .toList());
    }

    private static Stream<Path> productionSources(Path root) throws IOException {
        assertThat(root).exists();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(path -> path.getFileName().toString().endsWith(".java")).toList().stream();
        }
    }

    /**
     * The repository root, located by walking up from this module's working directory until a directory
     * holding both this module and {@code retrieval-plugin-jaxrs} is found. Surefire runs with the module
     * directory as its working directory; deriving the root rather than hardcoding {@code ".."} keeps the
     * check working if the module is ever nested.
     */
    private static Path repositoryRoot() {
        Path candidate = Path.of("").toAbsolutePath();
        while (candidate != null) {
            if (Files.isDirectory(candidate.resolve("retrieval-plugin-spring-beans"))
                    && Files.isDirectory(candidate.resolve("retrieval-plugin-jaxrs"))) {
                return candidate;
            }
            candidate = candidate.getParent();
        }
        throw new AssertionError("repository root not found from " + Path.of("").toAbsolutePath());
    }

    /** Every {@code <module>/src/main/java} source in the repository, excluding scratch worktrees. */
    private static Stream<Path> repositoryProductionSources(Path repoRoot) throws IOException {
        try (Stream<Path> modules = Files.list(repoRoot)) {
            List<Path> roots = modules
                    .filter(Files::isDirectory)
                    .filter(dir -> !dir.getFileName().toString().startsWith("."))
                    .map(dir -> dir.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
            List<Path> sources = new java.util.ArrayList<>();
            for (Path root : roots) {
                sources.addAll(productionSources(root).toList());
            }
            return sources.stream();
        }
    }

    private static boolean containsJaxrsEndpointLiteral(Path source) {
        return read(source).contains("jaxrs.endpoint");
    }

    private static boolean containsUrlPatternsLiteral(Path source) {
        return read(source).contains("\"urlPatterns\"");
    }

    private static int occurrenceCount(List<Path> sources) {
        int total = 0;
        for (Path source : sources) {
            String text = read(source);
            int from = 0;
            int at;
            while ((at = text.indexOf("\"urlPatterns\"", from)) >= 0) {
                total++;
                from = at + 1;
            }
        }
        return total;
    }

    private static String read(Path source) {
        try {
            return Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("unreadable production source " + source, e);
        }
    }
}
