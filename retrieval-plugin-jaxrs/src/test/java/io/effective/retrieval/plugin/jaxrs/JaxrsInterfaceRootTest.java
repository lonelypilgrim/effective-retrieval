package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 350 — US4: Syncope's interface-declared API, with the confidence the fact deserves. */
class JaxrsInterfaceRootTest {

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private List<Artifact> mint(String source) {
        return extractor.extractUnit(StaticJavaParser.parse(source), "src/main/java/R.java",
                "gen-1", diagnostics);
    }

    @Test
    @DisplayName("US4 AS1 — an interface root mints with INFERRED confidence and rootDeclaration=interface")
    void anInterfaceRootMintsWithInferredConfidence() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/users")
                interface UserService { @GET @Path("/{key}") String read(String key); }
                """);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.getFirst().fields().get("rootDeclaration")).isEqualTo("interface");
        assertThat(endpoints.getFirst().fields().get("urlPatterns")).isEqualTo(List.of("/users/{key}"));
        // INFERRED, not EXACT: JAX-RS 3.6 says "inheritance of class or interface annotations is not
        // supported", so this route exists because CXF binds it, not because the spec says so.
        assertThat(endpoints.getFirst().evidence().getFirst().confidence())
                .isEqualTo(Confidence.INFERRED);
    }

    @Test
    @DisplayName("FR-008 — ONE interface diagnostic per ROOT, not one per designator method")
    void oneInterfaceDiagnosticPerRootNotPerMethod() {
        mint("""
                package acme;
                @Path("/users")
                interface UserService {
                    @GET @Path("/{key}") String read(String key);
                    @POST String create();
                    @DELETE @Path("/{key}") String delete(String key);
                    @PUT @Path("/{key}") String update(String key);
                }
                """);

        // Syncope has 61 such interfaces carrying 325 designator methods between them. Per-method
        // emission would put several hundred identical entries into a budget meant to carry signal,
        // and would crowd out every other diagnostic on that corpus.
        List<Diagnostic> interfaceDiagnostics = diagnostics.stream()
                .filter(d -> d.code().equals(JaxrsDiagnostics.ROOT_INTERFACE_DECLARED)).toList();
        assertThat(interfaceDiagnostics).hasSize(1);
        assertThat(interfaceDiagnostics.getFirst().details())
                .containsEntry("rootType", "acme.UserService");
    }

    @Test
    @DisplayName("US4 AS2 — a class and an interface each keep their OWN type-level path")
    void aClassAndAnInterfaceEachKeepTheirOwnTypeLevelPath() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/users")
                interface UserService { @GET @Path("/{key}") String read(String key); }
                @Path("/v2/users")
                class UserResource implements UserService {
                    @GET @Path("/{key}") public String read(String key) { return null; }
                }
                """);

        // FR-009: neither inherits the other's type-level @Path. Two roots, two distinct routes.
        assertThat(endpoints).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactlyInAnyOrder(List.of("/users/{key}"), List.of("/v2/users/{key}"));
        assertThat(endpoints).extracting(a -> a.fields().get("rootDeclaration"))
                .containsExactlyInAnyOrder("interface", "class");
    }

    @Test
    @DisplayName("a CLASS root emits no interface diagnostic and keeps EXACT confidence")
    void aClassRootEmitsNoInterfaceDiagnosticAndKeepsExactConfidence() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/users")
                class UserResource { @GET String list() { return null; } }
                """);

        assertThat(diagnostics).noneMatch(d -> d.code().equals(JaxrsDiagnostics.ROOT_INTERFACE_DECLARED));
        assertThat(endpoints.getFirst().evidence().getFirst().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(endpoints.getFirst().fields().get("rootDeclaration")).isEqualTo("class");
    }
}
