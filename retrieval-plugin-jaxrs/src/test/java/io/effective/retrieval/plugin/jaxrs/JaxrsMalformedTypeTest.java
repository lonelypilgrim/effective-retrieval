package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 (FR-023) — containment is PER TYPE, not per file.
 *
 * <p>The distinction is the whole requirement. A per-file {@code catch} would discard every sibling
 * type in the file along with the one that failed, which is a silent-loss shape: the routes vanish
 * and the count simply reads lower. `JaxrsQualification` therefore wraps each type individually, and
 * these tests pin that the siblings survive.
 *
 * <p>This class exists because completion was derived from the paths `tasks.md` cites rather than
 * from memory, and that derivation found the FR-023 per-TYPE case had no test — only the per-FILE
 * case did. Feature 349 lost two whole deliverables to exactly this gap.
 */
class JaxrsMalformedTypeTest {

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private List<Artifact> mint(String source) {
        return extractor.extractUnit(StaticJavaParser.parse(source), "src/main/java/R.java",
                "gen-1", diagnostics);
    }

    @Test
    @DisplayName("several resource types in one file all survive the traversal")
    void severalResourceTypesInOneFileAllSurvive() {
        // NOTE what this does and does not establish. Nothing here throws, so the FR-023
        // `catch (RuntimeException)` is never entered and this test stays green with that catch
        // deleted. It pins the traversal, not the containment — and NOTHING in this feature pins the
        // containment, because no input reaches it. See `sabotage-log.md`, which records FR-023 as
        // unfalsifiable rather than as passing.
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/first")
                class First { @GET String list() { return null; } }
                @Path("/second")
                class Second { @GET String list() { return null; } }
                @Path("/third")
                class Third { @GET String list() { return null; } }
                """);

        assertThat(endpoints).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactlyInAnyOrder(List.of("/first"), List.of("/second"), List.of("/third"));
    }

    @Test
    @DisplayName("FR-023 — a nested type and its enclosing type are both reached")
    void aNestedTypeAndItsEnclosingTypeAreBothReached() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/outer")
                class Outer {
                    @GET String list() { return null; }
                    @Path("/inner")
                    static class Inner { @GET String read() { return null; } }
                }
                """);

        assertThat(endpoints).extracting(a -> a.fields().get("handlerType"))
                .containsExactlyInAnyOrder("acme.Outer", "acme.Outer.Inner");
    }

    @Test
    @DisplayName("an @interface sibling is skipped by the TRAVERSAL, and takes no resource with it")
    void anAnnotationDeclarationSiblingIsSkippedByTheTraversal() {
        // Precisely: an `@interface` parses as an AnnotationDeclaration, which is NOT a
        // ClassOrInterfaceDeclaration, so `findAll(ClassOrInterfaceDeclaration.class)` never yields
        // it and `qualifyType` never sees it. An earlier draft carried an `isAnnotationDeclaration()`
        // guard inside `qualifyType` that could not fire — dead code reading as protection. What
        // matters to a caller is only that the sibling class survives.
        List<Artifact> endpoints = mint("""
                package acme;
                @interface Marker {}
                @Path("/kept")
                class Kept { @GET String list() { return null; } }
                """);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.getFirst().fields().get("urlPatterns")).isEqualTo(List.of("/kept"));
    }

    @Test
    @DisplayName("FR-023 — a @RegisterRestClient exclusion does not take its siblings with it")
    void aRegisterRestClientExclusionDoesNotTakeItsSiblings() {
        List<Artifact> endpoints = mint("""
                package acme;
                @RegisterRestClient @Path("/remote")
                interface Remote { @GET String fetch(); }
                @Path("/server")
                class Server { @GET String list() { return null; } }
                """);

        // FR-016 excludes one type; the other must be unaffected. An exclusion implemented as an
        // early return from the FILE loop rather than the TYPE loop would drop both.
        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.getFirst().fields().get("handlerType")).isEqualTo("acme.Server");
    }

    @Test
    @DisplayName("an UNUSUAL annotation shape does not lose its siblings")
    void anUnusualAnnotationShapeDoesNotLoseItsSiblings() {
        // **This test does NOT exercise the FR-023 catch, and an earlier version of this comment
        // claimed it did.** `@Path(@Nested("/weird"))` is classified `NotDerivable` and throws
        // nothing; a reviewer proved the point by deleting the containment entirely and watching the
        // module's tests stay green. FR-023 is recorded in `sabotage-log.md` as UNFALSIFIABLE —
        // twelve hostile compilation units probed there (eight, plus four more by the fourth
        // review); none threw, because JavaParser error-recovers — and this test does
        // not change that. What it pins is the property a caller depends on: an unusual shape in one
        // type never takes its siblings with it.
        List<Artifact> endpoints = mint("""
                package acme;
                @Path(@Nested("/weird"))
                class Odd { @GET String list() { return null; } }
                @Path("/normal")
                class Normal { @GET String list() { return null; } }
                """);

        // `Normal` must be present regardless of what `Odd` did — which is the guarantee a caller
        // actually relies on, whether or not any code path throws to get there.
        assertThat(endpoints).extracting(a -> a.fields().get("handlerType")).contains("acme.Normal");
    }

    @Test
    @DisplayName("a file whose types are ALL non-resources yields nothing and no diagnostic")
    void aFileOfNonResourcesYieldsNothing() {
        // Anti-vacuity for the four tests above: they would all pass on an extractor that minted an
        // artifact for every type it saw.
        assertThat(mint("""
                package acme;
                class A { String m() { return null; } }
                class B { String m() { return null; } }
                """)).isEmpty();
        assertThat(diagnostics).isEmpty();
    }
}
