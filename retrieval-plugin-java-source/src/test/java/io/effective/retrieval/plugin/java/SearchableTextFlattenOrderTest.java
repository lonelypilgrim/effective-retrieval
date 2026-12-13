package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 205: pins the deterministic flatten order of the four per-JVM-salted {@code Map.of}
 * maps that feed the indexed {@code searchableText} string ({@link SearchableText#indexed}).
 * Every assertion targets an EXACT ordered token sub-sequence (a contiguous substring that
 * encodes the pinned order) rather than the whole {@code searchableText}, so the tests catch a
 * salted reorder without over-pinning unrelated id/package/source-root tokens (pre-impl critique
 * I3). The expected orders are the sorted-by-stringified-key value emission documented in
 * data-model.md E3.
 */
class SearchableTextFlattenOrderTest {

    /**
     * annotationValues {@code {annotation, member, value}} → emitted order annotation, member,
     * value. A {@code public class} with a single-member {@code @Service("jwtAdminDetailsService")}
     * reproduces the exact shopizer row-025 region, so this case is ALSO the mechanical oracle
     * for the 025.json golden re-baseline (research.md D5).
     */
    @Test
    void annotationValuesTripleIsPinnedAnnotationMemberValue(@TempDir Path project) throws IOException {
        String searchable = classSearchableText(project, """
                package admin;

                @Service("jwtAdminDetailsService")
                public class JwtAdmin {
                }
                """, "java.class:admin.JwtAdmin");

        // Sorted [annotation, member, value]; the leading annotations-list token `Service`
        // (emitted before annotationValues per JDAF baseFields) stays first → two adjacent
        // `Service` tokens. This is byte-identical to the corrected 025.json region.
        assertThat(searchable).contains("public public Service Service value \"jwtAdminDetailsService\"");
        // The pre-fix salted order MUST be gone.
        assertThat(searchable).doesNotContain("Service \"jwtAdminDetailsService\" value");
    }

    /**
     * A multi-member (Normal) annotation: each {annotation, member, value} map is pinned, and the
     * two maps keep their source-pair list order.
     */
    @Test
    void normalAnnotationMembersArePinnedPerMap(@TempDir Path project) throws IOException {
        String searchable = classSearchableText(project, """
                package web;

                @RequestMapping(value = "/x", method = RequestMethod.GET)
                public class Endpoint {
                }
                """, "java.class:web.Endpoint");

        assertThat(searchable).contains("RequestMapping value \"/x\"");
        assertThat(searchable).contains("RequestMapping method RequestMethod.GET");
    }

    /**
     * typeParameters {@code {name, bounds}} → emitted order bounds, name (sorted key). The bounds
     * list keeps its declared order.
     */
    @Test
    void typeParameterBoundsPrecedeName(@TempDir Path project) throws IOException {
        String searchable = classSearchableText(project, """
                package generic;

                public class Box<T extends Comparable & Serializable> {
                }
                """, "java.class:generic.Box");

        assertThat(searchable).contains("Comparable Serializable T");
    }

    /**
     * parameters {@code {name, type, modifiers, annotations, varargs}} → emitted order
     * annotations, modifiers, name, type, varargs (sorted key), on the method artifact.
     */
    @Test
    void methodParametersArePinnedSortedKeyOrder(@TempDir Path project) throws IOException {
        String searchable = methodSearchableText(project, """
                package svc;

                public class Worker {
                    public void run(@Nullable final String a, int... b) {
                    }
                }
                """, "java.method:svc.Worker#run(String,int...)");

        // param a: annotations[Nullable], modifiers[final], name a, type String, varargs false
        assertThat(searchable).contains("Nullable final a String false");
        // param b: annotations[], modifiers[], name b, type int, varargs true
        assertThat(searchable).contains("b int true");
    }

    /**
     * importMap {@code {normal, static, wildcard}} → emitted order normal, static, wildcard
     * (sorted key). This is the latent fourth salted site (FR-005); the existing fixture at
     * {@code JavaSourceExtractorComprehensiveContractTest:216-238} exercises all three groups but
     * only with order-independent assertions — this case adds the missing ORDER assertion.
     */
    @Test
    void importGroupsArePinnedNormalStaticWildcard(@TempDir Path project) throws IOException {
        String searchable = classSearchableText(project, """
                package imp;

                import java.util.List;
                import static java.util.Collections.emptyList;
                import java.util.*;

                public class Importer {
                }
                """, "java.class:imp.Importer");

        // normal (java.util.List), then static (java.util.Collections.emptyList), then wildcard (java.util.*)
        assertThat(searchable).contains("java.util.List java.util.Collections.emptyList java.util.*");
    }

    /**
     * Secondary check only (FR-012): a single test JVM has one hash salt, so an
     * extract-twice-and-compare is GREEN even with the bug — it cannot be the primary oracle.
     * It guards against a future change that reintroduces intra-run nondeterminism.
     */
    @Test
    void repeatedExtractionIsByteIdentical(@TempDir Path project) throws IOException {
        String source = """
                package admin;

                @Service("jwtAdminDetailsService")
                public class JwtAdmin<T extends Comparable & Serializable> {
                    public void run(@Nullable final String a, int... b) {
                    }
                }
                """;
        String first = classSearchableText(project, source, "java.class:admin.JwtAdmin");
        String second = classSearchableText(project.resolve("again"), source, "java.class:admin.JwtAdmin");
        assertThat(second).isEqualTo(first);
    }

    // --- helpers (mirror JavaSourceExtractorTest) ---

    private String classSearchableText(Path project, String source, String artifactId) throws IOException {
        return searchableText(project, source, artifactId);
    }

    private String methodSearchableText(Path project, String source, String artifactId) throws IOException {
        return searchableText(project, source, artifactId);
    }

    private String searchableText(Path project, String source, String artifactId) throws IOException {
        Path sourceRoot = project.resolve("src");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("Source.java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of(), List.of(), Map.of("java", List.of("src")), "hash");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile).artifacts();
        Artifact found = artifacts.stream()
                .filter(artifact -> artifact.id().equals(artifactId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + artifactId));
        return SearchableText.indexed(found);
    }
}
