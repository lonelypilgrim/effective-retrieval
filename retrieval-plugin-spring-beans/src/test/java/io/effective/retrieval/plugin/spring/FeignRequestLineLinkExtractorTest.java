package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 522 (TQ-001, TQ-006; plan D2, D3, D5, D6) — native Feign {@code @RequestLine} sites link to the
 * route endpoints they call: any artifact carrying {@code urlPatterns}, in practice a {@code jaxrs.endpoint} or
 * {@code spring.endpoint} (the rule never reads the kind).
 *
 * <p>Every case writes REAL Java source and runs the real extractor over it. The endpoint artifacts are
 * hand-built here with the exact field names both endpoint extractors persist ({@code urlPatterns},
 * {@code httpMethods}, {@code derivedHttpMethods}); {@code FeignRequestLineEndToEndTest} in
 * {@code retrieval-tests} repeats the anchor cases on the endpoint artifacts the real extractors produce, so
 * a wrong field name here cannot green both.
 *
 * <p>Every "no link" assertion has a positive control on the SAME fixture: an extractor that mints nothing
 * at all must fail the class.
 */
class FeignRequestLineLinkExtractorTest {

    private static final String PKG = "com.acme.client";
    private static final String API = PKG + ".ReportsApi";

    private static final String REPORTS_RESOURCE =
            "jaxrs.endpoint:com.acme.api.RunReportsResource#runReport(String)";
    private static final String CLIENTS_RESOURCE =
            "jaxrs.endpoint:com.acme.api.ClientsResource#create(String)";
    private static final String CLIENTS_GET_RESOURCE =
            "jaxrs.endpoint:com.acme.api.ClientsResource#retrieve(Long)";

    @TempDir
    Path project;

    // ===== User Story 1 =====

