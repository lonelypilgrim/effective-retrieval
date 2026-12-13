package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 350 (FR-009, FR-010, FR-010a, FR-010b) — JAX-RS §3.6 annotation inheritance. */
class JaxrsInheritanceTest {

    private static JaxrsQualification.Qualified qualify(String source) {
        return JaxrsQualification.qualify(StaticJavaParser.parse(source));
    }

    @Test
    @DisplayName("FR-010 — a same-file interface method's annotations ARE inherited")
    void aSameFileInterfaceMethodsAnnotationsAreInherited() {
        var qualified = qualify("""
                package acme;
                interface Api { @GET @Path("/{id}") String read(String id); }
                @Path("/users")
                class UserResource implements Api {
                    public String read(String id) { return null; }
                }
                """);

        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.UserResource")).findFirst().orElseThrow();
        assertThat(root.methods()).hasSize(1);
        JaxrsDesignatorMethod method = root.methods().getFirst();
        assertThat(method.verbs()).containsExactly("GET");
        // FR-010b: identity belongs to the VISITED root, provenance to the declaring type.
        assertThat(method.inheritedFrom()).isEqualTo("Api");
    }

    @Test
    @DisplayName("FR-010 — a lone @Produces on the impl method DROPS every inherited annotation")
    void aLoneProducesOnTheImplMethodDropsEveryInheritedAnnotation() {
        var qualified = qualify("""
                package acme;
                interface Api { @GET @Path("/{id}") String read(String id); }
                @Path("/users")
                class UserResource implements Api {
                    @Produces("application/json") public String read(String id) { return null; }
                }
                """);

        // §3.6 is all-or-nothing: "If a implementation method has any JAX-RS annotations then all of
        // the annotations on the superclass or interface method are ignored." A rule that inherited
        // the @GET here would publish a route the runtime does not serve.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.UserResource")).findFirst().orElseThrow();
        assertThat(root.methods()).isEmpty();
    }

    @Test
    @DisplayName("FR-010 — a JAX-RS annotation on a PARAMETER also drops the inheritance")
    void aJaxrsAnnotationOnAParameterAlsoDropsTheInheritance() {
        var qualified = qualify("""
                package acme;
                interface Api { @GET @Path("/{id}") String read(String id); }
                @Path("/users")
                class UserResource implements Api {
                    public String read(@PathParam("id") String id) { return null; }
                }
                """);

        // §3.6 says "that method and its parameters". The parameter clause is easy to omit and
        // nothing else would fail if it were.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.UserResource")).findFirst().orElseThrow();
        assertThat(root.methods()).isEmpty();
    }

    @Test
    @DisplayName("FR-009 — type-level @Path is NEVER inherited")
    void typeLevelPathIsNeverInherited() {
        var qualified = qualify("""
                package acme;
                @Path("/base") interface Api { @GET String list(); }
                class UserResource implements Api {
                    public String list() { return null; }
                }
                """);

        // §3.6: "inheritance of class or interface annotations is not supported." UserResource has
        // no @Path of its own, so it is not a root at all — only Api is.
        assertThat(qualified.roots()).extracting(JaxrsRoot::declaringTypeFqn)
                .containsExactly("acme.Api");
    }

    @Test
    @DisplayName("TQ-007.7 / FR-010a — two conflicting interfaces refuse and name BOTH")
    void twoConflictingInterfacesRefuseAndNameBoth() {
        var qualified = qualify("""
                package acme;
                interface A { @GET @Path("/a") String read(); }
                interface B { @POST @Path("/b") String read(); }
                @Path("/x")
                class R implements A, B {
                    public String read() { return null; }
                }
                """);

        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        // No artifact for the disputed method: §3.6 makes multi-interface conflicts
        // implementation-specific, so picking one would publish a guess as a fact.
        assertThat(root.methods()).isEmpty();
        assertThat(qualified.conflicts()).hasSize(1);
        assertThat(qualified.conflicts().getFirst().methodSignature()).isEqualTo("read()");
        assertThat(qualified.conflicts().getFirst().declaringTypeNames())
                .containsExactlyInAnyOrder("A", "B");
        // The diagnostic must name the IMPLEMENTING type: "read()" alone is not actionable in a file
        // that declares several types, and a reader cannot find the method it refers to.
        assertThat(qualified.conflicts().getFirst().implementingTypeFqn()).isEqualTo("acme.R");
    }

    @Test
    @DisplayName("FR-010a — two interfaces declaring IDENTICAL annotations do NOT conflict")
    void twoInterfacesDeclaringIdenticalAnnotationsDoNotConflict() {
        var qualified = qualify("""
                package acme;
                interface A { @GET @Path("/same") String read(); }
                interface B { @GET @Path("/same") String read(); }
                @Path("/x")
                class R implements A, B {
                    public String read() { return null; }
                }
                """);

        // FR-010a refuses a CONFLICT, not the mere fact that two interfaces declare the method.
        // Identical annotations agree: every conforming runtime resolves them the same way, so there
        // is nothing implementation-specific to refuse. Refusing here would drop a fully determined
        // endpoint and diagnose a disagreement that does not exist.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        assertThat(qualified.conflicts()).isEmpty();
        assertThat(root.methods()).hasSize(1);
        assertThat(root.methods().getFirst().verbs()).containsExactly("GET");
    }

    @Test
    @DisplayName("FR-010a — differing only in the TEMPLATE is still a conflict")
    void differingOnlyInTheTemplateIsStillAConflict() {
        var qualified = qualify("""
                package acme;
                interface A { @GET @Path("/one") String read(); }
                interface B { @GET @Path("/two") String read(); }
                @Path("/x")
                class R implements A, B {
                    public String read() { return null; }
                }
                """);

        // Same verb, different route. Picking either would publish a URL the runtime may not serve —
        // and without this case the identical-annotations test above could be satisfied by an
        // implementation that compared only the verbs.
        assertThat(qualified.conflicts()).hasSize(1);
        assertThat(qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow()
                .methods()).isEmpty();
    }

