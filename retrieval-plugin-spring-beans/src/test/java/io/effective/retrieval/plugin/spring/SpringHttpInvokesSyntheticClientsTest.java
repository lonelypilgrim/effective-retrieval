package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 344 (ROADMAP #167, US3/P3) — {@code spring.http.invokes} for {@code @FeignClient} (S9) and Spring
 * {@code WebClient} (S7/S8/S10).
 *
 * <p><b>Every fixture in this class is SYNTHETIC, and that is a finding rather than a convenience.</b> The
 * twelve-corpus census at HEAD {@code 41d52378e} found <b>zero</b> {@code @FeignClient} files and <b>zero</b>
 * real Spring {@code WebClient} witnesses: keycloak's three {@code WebClient} hits are
 * {@code org.htmlunit.WebClient}, alfresco's one is a comment, and dhis2's one is a runtime variable. These
 * technologies are kept because they are the idiomatic modern Spring HTTP clients — a census is not the
 * world — but nothing in this file may be reported as corpus-validated, and no test here indexes
 * {@code ~/projects/samples}. That is why the class is named for its evidence and not for its subject.
 *
 * <p>Harness: the same hybrid as {@link SpringHttpInvokesLinkExtractorTest} — Java source STRINGS in a
 * {@code @TempDir} for the walker to parse, the REAL {@link SpringEndpointArtifactExtractor} run over that
 * same tree so the server patterns are genuinely composed, and hand-built {@code java.method} records for
 * the source lookup. Every mint assertion pins the SOURCE id (RC-003a): without it, a link sourced at the
 * Feign interface type or at the endpoint itself would satisfy the test.
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class SpringHttpInvokesSyntheticClientsTest {

    private static final String PING_PATH = "/api/system/ping";
    private static final String PING_ENDPOINT_ID = "spring.endpoint:com.acme.ping.PingController#ping()";

    // ===== S9: Feign (SYNTHETIC evidence only — zero @FeignClient files in twelve corpora) =====

    /**
     * SC-007 (SYNTHETIC) — a {@code @FeignClient} interface whose composed client path
     * ({@code path = "/api"} × {@code @GetMapping("/system/ping")}) equals a served contract mints exactly
     * one {@code INFERRED} link, sourced at the Feign method's own {@code java.method}.
     *
     * <p><b>The agreement oracle (D4/Q1):</b> {@code clientPath} is asserted equal to the ENDPOINT
     * ARTIFACT'S STORED {@code urlPatterns} entry, read back off the artifact — not against a second
     * hard-coded literal. Hard-coding both sides would let a drifted local copy of {@code composePaths} pass:
     * the client and server would agree with the test and disagree with each other. Reading the server's
     * stored value is what makes the two composition paths check each other.
     *
     * <p>The class segment is spelled with a TRAILING slash ({@code path = "/api/"}) so that
     * {@code stripTrailingSlash} is load-bearing: a duplicate that forgot it composes
     * {@code /api//system/ping} and rendezvouses with nothing. Tidy {@code "/api"} would have let plain
     * concatenation agree by luck, leaving the oracle testing only the join ORDER.
     *
     * <p><b>Which drifts this catches was MEASURED, not assumed</b> (a drifted local duplicate of
     * {@code composePaths} was run against each candidate spelling):
     * <ul>
     *   <li>{@code "/api/"} + {@code "system/ping"} — the slashes cancel exactly; the drift passed.</li>
     *   <li>{@code "api/"} + {@code "system/ping"} — also cancels, because the client's own
     *       {@code pathShaped} re-applies {@code normalizeLeading} to the COMPOSED string and repairs the
     *       missing leading slash downstream.</li>
     * </ul>
     * That last point is why the {@code normalizeLeading}-on-the-CLASS-segment arm is not discriminable
     * from a composed path at all, and why the method-segment arm gets its own test
     * ({@link #syntheticFeignMethodPathWithoutLeadingSlash_needsTheSharedNormalisation}) rather than being
     * folded in here.
     */
    @Test
    void sc007_syntheticFeign_clientPathEqualsStoredUrlPatterns(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/feign",
                "SystemFeignClient.java", """
                package com.acme.feign;

                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;

                @FeignClient(name = "system", path = "/api/")
                public interface SystemFeignClient {
                  @GetMapping("/system/ping")
                  String ping();
                }
                """);

        List<Artifact> endpoints = endpoints(project);
        // The Feign INTERFACE is never itself a spring.endpoint (the endpoint extractor skips interfaces),
        // so the only served contract in this tree is the controller's.
        assertThat(endpoints).singleElement()
                .satisfies(endpoint -> assertThat(endpoint.id()).isEqualTo(PING_ENDPOINT_ID));
        String storedPattern = storedUrlPattern(endpoints.get(0));

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.feign.SystemFeignClient", "ping", List.of())));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("spring.http.invokes");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.sourceId())
                .isEqualTo(ArtifactIds.javaMethod("com.acme.feign.SystemFeignClient", "ping", List.of()));
        assertThat(link.targetId()).isEqualTo(PING_ENDPOINT_ID);
        // Agreement, not restatement: the client's composed path IS the server's stored pattern.
        assertThat(link.fields())
                .containsEntry("clientPath", storedPattern)
                .containsEntry("matchedPattern", storedPattern);
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.reason()).isEqualTo("Spring HTTP client path recovered as S9");
            assertThat(evidence.sourcePath())
                    .isEqualTo("src/main/java/com/acme/feign/SystemFeignClient.java");
        });
    }

    /**
     * S9 (SYNTHETIC) — the second discriminable arm of the D4 agreement oracle: a method mapping with NO
     * leading slash under a class-level path that does NOT end in one. The shared
     * {@code normalizeLeading} has to run on the METHOD segment before the join, or the client composes
     * {@code /apisystem/ping}. Like SC-007 this asserts against the endpoint's STORED pattern, so a client
     * that drifted from the server is red rather than self-consistently wrong.
     */
    @Test
    void syntheticFeignMethodPathWithoutLeadingSlash_needsTheSharedNormalisation(@TempDir Path project)
            throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/feign",
                "UnslashedFeignClient.java", """
                package com.acme.feign;

                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;

                @FeignClient(name = "system", path = "/api")
                public interface UnslashedFeignClient {
                  @GetMapping("system/ping")
                  String ping();
                }
                """);

        String storedPattern = storedUrlPattern(endpoints(project).get(0));

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.feign.UnslashedFeignClient", "ping", List.of())));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId())
                .isEqualTo(ArtifactIds.javaMethod("com.acme.feign.UnslashedFeignClient", "ping", List.of()));
        assertThat(links.get(0).fields()).containsEntry("clientPath", storedPattern);
    }

    /**
     * S9 (SYNTHETIC) — {@code @FeignClient("system")} names a SERVICE, not a path: with no {@code path}
     * attribute the client path is the method mapping alone. A rule that folded the single member in as a
     * path segment would compose {@code /system/api/system/ping} and match nothing, so this pins that the
     * bare-value form still rendezvouses.
     */
    @Test
    void syntheticFeignWithoutClassLevelPath_composesTheMethodMappingAlone(@TempDir Path project)
            throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/feign",
                "BareFeignClient.java", """
                package com.acme.feign;

                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;

                @FeignClient("system")
                public interface BareFeignClient {
                  @GetMapping("/api/system/ping")
                  String ping();
                }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.feign.BareFeignClient", "ping", List.of())));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId())
                .isEqualTo(ArtifactIds.javaMethod("com.acme.feign.BareFeignClient", "ping", List.of()));
        assertThat(links.get(0).fields()).containsEntry("clientPath", PING_PATH);
    }

    /**
     * S9 (SYNTHETIC) — a Feign method with NO mapping annotation declares no request, exactly as a
     * mapping-less controller method produces no endpoint. The mapped sibling in the same interface mints,
     * so the zero is the rule and not a broken fixture.
     */
    @Test
    void syntheticFeignMappinglessMethod_mintsZeroLinksWhileTheMappedSiblingMints(@TempDir Path project)
            throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/feign",
                "MixedFeignClient.java", """
                package com.acme.feign;

                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;

                @FeignClient(name = "system")
                public interface MixedFeignClient {
                  String unmapped();

                  @GetMapping("/api/system/ping")
                  String ping();
                }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.feign.MixedFeignClient", "unmapped", List.of()),
                javaMethod("com.acme.feign.MixedFeignClient", "ping", List.of())));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId())
                .isEqualTo(ArtifactIds.javaMethod("com.acme.feign.MixedFeignClient", "ping", List.of()));
    }

    /**
     * S11 (SYNTHETIC) — the type annotation is matched by literal simple name. An interface with mapping
     * annotations but no {@code @FeignClient} is not a client; treating every mapped interface as one would
     * mint from ordinary API interfaces across a whole codebase.
     */
    @Test
    void mappedInterfaceWithoutFeignClientAnnotation_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/feign",
                "PlainApi.java", """
                package com.acme.feign;

                import org.springframework.web.bind.annotation.GetMapping;

                public interface PlainApi {
                  @GetMapping("/api/system/ping")
                  String ping();
                }
                """);

        assertThat(extract(project, withMethods(project,
                javaMethod("com.acme.feign.PlainApi", "ping", List.of())))).isEmpty();
    }

    // ===== S7/S8/S10: Spring WebClient (SYNTHETIC evidence only) =====

    /**
     * SC-008 (SYNTHETIC) — the IDIOMATIC chain {@code webClient.get().uri("/api/system/ping")} mints exactly
     * one {@code INFERRED} link.
     *
     * <p>FR-012a is the whole point of the shape: {@code .uri(…)}'s immediate receiver here is the
     * {@code RequestHeadersUriSpec} returned by {@code .get()}, NOT a {@code WebClient}. A rule reading the
     * immediate receiver would mint zero on every idiomatic site while still matching
     * {@code webClient.uri(…)} — a form the framework does not offer — so a criterion written against the
     * unchained shape would certify code no application contains.
     */
    @Test
    void sc008_syntheticWebClientGetUri_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "PingWebClient", """
                    return webClient.get().uri("/api/system/ping").retrieve().bodyToMono(String.class).block();
                """);

        assertSingleWebClientMint(project, "PingWebClient");
    }

    /**
     * SC-008 (SYNTHETIC) — the htmlunit refusal, COMPILATION-UNIT-WIDE (S10/FR-011). The SAME chain written
     * against {@code org.htmlunit.WebClient} mints zero. keycloak's three measured {@code WebClient} hits are
     * all this type; matching simple names without the guard would have minted HTTP contract edges from a
     * browser-automation harness.
     */
    @Test
    void sc008_htmlunitWebClientCu_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "HtmlUnitClient.java", """
                package com.acme.client;

                import org.htmlunit.WebClient;

                public class HtmlUnitClient {
                  private final WebClient webClient = new WebClient();

                  public String call() {
                    return webClient.get().uri("/api/system/ping").toString();
                  }
                }
                """);

        assertNoWebClientMint(project, "HtmlUnitClient");
    }

    /**
     * S10/FR-011 (SYNTHETIC) — the guard also fires on a FULLY-QUALIFIED use with no import at all, which is
     * the second half of "imports or fully-qualifies" and would be missed by an import-only check.
     */
    @Test
    void fullyQualifiedHtmlunitWithoutImport_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "FqnHtmlUnitClient.java", """
                package com.acme.client;

                public class FqnHtmlUnitClient {
                  private final org.htmlunit.WebClient webClient = new org.htmlunit.WebClient();

                  public String call() {
                    return webClient.get().uri("/api/system/ping").toString();
                  }
                }
                """);

        assertNoWebClientMint(project, "FqnHtmlUnitClient");
    }

    /**
     * S10/FR-011 (SYNTHETIC) — the guard is CU-wide by design, not per-receiver: a file holding BOTH a
     * Spring {@code WebClient} and an htmlunit one mints zero, a knowing under-fire chosen because
     * per-receiver disambiguation needs import-aware type resolution this plugin does not have. Stated here
     * as an executable decision so a later "improvement" that mints on the Spring receiver is a visible
     * change of contract rather than a silent one. No measured corpus file imports both.
     */
    @Test
    void compilationUnitImportingBothClients_mintsZeroLinksByDesign(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "BothClientsClient.java", """
                package com.acme.client;

                import org.springframework.web.reactive.function.client.WebClient;

                public class BothClientsClient {
                  private final WebClient webClient = WebClient.create();
                  private final org.htmlunit.WebClient browser = new org.htmlunit.WebClient();

                  public String call() {
                    return webClient.get().uri("/api/system/ping").retrieve().bodyToMono(String.class).block();
                  }
                }
                """);

        assertNoWebClientMint(project, "BothClientsClient");
    }

    /**
     * S8 (SYNTHETIC) — the URI-builder lambda: the path is recovered from a compile-time
     * {@code .path("<literal>")} inside {@code uri(b -> …)}. The evidence reason names S8 so a reader can
     * tell this recovery from the plain String overload.
     */
    @Test
    void s8_syntheticWebClientUriBuilderPath_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "BuilderWebClient", """
                    return webClient.get().uri(b -> b.path("/api/system/ping").build())
                        .retrieve().bodyToMono(String.class).block();
                """);

        Link link = assertSingleWebClientMint(project, "BuilderWebClient");
        assertThat(link.evidence()).singleElement().satisfies(evidence ->
                assertThat(evidence.reason()).isEqualTo("Spring HTTP client path recovered as S8"));
    }

    /**
     * S8 (SYNTHETIC) — a builder lambda folding a same-CU path CONSTANT resolves too; S8's recovery is the
     * same constant fold as S1, not a literal-only special case.
     */
    @Test
    void s8_syntheticWebClientUriBuilderPathConstant_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "BuilderConstantWebClient", """
                    return webClient.get().uri(b -> b.path(PING_PATH).build())
                        .retrieve().bodyToMono(String.class).block();
                """);

        assertSingleWebClientMint(project, "BuilderConstantWebClient");
    }

    /**
     * S5 (SYNTHETIC) — the measured dhis2 {@code RouteService.java:466} shape:
     * {@code .uri(uriBuilder -> URI.create(targetUri))}. The lambda carries no compile-time
     * {@code .path(…)} and {@code targetUri} is a runtime variable, so nothing is recovered and nothing is
     * minted. This is the only WebClient shape the census actually contains.
     */
    @Test
    void s5_syntheticWebClientUriCreateVariable_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "RuntimeUriWebClient", """
                    String targetUri = System.getenv("TARGET");
                    return webClient.get().uri(uriBuilder -> java.net.URI.create(targetUri))
                        .retrieve().bodyToMono(String.class).block();
                """);

        assertNoWebClientMint(project, "RuntimeUriWebClient");
    }

    /**
     * S8 (SYNTHETIC) — TWO recoverable {@code .path(…)} calls in one builder do not compose into one path,
     * and picking either would be a guess. Refused, mirroring the ambiguous-receiver rule.
     */
    @Test
    void s8_twoRecoverablePathCallsInOneBuilder_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "DoublePathWebClient", """
                    return webClient.get().uri(b -> b.path("/api/system/ping").path("/api/other").build())
                        .retrieve().bodyToMono(String.class).block();
                """);

        assertNoWebClientMint(project, "DoublePathWebClient");
    }

    /**
     * FR-012a (SYNTHETIC) — the chain ROOT is what is typed. A chain whose root is declared as something
     * other than {@code WebClient} mints nothing, even though the {@code .get().uri(…)} chain is
     * character-identical to the matching fixture. Without this, "walk to the root" could be satisfied by
     * ignoring the root's type altogether.
     */
    @Test
    void chainRootThatIsNotAWebClient_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "OtherRootClient.java", """
                package com.acme.client;

                public class OtherRootClient {
                  private final Object webClient = new Object();

                  public String call() {
                    return webClient.get().uri("/api/system/ping").retrieve().bodyToMono(String.class).block();
                  }
                }
                """);

        assertNoWebClientMint(project, "OtherRootClient");
    }

    /**
     * FR-012a (SYNTHETIC) — intermediate chain method names are UNCONSTRAINED: {@code post} reaches
     * {@code .uri(…)} exactly as {@code get} does, and matching is path-only (FR-015), so a POST client
     * rendezvouses with a GET contract. Stated, not accidental.
     */
    @Test
    void webClientPostChain_isAlsoARecognisedSite(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "PostWebClient", """
                    return webClient.post().uri("/api/system/ping").retrieve().bodyToMono(String.class).block();
                """);

        Link link = assertSingleWebClientMint(project, "PostWebClient");
        assertThat(link.fields()).doesNotContainKey("clientMethod");
    }

    /** FR-013 (SYNTHETIC) — {@code uri} is the ONLY URI-supplying WebClient method; {@code url} is not. */
    @Test
    void webClientNonUriMethod_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "UrlMethodWebClient", """
                    return webClient.get().url("/api/system/ping").retrieve().bodyToMono(String.class).block();
                """);

        assertNoWebClientMint(project, "UrlMethodWebClient");
    }

    /**
     * FR-022 / S18 (SYNTHETIC) — the single-assignment local rule is a property of URI-ARGUMENT recovery,
     * not of {@code RestTemplate}. The same {@code String url = base + PING_PATH} shape reaching a
     * {@code WebClient} chain's {@code .uri(url)} mints too, because both families route through the one
     * recovery path. Written because "applies to RestTemplate only" would be an invisible asymmetry: the
     * shared helper makes it true, and nothing else would notice if a later change made it false.
     */
    @Test
    void s18_webClientChainWithSingleAssignmentLocal_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "S18WebClient", """
                    String url = "http://remote" + PING_PATH;
                    return webClient.get().uri(url).retrieve().bodyToMono(String.class).block();
                """);

        Link link = assertSingleWebClientMint(project, "S18WebClient");
        assertThat(link.evidence()).singleElement().satisfies(evidence ->
                assertThat(evidence.reason()).isEqualTo("Spring HTTP client path recovered as S18"));
    }

    /**
     * FR-022 (SYNTHETIC) — and the refusal travels with it: reassigning the local drops the WebClient site
     * back to S5. Without this the WebClient positive above could be passing through a rule with no guard.
     */
    @Test
    void s18_webClientChainWithReassignedLocal_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSpringWebClient(project, "ReassignedWebClient", """
                    String url = "http://remote" + PING_PATH;
                    url = "http://remote/api/other";
                    return webClient.get().uri(url).retrieve().bodyToMono(String.class).block();
                """);

        assertNoWebClientMint(project, "ReassignedWebClient");
    }

    // ===== fixtures =====

    private static void writePingController(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/ping",
                "PingController.java", """
                package com.acme.ping;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class PingController {
                  @GetMapping("/api/system/ping")
                  public String ping() {
                    return "pong";
                  }
                }
                """);
    }

    /** A one-method Spring {@code WebClient} holder in {@code com.acme.client} with the path constant. */
    private static void writeSpringWebClient(Path project, String simpleName, String body) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                simpleName + ".java", """
                package com.acme.client;

                import org.springframework.web.reactive.function.client.WebClient;

                public class %s {
                  private static final String PING_PATH = "/api/system/ping";
                  private final WebClient webClient = WebClient.create();

                  public String call() {
                %s  }
                }
                """.formatted(simpleName, body));
    }

    // ===== harness =====

    private static List<Artifact> endpoints(Path project) {
        return new SpringEndpointArtifactExtractor().extract(project, null, p -> true);
    }

    private static List<Artifact> withMethods(Path project, Artifact... methods) {
        List<Artifact> artifacts = new ArrayList<>(endpoints(project));
        artifacts.addAll(List.of(methods));
        return artifacts;
    }

    private static Artifact javaMethod(String declaringClass, String name, List<String> parameterTypes) {
        return SpringLinkTestFixtures.javaMethod(declaringClass, name, parameterTypes);
    }

    private static List<Link> extract(Path project, List<Artifact> artifacts) {
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts);
        return new SpringHttpInvokesLinkExtractor().extract(context);
    }

    /** The endpoint artifact's single stored {@code urlPatterns} entry, read back off the artifact. */
    private static String storedUrlPattern(Artifact endpoint) {
        List<String> patterns = SpringBeanIndex.stringListField(endpoint, "urlPatterns");
        assertThat(patterns).hasSize(1);
        return patterns.get(0);
    }

    /** Asserts exactly one WebClient mint, pinning source id, target id and both link fields (RC-003a). */
    private static Link assertSingleWebClientMint(Path project, String clientSimpleName) {
        String declaringClass = "com.acme.client." + clientSimpleName;
        List<Link> links = extract(project,
                withMethods(project, javaMethod(declaringClass, "call", List.of())));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.sourceId()).isEqualTo(ArtifactIds.javaMethod(declaringClass, "call", List.of()));
        assertThat(link.targetId()).isEqualTo(PING_ENDPOINT_ID);
        assertThat(link.fields()).containsOnlyKeys("clientPath", "matchedPattern")
                .containsEntry("clientPath", PING_PATH)
                .containsEntry("matchedPattern", PING_PATH);
        return link;
    }

    /**
     * Asserts zero mints for a fixture that is otherwise complete — the endpoint really is indexed and the
     * enclosing {@code java.method} really is present, so the zero is the refusal under test.
     */
    private static void assertNoWebClientMint(Path project, String clientSimpleName) {
        String declaringClass = "com.acme.client." + clientSimpleName;
        List<Artifact> artifacts = withMethods(project, javaMethod(declaringClass, "call", List.of()));
        assertThat(artifacts).extracting(Artifact::id).contains(PING_ENDPOINT_ID);
        assertThat(artifacts).extracting(Artifact::id)
                .contains(ArtifactIds.javaMethod(declaringClass, "call", List.of()));

        assertThat(extract(project, artifacts)).isEmpty();
    }
}