    @Test
    @DisplayName("US1-1: a literal request line links its java.method to the endpoint, with exact fields and evidence")
    void exactLink() throws IOException {
        String source = api("""
                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """);
        write("ReportsApi.java", source);

        List<Link> links = extract(List.of(method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));

        assertThat(links).hasSize(1);
        Link link = links.getFirst();
        String sourceId = method("runReport", "String").id();
        assertThat(link.id()).isEqualTo(sourceId + ":feign.http.invokes:" + REPORTS_RESOURCE);
        assertThat(link.sourceId()).isEqualTo(sourceId);
        assertThat(link.targetId()).isEqualTo(REPORTS_RESOURCE);
        assertThat(link.type()).isEqualTo(FeignRequestLineLinkExtractor.LINK_TYPE).isEqualTo("feign.http.invokes");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.fields()).isEqualTo(Map.of(
                "verb", "GET",
                "clientPath", "/v1/runreports/{reportName}",
                "matchedPattern", "/v1/runreports/{reportName}"));
        assertThat(link.evidence()).hasSize(1);
        Evidence evidence = link.evidence().getFirst();
        int line = lineOf(source, "@RequestLine");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/client/ReportsApi.java");
        assertThat(evidence.lineStart()).isEqualTo(line);
        assertThat(evidence.lineEnd()).isEqualTo(line);
        assertThat(evidence.producer()).isEqualTo("spring-beans");
        assertThat(evidence.reason()).isEqualTo("Feign request line GET /v1/runreports/{reportName}");
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
    }

    // Kills TQ-005 plant 2 (variables not erased); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-2: variable names differ between client and server, including a regex variable; both link")
    void variableNamesAreInsensitive() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("GET /v1/clients/{clientId}")
                  String client(@Param("clientId") Long clientId);
                """));

        List<Link> links = extract(List.of(method("runReport", "String"), method("client", "Long"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{name}"), List.of("GET")),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{id: [0-9]+}"), List.of("GET"))));

        assertThat(links).extracting(Link::sourceId, Link::targetId, l -> l.fields().get("matchedPattern"))
                .containsExactlyInAnyOrder(
                        tuple(method("runReport", "String").id(), REPORTS_RESOURCE, "/v1/runreports/{name}"),
                        tuple(method("client", "Long").id(), CLIENTS_GET_RESOURCE, "/v1/clients/{id: [0-9]+}"));
    }

    // Kills TQ-005 plant 3 (query not cut); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-3: the query is dropped and a path with no leading slash still matches")
    void queryIsDropped() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/runreports/{reportName}?genericResultSet=false&output-type=CSV")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("GET v1/clients/{clientId}")
                  String client(@Param("clientId") Long clientId);
                """));

        List<Link> links = extract(List.of(method("runReport", "String"), method("client", "Long"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET"))));

        assertThat(links).extracting(Link::sourceId, l -> l.fields().get("clientPath"))
                .containsExactlyInAnyOrder(
                        tuple(method("runReport", "String").id(),
                                "/v1/runreports/{reportName}?genericResultSet=false&output-type=CSV"),
                        tuple(method("client", "Long").id(), "v1/clients/{clientId}"));
    }

    // Kills TQ-005 plant 1 (verb unchecked); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-4: a verb the endpoint does not accept mints nothing; the matching verb on the same route links")
    void verbMismatchMintsNoLink() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("DELETE /v1/runreports/{reportName}")
                  String delete(@Param("reportName") String reportName);

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """));

        List<Link> links = extract(List.of(method("delete", "String"), method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));

        assertThat(links).extracting(Link::sourceId)
                .containsExactly(method("runReport", "String").id());
    }

    // Kills TQ-005 plant 7 (first match only); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-5: two endpoints on one route and verb both get a link, and one WARN lists their ids")
    void ambiguousSiteLinksEveryEndpoint() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("POST /v1/clients")
                  String create(String body);
                """));
        String other = "jaxrs.endpoint:com.acme.legacy.LegacyClientsResource#create(String)";

        LinkContext context = context(List.of(method("create", "String"),
                jaxrs(CLIENTS_RESOURCE, List.of("/v1/clients"), List.of("POST")),
                jaxrs(other, List.of("/v1/clients/"), List.of("POST"))));
        List<Link> links = new FeignRequestLineLinkExtractor().extract(context);

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(CLIENTS_RESOURCE, other);
        assertThat(links).extracting(Link::id).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("D3: one endpoint storing two spellings of one route gets ONE link, under its first spelling, and"
            + " no ambiguity WARN")
    void oneEndpointWithTwoEquivalentPatternsIsOneTarget() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /api/ping")
                  String ping();
                """));
        Artifact spring = spring("spring.endpoint:com.acme.web.PingController#ping()",
                List.of("/api/ping/", "/api/ping"), List.of("GET"));

        LinkContext context = context(List.of(method("ping"), spring));
        List<Link> links = new FeignRequestLineLinkExtractor().extract(context);

        assertThat(links).extracting(Link::targetId, l -> l.fields().get("matchedPattern"))
                .containsExactly(tuple(spring.id(), "/api/ping/"));
        assertThat(codes(context, FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS)).isEmpty();
    }

    // Kills TQ-005 plant 8 (WARN dropped); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-5: the ambiguity WARN is emitted once, names the site, the count and the endpoint ids")
    void ambiguousSiteEmitsOneWarnListingIds() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("POST /v1/clients")
                  String create(String body);

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """));
        String other = "jaxrs.endpoint:com.acme.legacy.LegacyClientsResource#create(String)";

        LinkContext context = context(List.of(method("create", "String"), method("runReport", "String"),
                jaxrs(CLIENTS_RESOURCE, List.of("/v1/clients"), List.of("POST")),
                jaxrs(other, List.of("/v1/clients"), List.of("POST")),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));
        new FeignRequestLineLinkExtractor().extract(context);

        List<Diagnostic> warns = codes(context, FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS);
        assertThat(warns).hasSize(1);
        Diagnostic warn = warns.getFirst();
        assertThat(FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS).isEqualTo("feign.http.invokes_ambiguous");
        assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(warn.affectedArtifactIds()).containsExactly(CLIENTS_RESOURCE, other);
        assertThat(warn.details()).containsEntry("sourceId", method("create", "String").id())
                .containsEntry("verb", "POST")
                .containsEntry("clientPath", "/v1/clients")
                .containsEntry("endpointIds", List.of(CLIENTS_RESOURCE, other));
        assertThat(warn.message()).contains("2");
    }

    // Kills TQ-005 plant 6 (empty httpMethods accepts nothing); evidence/sabotage.txt.
    @Test
    @DisplayName("US1-6: an unconstrained Spring mapping (empty httpMethods) accepts every verb")
    void unconstrainedSpringMappingAcceptsEveryVerb() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("PUT /api/ping")
                  String ping();
                """));
        Artifact spring = spring("spring.endpoint:com.acme.web.PingController#ping()", List.of("/api/ping"),
                List.of());

        assertThat(extract(List.of(method("ping"), spring))).extracting(Link::targetId)
                .containsExactly(spring.id());
    }

    // Kills TQ-005 plant 12 (spring.endpoint targets ignored); evidence/sabotage.txt.
    @Test
    @DisplayName("FR-003: a spring.endpoint target links when its verbs list the request's verb (and not otherwise)")
    void springEndpointTargetLinks() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /api/ping")
                  String ping();

                  @RequestLine("POST /api/ping")
                  String post();
                """));
        Artifact spring = spring("spring.endpoint:com.acme.web.PingController#ping()", List.of("/api/ping"),
                List.of("GET"));

        assertThat(extract(List.of(method("ping"), method("post"), spring)))
                .extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(method("ping").id(), spring.id()));
    }

    // ===== User Story 2 =====

    @Test
    @DisplayName("US2-1: a non-route path (actuator) mints nothing; a routed line in the same file links")
    void nonRoutePathMintsNothing() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /actuator/health")
                  String health();

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """));

        assertThat(extract(List.of(method("health"), method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")))))
                .extracting(Link::sourceId).containsExactly(method("runReport", "String").id());
    }

    @Test
    @DisplayName("Parser negatives: a commented-out or quoted request line is not a site; the real neighbour links"
            + " with exact evidence")
    void commentedAndQuotedRequestLinesAreNotSites() throws IOException {
        String source = api("""
                  // @RequestLine("GET /v1/clients/{clientId}")
                  /* @RequestLine("GET /v1/clients/{clientId}") */
                  String DOC = "@RequestLine(\\\"GET /v1/clients/{clientId}\\\")";

                  /** Calls {@code @RequestLine("GET /v1/clients/{clientId}")} elsewhere. */
                  String lookup(Long clientId);

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """);
        write("ReportsApi.java", source);

        List<Link> links = extract(List.of(method("lookup", "Long"), method("runReport", "String"),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET")),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));

        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(method("runReport", "String").id(), REPORTS_RESOURCE));
        int line = lineOf(source, "@RequestLine(\"GET /v1/runreports");
        assertThat(links.getFirst().evidence()).singleElement()
                .satisfies(e -> assertThat(List.of(e.lineStart(), e.lineEnd())).isEqualTo(List.of(line, line)));
    }

    // Kills TQ-005 plant 4 (template matches a literal); evidence/sabotage.txt.
    @Test
    @DisplayName("US2-2 / TQ-006: a literal client segment never matches a templated server segment")
    void templateVsLiteralSegmentMintsNoLink() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/clients/downloadtemplate")
                  String download();

                  @RequestLine("GET /v1/{entity}/downloadtemplate")
                  String generic(@Param("entity") String entity);
                """));
        String template = "jaxrs.endpoint:com.acme.api.BulkImportResource#getTemplate(String)";

        assertThat(extract(List.of(method("download"), method("generic", "String"),
                jaxrs(template, List.of("/v1/{entityPath}/downloadtemplate"), List.of("GET")))))
                .extracting(Link::sourceId).containsExactly(method("generic", "String").id());
    }

    // Kills TQ-005 plant 9 (non-literal skipped silently); evidence/sabotage.txt.
    @Test
    @DisplayName("US2-3: a non-literal value mints nothing and emits one INFO per site naming method and line")
    void nonLiteralRequestLineEmitsInfo() throws IOException {
        String source = api("""
                  String BASE = "/v1/runreports";
                  String GET_REPORT = "GET /v1/runreports/{reportName}";

                  @RequestLine("GET " + BASE + "/{reportName}")
                  String concatenated(@Param("reportName") String reportName);

                  @RequestLine(GET_REPORT)
                  String named(@Param("reportName") String reportName);

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """);
        write("ReportsApi.java", source);

        LinkContext context = context(List.of(method("concatenated", "String"), method("named", "String"),
                method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));
        List<Link> links = new FeignRequestLineLinkExtractor().extract(context);

        assertThat(links).extracting(Link::sourceId).containsExactly(method("runReport", "String").id());
        List<Diagnostic> infos = codes(context, FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL);
        assertThat(FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL).isEqualTo("feign.request_line_not_literal");
        assertThat(infos).extracting(Diagnostic::severity).containsOnly(DiagnosticSeverity.INFO);
        assertThat(infos).extracting(d -> d.details().get("method"), d -> d.details().get("line"))
                .containsExactlyInAnyOrder(
                        tuple(API + "#concatenated", lineOf(source, "@RequestLine(\"GET \" + BASE")),
                        tuple(API + "#named", lineOf(source, "@RequestLine(GET_REPORT)")));
        assertThat(infos).extracting(Diagnostic::affectedArtifactIds).containsExactlyInAnyOrder(
                List.of(method("concatenated", "String").id()), List.of(method("named", "String").id()));
        assertThat(infos).extracting(Diagnostic::sourceLocation)
                .containsOnly("src/main/java/com/acme/client/ReportsApi.java");
    }

    @Test
    @DisplayName("US2-3: a method-call value is non-literal too")
    void methodCallValueIsNonLiteral() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine(value = Lines.get())
                  String called();
                """));

        LinkContext context = context(List.of(method("called"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));

        assertThat(new FeignRequestLineLinkExtractor().extract(context)).isEmpty();
        assertThat(codes(context, FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL)).hasSize(1);
    }

    @Test
    @DisplayName("US2-4: a malformed literal is not a site: no link and no diagnostic; a well-formed control links")
    void malformedLiteralIsNotASite() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("get /v1/runreports/{reportName}")
                  String lower(@Param("reportName") String reportName);

                  @RequestLine("FETCH /v1/runreports/{reportName}")
                  String unknown(@Param("reportName") String reportName);

                  @RequestLine(" GET /v1/runreports/{reportName}")
                  String leadingSpace(@Param("reportName") String reportName);

                  @RequestLine("GET")
                  String noPath();

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """));

        LinkContext context = context(List.of(method("lower", "String"), method("unknown", "String"),
                method("leadingSpace", "String"), method("noPath"), method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"))));

        assertThat(new FeignRequestLineLinkExtractor().extract(context)).extracting(Link::sourceId)
                .containsExactly(method("runReport", "String").id());
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL,
                        FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS);
    }

    @Test
    @DisplayName("US2-5: the Feign extractor mints only feign.http.invokes; 344's extractor still mints its own link")
    void otherLinkTypesAreUntouched() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /api/ping")
                  String ping();
                """));
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/sync", "SyncUtils.java", """
                package com.acme.sync;

                import org.springframework.web.client.RestTemplate;

                public class SyncUtils {
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String ping() {
                    return restTemplate.getForObject("/api/ping", String.class);
                  }
                }
                """);
        Artifact spring = spring("spring.endpoint:com.acme.web.PingController#ping()", List.of("/api/ping"),
                List.of("GET"));
        Artifact syncPing = SpringLinkTestFixtures.javaMethod("com.acme.sync.SyncUtils", "ping", List.of());
        List<Artifact> artifacts = List.of(method("ping"), syncPing, spring);

        List<Link> feign = extract(artifacts);
        List<Link> http = new SpringHttpInvokesLinkExtractor().extract(context(artifacts));

        assertThat(feign).extracting(Link::type, Link::sourceId)
                .containsExactly(tuple("feign.http.invokes", method("ping").id()));
        assertThat(http).extracting(Link::type, Link::sourceId)
                .containsExactly(tuple("spring.http.invokes", syncPing.id()));
    }

    // ===== TQ-006 =====

    @Test
    @DisplayName("TQ-006: the verb rule never reads the kind — empty httpMethods accepts every verb on any kind;"
            + " a GET-only control refuses PUT")
    void emptyHttpMethodsAcceptsEveryVerbWhateverTheKind() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("PUT /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("PUT /v1/clients/{clientId}")
                  String client(@Param("clientId") Long clientId);
                """));

        // The JAX-RS producer never mints empty verbs (locators are not endpoints, 350 FR-015;
        // FeignRequestLineEndToEndTest pins that on real output). This synthetic artifact proves the rule is
        // kind-blind, which is what 367's boundary requires of this module.
        assertThat(extract(List.of(method("runReport", "String"), method("client", "Long"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of()),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET")))))
                .extracting(Link::targetId).containsExactly(REPORTS_RESOURCE);
    }

    // Kills TQ-005 plant 5 (derivedHttpMethods ignored); evidence/sabotage.txt.
    @Test
    @DisplayName("TQ-006: HEAD reaches a JAX-RS GET endpoint through derivedHttpMethods (and not without it)")
    void headLinksToJaxrsGetThroughDerivedMethods() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("HEAD /v1/runreports/{reportName}")
                  String probe(@Param("reportName") String reportName);

                  @RequestLine("HEAD /v1/clients/{clientId}")
                  String probeClient(@Param("clientId") Long clientId);
                """));
        Artifact withDerived = jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET"));
        Artifact withoutDerived = jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET"),
                List.of());

        assertThat(extract(List.of(method("probe", "String"), method("probeClient", "Long"), withDerived,
                withoutDerived)))
                .extracting(Link::sourceId, Link::targetId)
                .containsExactly(tuple(method("probe", "String").id(), REPORTS_RESOURCE));
    }

    // Kills TQ-005 plant 15 (last @RequestLine wins); evidence/sabotage.txt.
    @Test
    @DisplayName("TQ-006: with two @RequestLine annotations on one method, the first in source order counts")
    void firstRequestLineWins() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/runreports/{reportName}")
                  @RequestLine("POST /v1/clients")
                  String twice(String value);
                """));

        assertThat(extract(List.of(method("twice", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")),
                jaxrs(CLIENTS_RESOURCE, List.of("/v1/clients"), List.of("POST")))))
                .extracting(Link::targetId).containsExactly(REPORTS_RESOURCE);
    }

    // ===== recogniser forms and refusals =====

    @Test
    @DisplayName("FR-001: qualified @feign.RequestLine, value = form, HTTP/1.1 suffix and a text block are all read")
    void recogniserForms() throws IOException {
        write("ReportsApi.java", """
                package com.acme.client;

                import feign.Param;

                public interface ReportsApi {

                  @feign.RequestLine("GET /v1/runreports/{reportName}")
                  String qualified(@Param("reportName") String reportName);

                  @feign.RequestLine(value = "GET /v1/clients/{clientId} HTTP/1.1")
                  String named(@Param("clientId") Long clientId);

                  @feign.RequestLine(\"""
                      POST /v1/clients\""")
                  String block(String body);
                }
                """);

        assertThat(extract(List.of(method("qualified", "String"), method("named", "Long"),
                method("block", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET")),
                jaxrs(CLIENTS_RESOURCE, List.of("/v1/clients"), List.of("POST")))))
                .extracting(Link::sourceId, l -> l.fields().get("clientPath"))
                .containsExactlyInAnyOrder(
                        tuple(method("qualified", "String").id(), "/v1/runreports/{reportName}"),
                        tuple(method("named", "Long").id(), "/v1/clients/{clientId}"),
                        tuple(method("block", "String").id(), "/v1/clients"));
    }

    @Test
    @DisplayName("FR-001: a nested interface is read; a class method carrying @RequestLine is not a site")
    void nestedInterfaceReadClassRefused() throws IOException {
        write("Holder.java", """
                package com.acme.client;

                import feign.RequestLine;

                public class Holder {

                  public interface Inner {
                    @RequestLine("GET /v1/runreports/{reportName}")
                    String runReport(String reportName);
                  }

                  @RequestLine("GET /v1/runreports/{reportName}")
                  public String notAClient(String reportName) {
                    return reportName;
                  }
                }
                """);
        Artifact inner = SpringLinkTestFixtures.javaMethod(PKG + ".Holder.Inner", "runReport", List.of("String"));
        Artifact onClass = SpringLinkTestFixtures.javaMethod(PKG + ".Holder", "notAClient", List.of("String"));

        assertThat(extract(List.of(inner, onClass,
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")))))
                .extracting(Link::sourceId).containsExactly(inner.id());
    }

    // Kills TQ-005 plant 10 (java.class fallback); evidence/sabotage.txt.
    @Test
    @DisplayName("RC-003: no java.method for the site mints nothing, with no java.class fallback")
    void unresolvedMethodMintsNothing() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("GET /v1/clients/{clientId}")
                  String client(@Param("clientId") Long clientId);
                """));

        List<Link> links = extract(List.of(SpringLinkTestFixtures.javaClass(API), method("client", "Long"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")),
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET"))));

        assertThat(links).extracting(Link::sourceId).containsExactly(method("client", "Long").id());
    }

    // Kills TQ-005 plant 14 (kind allowlist); evidence/sabotage.txt.
    @Test
    @DisplayName("FR-003 / 367 R-2: any kind carrying urlPatterns is a target; an artifact without them is not")
    void anyKindCarryingUrlPatternsIsATarget() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("GET /v1/clients/{clientId}")
                  String client(@Param("clientId") Long clientId);
                """));
        Map<String, Object> routed = new LinkedHashMap<>();
        routed.put("urlPatterns", List.of("/v1/runreports/{name}"));
        routed.put("httpMethods", List.of("GET"));
        Artifact foreign = artifact("acme.route:com.acme.Route#run()", "acme.route", routed);
        Map<String, Object> unrouted = new LinkedHashMap<>();
        unrouted.put("path", "/v1/clients/{clientId}");
        unrouted.put("httpMethods", List.of("GET"));
        Artifact noPatterns = artifact("acme.route:com.acme.Route#client()", "acme.route", unrouted);

        assertThat(extract(List.of(method("runReport", "String"), method("client", "Long"), foreign, noPatterns,
                jaxrs(CLIENTS_GET_RESOURCE, List.of("/v1/clients/{clientId}"), List.of("GET")))))
                .extracting(Link::sourceId, Link::targetId)
                .containsExactlyInAnyOrder(
                        tuple(method("runReport", "String").id(), foreign.id()),
                        tuple(method("client", "Long").id(), CLIENTS_GET_RESOURCE));
    }

    @Test
    @DisplayName("FR-006 edge: a @FeignClient method carrying @GetMapping AND @RequestLine gets both link types")
    void bothAnnotationsGiveBothLinkTypes() throws IOException {
        write("PingClient.java", """
                package com.acme.client;

                import feign.RequestLine;
                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;

                @FeignClient(name = "ping")
                public interface PingClient {
                  @GetMapping("/api/ping")
                  @RequestLine("GET /api/ping")
                  String ping();
                }
                """);
        Artifact ping = SpringLinkTestFixtures.javaMethod(PKG + ".PingClient", "ping", List.of());
        Artifact spring = spring("spring.endpoint:com.acme.web.PingController#ping()", List.of("/api/ping"),
                List.of("GET"));
        List<Artifact> artifacts = List.of(ping, spring);

        List<Link> all = new ArrayList<>(extract(artifacts));
        all.addAll(new SpringHttpInvokesLinkExtractor().extract(context(artifacts)));

        assertThat(all).extracting(Link::type, Link::sourceId, Link::targetId).containsExactlyInAnyOrder(
                tuple("feign.http.invokes", ping.id(), spring.id()),
                tuple("spring.http.invokes", ping.id(), spring.id()));
    }

    @Test
    @DisplayName("R3: the real Spring endpoint extractor stores uppercase verbs, and a Feign line links to its output")
    void realSpringEndpointOutputIsUppercaseAndLinks() throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/web", "PingController.java", """
                package com.acme.web;

                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RequestMethod;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;

                @RestController
                @RequestMapping("/api")
                public class PingController {
                  @GetMapping("/ping/{id}")
                  public String ping(String id) { return id; }

                  @RequestMapping(value = "/pong", method = RequestMethod.POST)
                  public String pong() { return ""; }

                  @RequestMapping("/any")
                  public String any() { return ""; }
                }
                """);
        write("ReportsApi.java", api("""
                  @RequestLine("GET /api/ping/{name}")
                  String ping(@Param("name") String name);

                  @RequestLine("POST /api/pong")
                  String pong();

                  @RequestLine("DELETE /api/any")
                  String any();

                  @RequestLine("POST /api/ping/{name}")
                  String wrongVerb(@Param("name") String name);
                """));
        List<Artifact> endpoints = new SpringEndpointArtifactExtractor().extract(project, null, p -> true);
        assertThat(endpoints).extracting(a -> a.fields().get("httpMethods")).containsExactlyInAnyOrder(
                List.of("GET"), List.of("POST"), List.of());

        List<Artifact> artifacts = new ArrayList<>(endpoints);
        artifacts.addAll(List.of(method("ping", "String"), method("pong"), method("any"),
                method("wrongVerb", "String")));
        List<Link> links = extract(artifacts);

        assertThat(links).extracting(Link::sourceId, l -> l.fields().get("matchedPattern"))
                .containsExactlyInAnyOrder(
                        tuple(method("ping", "String").id(), "/api/ping/{id}"),
                        tuple(method("pong").id(), "/api/pong"),
                        tuple(method("any").id(), "/api/any"));
    }

    @Test
    @DisplayName("determinism: links come back id-sorted and two runs are equal")
    void deterministicOrder() throws IOException {
        write("ReportsApi.java", api("""
                  @RequestLine("POST /v1/clients")
                  String create(String body);

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);
                """));
        List<Artifact> artifacts = List.of(method("create", "String"), method("runReport", "String"),
                jaxrs(REPORTS_RESOURCE, List.of("/v1/runreports/{reportName}"), List.of("GET")),
                jaxrs(CLIENTS_RESOURCE, List.of("/v1/clients"), List.of("POST")),
                jaxrs("jaxrs.endpoint:com.acme.legacy.Legacy#create(String)", List.of("/v1/clients"),
                        List.of("POST")));

        List<Link> first = extract(artifacts);
        assertThat(first).extracting(Link::id).isSorted();
        assertThat(extract(artifacts)).isEqualTo(first);
    }

    // ===== fixtures =====

    private static String api(String body) {
        return """
                package com.acme.client;

                import feign.Param;
                import feign.RequestLine;

                public interface ReportsApi {

                """ + body + """
                }
                """;
    }

    private void write(String fileName, String source) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client", fileName, source);
    }

    private static Artifact method(String name, String... parameterTypes) {
        return SpringLinkTestFixtures.javaMethod(API, name, List.of(parameterTypes));
    }

    private static Artifact jaxrs(String id, List<String> urlPatterns, List<String> httpMethods) {
        return jaxrs(id, urlPatterns, httpMethods, httpMethods.contains("GET") ? List.of("HEAD") : List.of());
    }

    /** The field shape {@code JaxrsEndpointArtifactExtractor} persists (lines 190-196). */
    private static Artifact jaxrs(String id, List<String> urlPatterns, List<String> httpMethods,
            List<String> derivedHttpMethods) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("httpMethods", List.copyOf(httpMethods));
        fields.put("urlPatterns", List.copyOf(urlPatterns));
        fields.put("derivedHttpMethods", List.copyOf(derivedHttpMethods));
        return artifact(id, "jaxrs.endpoint", fields);
    }

    private static Artifact spring(String id, List<String> urlPatterns, List<String> httpMethods) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("httpMethods", List.copyOf(httpMethods));
        fields.put("urlPatterns", List.copyOf(urlPatterns));
        return artifact(id, "spring.endpoint", fields);
    }

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        String qualifiedName = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/main/java/com/acme/api/Resource.java", 3, 3, "", "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", qualifiedName, qualifiedName, "summary " + id,
                id + " " + qualifiedName, "src/main/java/com/acme/api/Resource.java", fields, "test",
                "test-generation", List.of(evidence));
    }

    private LinkContext context(List<Artifact> artifacts) {
        return SpringLinkTestFixtures.context(SpringAnnotationTestFixtures.profile(project), artifacts);
    }

    private List<Link> extract(List<Artifact> artifacts) {
        return new FeignRequestLineLinkExtractor().extract(context(artifacts));
    }

    private static List<Diagnostic> codes(LinkContext context, String code) {
        return context.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    /** The 1-based line of the first line containing {@code needle} in {@code source}. */
    private static int lineOf(String source, String needle) {
        String[] lines = source.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(needle)) {
                return i + 1;
            }
        }
        throw new AssertionError("needle not in fixture: " + needle);
    }
}