    @Test
    @DisplayName("FR-010 — a super-CLASS declaration beats an implemented interface, and is not a conflict")
    void aSuperClassDeclarationBeatsAnImplementedInterface() {
        var qualified = qualify("""
                package acme;
                interface A { @POST @Path("/a") String read(); }
                class Base { @GET @Path("/base") public String read() { return null; } }
                @Path("/x")
                class R extends Base implements A {
                    public String read() { return null; }
                }
                """);

        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        assertThat(root.methods().getFirst().verbs()).containsExactly("GET");
        assertThat(root.methods().getFirst().inheritedFrom()).isEqualTo("Base");
        // Precedence resolves it, so this is NOT reported as a conflict.
        assertThat(qualified.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("FR-010a — an INTERFACE root extending two conflicting interfaces refuses too")
    void anInterfaceRootExtendingTwoConflictingInterfacesRefuses() {
        var qualified = qualify("""
                package acme;
                interface B1 { @GET @Path("/a") String read(); }
                interface B2 { @POST @Path("/b") String read(); }
                @Path("/r")
                interface R extends B1, B2 { String read(); }
                """);

        // `extends` on an INTERFACE names INTERFACES. Filing them as a super-class gives them
        // super-class precedence — first one wins, conflict impossible — and this root silently
        // published GET /r/a, picking B1. That is the guess FR-010a forbids, on the declaration
        // shape this feature exists to support: Syncope is 61 interface roots against 3 class roots.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        assertThat(root.methods()).isEmpty();
        assertThat(qualified.conflicts()).hasSize(1);
        assertThat(qualified.conflicts().getFirst().declaringTypeNames())
                .containsExactlyInAnyOrder("B1", "B2");
    }

    @Test
    @DisplayName("FR-010 — a real SUPER-CLASS still beats an interface, which is §3.6's precedence rule")
    void arealSuperClassStillBeatsAnInterface() {
        var qualified = qualify("""
                package acme;
                class Base { @GET @Path("/a") public String read() { return null; } }
                interface B2 { @POST @Path("/b") String read(); }
                @Path("/r")
                class R extends Base implements B2 { public String read() { return null; } }
                """);

        // The interface-extends fix must not break this: a class extends exactly one type, and §3.6
        // says a super-class declaration takes precedence, so this is resolved and NOT a conflict.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        assertThat(root.methods().getFirst().verbs()).containsExactly("GET");
        assertThat(root.methods().getFirst().inheritedFrom()).isEqualTo("Base");
        assertThat(qualified.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("FR-010a — an UNRELATED annotation is not a JAX-RS disagreement")
    void anUnrelatedAnnotationIsNotAJaxrsDisagreement() {
        var qualified = qualify("""
                package acme;
                interface C1 { @GET @Path("/a") String read(); }
                interface C2 { @Deprecated @GET @Path("/a") String read(); }
                @Path("/r")
                class R implements C1, C2 { public String read() { return null; } }
                """);

        // Comparing raw annotation TEXT made @Deprecated a conflict, refusing a fully-determined
        // endpoint and diagnosing a disagreement about the route that does not exist.
        assertThat(qualified.conflicts()).isEmpty();
        assertThat(qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow()
                .methods().getFirst().verbs()).containsExactly("GET");
    }

    @Test
    @DisplayName("FR-010a — the same template written two legal ways is not a disagreement")
    void theSameTemplateWrittenTwoLegalWaysIsNotADisagreement() {
        var qualified = qualify("""
                package acme;
                interface D1 { @GET @Path(value = "/a") String read(); }
                interface D2 { @GET @Path("/a") String read(); }
                @Path("/r")
                class R implements D1, D2 { public String read() { return null; } }
                """);

        // @Path(value = "/a") and @Path("/a") are the SAME declaration. A text comparison called
        // them different; the comparison is now over the resolved value.
        assertThat(qualified.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("T014a — inheritance does NOT cross a file boundary, because PER_FILE_SAFE forbids it")
    void inheritanceDoesNotCrossAFileBoundary() {
        // The annotated super-type is absent from this compilation unit — the cross-file shape.
        var qualified = qualify("""
                package acme;
                @Path("/users")
                class UserResource implements acme.other.Api {
                    public String read(String id) { return null; }
                }
                """);

        // Resolving `Api` here would mean deriving THIS file's artifact from ANOTHER file's content,
        // which is exactly what IncrementalCapabilities.PER_FILE_SAFE forbids: UserResource's cached
        // artifact would go stale whenever Api changed, silently, with nothing failing. The bound is
        // narrow rather than lossy because FR-003 already excludes an impl class carrying no @Path
        // of its own — and the census publishes how many roots this gives up, so the cost is a
        // number and not an assurance.
        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.UserResource")).findFirst().orElseThrow();
        assertThat(root.methods()).isEmpty();
        assertThat(qualified.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("a method carrying its own designator does not consult any super-type")
    void aMethodCarryingItsOwnDesignatorDoesNotConsultAnySuperType() {
        var qualified = qualify("""
                package acme;
                interface A { @POST @Path("/a") String read(); }
                @Path("/x")
                class R implements A {
                    @GET public String read() { return null; }
                }
                """);

        JaxrsRoot root = qualified.roots().stream()
                .filter(r -> r.declaringTypeFqn().equals("acme.R")).findFirst().orElseThrow();
        assertThat(root.methods().getFirst().verbs()).containsExactly("GET");
        assertThat(root.methods().getFirst().inheritedFrom()).isEmpty();
    }
}
