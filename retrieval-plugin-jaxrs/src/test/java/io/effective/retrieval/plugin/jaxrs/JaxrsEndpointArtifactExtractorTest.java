package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 350 — US1 and US3 acceptance scenarios at the mint boundary. */
@SuppressWarnings("unchecked")
class JaxrsEndpointArtifactExtractorTest {

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private List<Artifact> mint(String source) {
        return extractor.extractUnit(StaticJavaParser.parse(source), "src/main/java/R.java",
                "gen-1", diagnostics);
    }

    private List<Diagnostic> withCode(String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).toList();
    }

    @Test
    @DisplayName("US1 AS1 — one artifact per designator method, with the composed template and verb")
    void oneArtifactPerDesignatorMethodWithComposedTemplateAndVerb() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET @Path("/{id}") String getAccount(String id) { return null; }
                }
                """);

        assertThat(endpoints).hasSize(1);
        Artifact endpoint = endpoints.getFirst();
        assertThat(endpoint.id()).isEqualTo("jaxrs.endpoint:acme.AccountResource#getAccount(String)");
        assertThat(endpoint.kind()).isEqualTo("jaxrs.endpoint");
        assertThat(endpoint.fields().get("urlPatterns")).isEqualTo(List.of("/accounts/{id}"));
        assertThat(endpoint.fields().get("httpMethods")).isEqualTo(List.of("GET"));
        assertThat(endpoint.fields().get("handlerType")).isEqualTo("acme.AccountResource");
        assertThat(endpoint.fields().get("handlerMethod")).isEqualTo("getAccount");
        assertThat(endpoint.fields().get("rootDeclaration")).isEqualTo("class");
        assertThat(endpoint.fields().get("classLevelPath")).isEqualTo("/accounts");
        assertThat(endpoint.fields().get("architecturalRole")).isEqualTo("role.entry");
    }

    @Test
    @DisplayName("US1 AS2 — two methods sharing a template are TWO artifacts, not one with two verbs")
    void twoMethodsSharingATemplateAreTwoArtifacts() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET @Path("/{id}") String read(String id) { return null; }
                    @DELETE @Path("/{id}") String close(String id) { return null; }
                }
                """);

        // Killbill's real shape: @GET getAccount / @DELETE closeAccount sharing a template on
        // DIFFERENT methods. Merging them into one artifact would lose the handler distinction,
        // which is the only thing an agent actually wants from the route.
        assertThat(endpoints).hasSize(2);
        assertThat(endpoints).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactly(List.of("/accounts/{id}"), List.of("/accounts/{id}"));
        assertThat(endpoints).extracting(a -> a.fields().get("httpMethods"))
                .containsExactlyInAnyOrder(List.of("GET"), List.of("DELETE"));
        assertThat(endpoints).extracting(Artifact::id).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("US1 AS3 — a method with no designator and no @Path mints nothing")
    void aMethodWithNoDesignatorAndNoPathMintsNothing() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET String list() { return null; }
                    String helper() { return null; }
                }
                """);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.getFirst().fields().get("handlerMethod")).isEqualTo("list");
    }

    @Test
    @DisplayName("US1 AS3a — a designator method with no method-level @Path routes at the class template")
    void aDesignatorMethodWithNoMethodLevelPathRoutesAtTheClassTemplate() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class AccountResource { @GET String list() { return null; } }
                """);

        assertThat(endpoints.getFirst().fields().get("urlPatterns")).isEqualTo(List.of("/accounts"));
        assertThat(endpoints.getFirst().fields().get("classLevelPath")).isEqualTo("/accounts");
    }

    @Test
    @DisplayName("US1 AS4 — a unit with no JAX-RS types mints nothing and emits nothing")
    void aUnitWithNoJaxrsTypesMintsNothingAndEmitsNothing() {
        assertThat(mint("package acme; class Plain { String hi() { return \"hi\"; } }")).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    @DisplayName("FR-004 — two mapped overloads yield two distinct ids")
    void twoMappedOverloadsYieldTwoDistinctIds() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/x")
                class R {
                    @GET String read(String a) { return null; }
                    @GET String read(String a, int b) { return null; }
                }
                """);

        // Without the parameter list in the id the indexing coordinator merges duplicate ids
        // SILENTLY, and one of the two endpoints simply disappears.
        assertThat(endpoints).extracting(Artifact::id).containsExactly(
                "jaxrs.endpoint:acme.R#read(String)",
                "jaxrs.endpoint:acme.R#read(String,int)");
    }

    @Test
    @DisplayName("FR-012 — HEAD is derived from GET, and only from GET")
    void headIsDerivedFromGetAndOnlyFromGet() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/x")
                class R {
                    @GET String read() { return null; }
                    @POST String create() { return null; }
                }
                """);

        // JAX-RS 3.3.5 makes a conforming runtime serve HEAD from the GET handler, so this is
        // exact-by-specification. It stays in a DISTINCT field so the graph never claims a verb the
        // source wrote. OPTIONS is absent by FR-012a: it belongs to the URI, not to one handler.
        Artifact get = endpoints.stream()
                .filter(a -> a.fields().get("handlerMethod").equals("read")).findFirst().orElseThrow();
        Artifact post = endpoints.stream()
                .filter(a -> a.fields().get("handlerMethod").equals("create")).findFirst().orElseThrow();
        assertThat(get.fields().get("derivedHttpMethods")).isEqualTo(List.of("HEAD"));
        assertThat(post.fields().get("derivedHttpMethods")).isEqualTo(List.of());
        assertThat(endpoints).allSatisfy(a ->
                assertThat((List<String>) a.fields().get("derivedHttpMethods")).doesNotContain("OPTIONS"));
    }

    @Test
    @DisplayName("RC-002 — evidence carries the producer, path, 1-based range and EXACT confidence")
    void evidenceCarriesProducerPathRangeAndExactConfidence() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/x")
                class R {
                    @GET
                    String read() { return null; }
                }
                """);

        var evidence = endpoints.getFirst().evidence().getFirst();
        assertThat(evidence.producer()).isEqualTo("jaxrs");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/R.java");
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(evidence.lineStart()).isEqualTo(4);
        assertThat(evidence.lineEnd()).isEqualTo(5);
    }

    @Test
    @DisplayName("FR-013 — a multi-designator method lists BOTH verbs and diagnoses the spec error")
    void aMultiDesignatorMethodListsBothVerbsAndDiagnoses() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/x")
                class R { @GET @POST String both() { return null; } }
                """);

        assertThat(endpoints.getFirst().fields().get("httpMethods")).isEqualTo(List.of("GET", "POST"));
        assertThat(withCode(JaxrsDiagnostics.METHOD_MULTIPLE_DESIGNATORS)).hasSize(1);
        assertThat(withCode(JaxrsDiagnostics.METHOD_MULTIPLE_DESIGNATORS).getFirst().details())
                .containsEntry("method", "acme.R#both()");
    }

    @Test
    @DisplayName("FR-010b — an inherited method's id belongs to the VISITED ROOT, not the declaring type")
    void anInheritedMethodsIdBelongsToTheVisitedRoot() {
        List<Artifact> endpoints = mint("""
                package acme;
                interface Api { @GET @Path("/{id}") String read(String id); }
                @Path("/v1/users")
                class UserResource implements Api { public String read(String id) { return null; } }
                @Path("/v2/users")
                class UserResourceV2 implements Api { public String read(String id) { return null; } }
                """);

        // One interface method, two implementations, TWO endpoints. Keying the id on the declaring
        // type would give both `jaxrs.endpoint:acme.Api#read(String)` — the indexing coordinator
        // merges duplicate ids, so one route would vanish and the survivor would carry whichever
        // template it happened to be built from. `inheritedFrom` is where the provenance lives;
        // identity belongs to the root that was visited.
        assertThat(endpoints).extracting(Artifact::id).containsExactlyInAnyOrder(
                "jaxrs.endpoint:acme.UserResource#read(String)",
                "jaxrs.endpoint:acme.UserResourceV2#read(String)");
        assertThat(endpoints).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactlyInAnyOrder(List.of("/v1/users/{id}"), List.of("/v2/users/{id}"));
        assertThat(endpoints).allSatisfy(a ->
                assertThat(a.fields().get("inheritedFrom")).isEqualTo("Api"));
    }

    @Test
    @DisplayName("FR-010a / RC-006 — the PUBLISHED diagnostic carries the implementing type as a field")
    void thePublishedConflictDiagnosticCarriesTheImplementingType() {
        List<Artifact> endpoints = mint("""
                package acme;
                interface A { @GET @Path("/one") String read(); }
                interface B { @POST @Path("/two") String read(); }
                @Path("/x")
                class Impl implements A, B { public String read() { return null; } }
                @Path("/y")
                class Other { @GET String list() { return null; } }
                """);

        // Asserting the RECORD carries it is not enough — the record is internal. What a consumer
        // sees is the details map, and "method: read()" alone is unlocatable in this file, which
        // declares four types.
        assertThat(endpoints).extracting(a -> a.fields().get("handlerType")).containsExactly("acme.Other");
        var conflict = withCode(JaxrsDiagnostics.METHOD_AMBIGUOUS_INHERITANCE);
        assertThat(conflict).hasSize(1);
        assertThat(conflict.getFirst().details())
                .containsEntry("implementingType", "acme.Impl")
                .containsEntry("method", "read()");
        assertThat(conflict.getFirst().details().get("declaringTypes"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
                .containsExactlyInAnyOrder("A", "B");
        assertThat(conflict.getFirst().message()).startsWith("acme.Impl#read()");
    }

    @Test
    @DisplayName("FR-015 — a sub-resource locator mints nothing and emits ONE diagnostic")
    void aSubResourceLocatorMintsNothingAndEmitsOneDiagnostic() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class R { @Path("/{id}/payments") Object payments(String id) { return null; } }
                """);

        assertThat(endpoints).isEmpty();
        assertThat(withCode(JaxrsDiagnostics.SUBRESOURCE_LOCATOR)).hasSize(1);
        assertThat(withCode(JaxrsDiagnostics.SUBRESOURCE_LOCATOR).getFirst().details())
                .containsEntry("method", "payments(String)");
    }
}
