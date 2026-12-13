package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 344 (ROADMAP #167, US1/P1) — {@code spring.http.invokes}: the RestTemplate client → route
 * rendezvous.
 *
 * <p><b>Harness shape is a HYBRID and that is load-bearing.</b> The plugin's {@code @TempDir} convention
 * ({@code SpringEndpointArtifactExtractorTest}) runs ONE artifact extractor and therefore yields only
 * {@code spring.endpoint} artifacts — no {@code java.method}. A {@link SpringHttpInvokesLinkExtractor}
 * test that cloned it verbatim would hand the join an artifact list with no method artifacts, RC-003's
 * lookup would find nothing, and every mint case would fail for the wrong reason. So each test writes
 * Java source STRINGS into a {@code @TempDir} for the walker to parse, runs the REAL
 * {@link SpringEndpointArtifactExtractor} over that same tree to produce genuine composed
 * {@code urlPatterns} (this is also the D4 agreement oracle — no hard-coded server path on both sides),
 * and hands the resulting artifacts plus hand-built {@code java.method} records to the extractor through
 * a {@link LinkContext}.
 *
 * <p>Every mint case asserts the SOURCE id as well as the target id, {@code clientPath} and
 * {@code matchedPattern} (RC-003a): a link whose source were the controller, the endpoint, or the
 * enclosing class would satisfy a target-only assertion.
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class SpringHttpInvokesLinkExtractorTest {

    private static final String PING_PATH = "/api/system/ping";
    private static final String PING_ENDPOINT_ID = "spring.endpoint:com.acme.ping.PingController#ping()";

    // ===== SC-001 / SC-002: Witness A mints, and an unresolvable sibling site does not =====

    /**
     * SC-001 / FR-021 (S1) — Witness A: {@code settings.getRemoteInstanceUrl() + PING_PATH} where
     * {@code PING_PATH} is a same-compilation-unit {@code static final String} with a String-literal
     * initializer. Exactly one {@code INFERRED} link, sourced at the ENCLOSING java.method.
     */
    @Test
    void witnessA_s1ConstantConcat_mintsExactlyOneInferredLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")),
                javaMethod("com.acme.sync.SyncUtils", "pingUnresolved", List.of("String"))));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("spring.http.invokes");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.sourceId())
                .isEqualTo(ArtifactIds.javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(link.targetId()).isEqualTo(PING_ENDPOINT_ID);
        assertThat(link.id()).isEqualTo(link.sourceId() + ":spring.http.invokes:" + link.targetId());
        assertThat(link.fields()).containsOnlyKeys("clientPath", "matchedPattern")
                .containsEntry("clientPath", PING_PATH)
                .containsEntry("matchedPattern", PING_PATH);
        assertThat(link.producer()).isEqualTo("spring-beans");
    }

    /** FR-017/FR-017b/RC-006 — evidence is on the recovered-path span, names the S-row, snippet is "". */
    @Test
    void witnessA_evidenceIsExactRangeOnTheRecoveredPathNamingTheShape(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("spring-beans");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/sync/SyncUtils.java");
            assertThat(evidence.snippet()).isEmpty();
            assertThat(evidence.reason()).isEqualTo("Spring HTTP client path recovered as S1");
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
            // The PING_PATH occurrence AT THE CALL SITE, not the constant declaration and not the method.
            assertThat(evidence.lineStart()).isEqualTo(12);
            assertThat(evidence.lineEnd()).isEqualTo(12);
        });
    }

    /**
     * SC-002 — an unresolvable variable URI argument mints zero links FROM THAT SITE. The site sits in a
     * DIFFERENT enclosing method than Witness A (the link source is the enclosing {@code java.method}, so
     * a same-method site would be indistinguishable), and Witness A's mint in the same tree is what stops
     * this criterion being true-by-construction.
     */
    @Test
    void sameTree_unresolvableVariable_mintsZeroLinksFromThatSite(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")),
                javaMethod("com.acme.sync.SyncUtils", "pingUnresolved", List.of("String"))));

        String unresolvedSource =
                ArtifactIds.javaMethod("com.acme.sync.SyncUtils", "pingUnresolved", List.of("String"));
        assertThat(links).extracting(Link::sourceId).doesNotContain(unresolvedSource);
        assertThat(links).hasSize(1); // paired with SC-001: the extractor is not simply minting nothing.
    }

    // ===== S2 / S4 / S12 recovery shapes =====

    /** FR-004 S2 — inline trailing path fragment: {@code base + "/api/system/ping"}. */
    @Test
    void s2_inlineBasePlusPathLiteral_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S2Client", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api/system/ping", String.class);
                  }
                """);

        assertSingleMint(project, "S2Client", "call", List.of("String"));
    }

    /** FR-004 S4 — the constant passed directly, with no {@code +}. */
    @Test
    void s4_constantPassedDirectly_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S4Client", """
                  public String call(String base) {
                    return restTemplate.getForObject(PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "S4Client", "call", List.of("String"));
    }

    /** FR-004 S3 — a path-shaped whole literal (empty as a RENDEZVOUS set in the census, still mapped). */
    @Test
    void s3_pathShapedLiteral_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S3Client", """
                  public String call() {
                    return restTemplate.getForObject("/api/system/ping", String.class);
                  }
                """);

        assertSingleMint(project, "S3Client", "call", List.of());
    }

    /** FR-004 S12 — exactly ONE {@code URI.create(x)} unwrap is recognised, then S1 applies to {@code x}. */
    @Test
    void s12_singleUriCreateUnwrap_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S12Client", """
                  public String call(String base) {
                    return restTemplate.getForObject(URI.create(base + PING_PATH), String.class);
                  }
                """);

        Link link = assertSingleMint(project, "S12Client", "call", List.of("String"));
        assertThat(link.evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo("Spring HTTP client path recovered as S12"));
    }

    /**
     * FR-004 S12 — a SECOND, nested unwrap is unresolvable (falls to S5). The fixture is a deliberate
     * AST-shape probe rather than compilable Java: this extractor is a parser, never a type checker, and
     * the rule under test is the unwrap-DEPTH guard, which only a directly nested wrapper can reach.
     */
    @Test
    void s12_nestedUnwrap_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S12NestedClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(URI.create(URI.create(base + PING_PATH)), String.class);
                  }
                """);

        assertNoMint(project, "S12NestedClient", "call", List.of("String"));
    }

    /**
     * FR-022 — S18 is refused INSIDE an S12 unwrap. {@code URI.create(url)} where {@code url} is a
     * same-method single-assignment local that WOULD mint as a direct argument must mint zero: the
     * unwrap recovers its inner expression with locals disallowed, which is what bounds S18 to one
     * hop and makes {@code a = b; b = a} cycles structurally impossible.
     *
     * <p>Pinned because the diff gate observed the bound was implemented but unpinned — and on this
     * feature four separate "oracles" that were never run turned out to certify nothing. The paired
     * positive below is what stops this from passing vacuously: the SAME local mints exactly one link
     * when passed directly, so a zero here is the unwrap refusal and not a broken fixture.
     */
    @Test
    void s18_insideS12Unwrap_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S18UnwrapClient", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    return restTemplate.getForObject(URI.create(url), String.class);
                  }
                """);

        assertNoMint(project, "S18UnwrapClient", "call", List.of("String"));
    }

    /** The paired positive for {@link #s18_insideS12Unwrap_mintsZeroLinks} — same local, passed directly. */
    @Test
    void s18_sameLocalPassedDirectly_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S18DirectPairClient", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        Link link = assertSingleMint(project, "S18DirectPairClient", "call", List.of("String"));
        assertThat(link.evidence()).singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo("Spring HTTP client path recovered as S18"));
    }

    /** FR-004 S12 — the {@code new URI(x)} constructor form of the single unwrap. */
    @Test
    void s12_newUriConstructorUnwrap_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S12NewUriClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(new URI(base + PING_PATH), String.class);
                  }
                """);

        assertSingleMint(project, "S12NewUriClient", "call", List.of("String"));
    }

    /** FR-004 S12 — the {@code new URL(x)} constructor form of the single unwrap. */
    @Test
    void s12_newUrlConstructorUnwrap_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S12NewUrlClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(new URL(base + PING_PATH), String.class);
                  }
                """);

        assertSingleMint(project, "S12NewUrlClient", "call", List.of("String"));
    }

    // ===== FR-005: what counts as a foldable constant =====

    /**
     * FR-005 — a LOCAL {@code final String} with a String-literal initializer folds too, not just a
     * {@code static final} field. Spelled out in the requirement and otherwise unpinned.
     */
    @Test
    void localFinalStringConstant_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "LocalConstantClient", """
                  public String call(String base) {
                    final String path = "/api/system/ping";
                    return restTemplate.getForObject(base + path, String.class);
                  }
                """);

        assertSingleMint(project, "LocalConstantClient", "call", List.of("String"));
    }

    /** FR-005 — a field constant must be {@code static final}; a merely-{@code final} field does not fold. */
    @Test
    void nonStaticFinalFieldConstant_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "InstanceConstantClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class InstanceConstantClient {
                  private final String pingPath = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + pingPath, String.class);
                  }
                }
                """);

        assertNoMint(project, "InstanceConstantClient", "call", List.of("String"));
    }

    /** FR-005 — a non-final local is not a constant, even with a String-literal initializer. */
    @Test
    void nonFinalLocalWithLiteralInitializer_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "MutableLocalClient", """
                  public String call(String base) {
                    String path = "/api/system/ping";
                    return restTemplate.getForObject(base + path, String.class);
                  }
                """);

        assertNoMint(project, "MutableLocalClient", "call", List.of("String"));
    }

    // ===== FR-022 / S18: a local variable assigned exactly once in the same method =====

    /**
     * <b>FR-022 / S18 — the real Witness A shape</b>, modelled on dhis2-core {@code SyncUtils.java}: the
     * concatenation is assigned to a LOCAL at {@code :284} and the LOCAL is what reaches
     * {@code restTemplate.exchange(...)} at {@code :298}, fourteen lines later. This is the shape SC-011
     * measured on the corpus after P1–P4 shipped, and it returned {@code impact.no_dependents} because
     * S5 refused it.
     *
     * <p>Unrelated statements sit between the assignment and the call, as they do in the real file, so a
     * rule that only looked at the immediately-preceding statement would fail here. One of those
     * statements REASSIGNS a different local ({@code attempt}); the refusal is name-scoped, not
     * method-scoped, and this fixture is what says so.
     */
    @Test
    void s18_localAssignedOnceFromConstantConcat_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S18Client", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    int attempt = 0;
                    java.util.Map<String, String> headers = new java.util.HashMap<>();
                    headers.put("Accept", "text/plain");
                    attempt = attempt + 1;
                    return restTemplate.exchange(url, org.springframework.http.HttpMethod.GET, null,
                        String.class).getBody();
                  }
                """);

        Link link = assertSingleMint(project, "S18Client", "call", List.of("String"));
        // FR-017b: the S-row is named on the evidence, so an S18 hop is distinguishable from a direct fold.
        assertThat(link.evidence()).singleElement().satisfies(evidence ->
                assertThat(evidence.reason()).isEqualTo("Spring HTTP client path recovered as S18"));
    }

    /**
     * FR-022 — reassigned BEFORE the call: the local no longer carries one compile-time value, so the site
     * falls back to S5. This is the case the single-assignment guard exists for; deleting that guard makes
     * this test mint 1 (verified by sabotage), which is what makes the guard falsifiable rather than
     * decorative.
     */
    @Test
    void s18_localReassignedBeforeTheCall_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "ReassignedBeforeClient", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    url = base + "/api/other";
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        assertNoMint(project, "ReassignedBeforeClient", "call", List.of("String"));
    }

    /**
     * FR-022 — reassigned AFTER the call is <b>also</b> zero, and that is a decision, not an oversight.
     * Single-assignment is measured across the whole method body because this extractor performs NO
     * control-flow analysis: it cannot tell whether a textually-later {@code url = …} executes before the
     * call on some path (a loop, a retry). Accepting "assigned only after" would be a flow claim nothing
     * in this extractor can justify, so the textual position of the second assignment is ignored.
     */
    @Test
    void s18_localReassignedAfterTheCall_alsoMintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "ReassignedAfterClient", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    String body = restTemplate.getForObject(url, String.class);
                    url = base + "/api/other";
                    return body + url;
                  }
                """);

        assertNoMint(project, "ReassignedAfterClient", "call", List.of("String"));
    }

    /**
     * FR-022 — a COMPOUND assignment is an assignment. {@code AssignExpr} models {@code +=} with an
     * operator rather than a distinct node type, so a check that matched only {@code Operator.ASSIGN}
     * would read this as a use and mint the pre-append path.
     */
    @Test
    void s18_localCompoundAssigned_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "CompoundAssignClient", """
                  public String call(String base) {
                    String url = base + PING_PATH;
                    url += "/detail";
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        assertNoMint(project, "CompoundAssignClient", "call", List.of("String"));
    }

    /**
     * FR-022 — a METHOD PARAMETER stays refused. This is the shape of the OTHER three measured dhis2
     * client sites ({@code DefaultSynchronizationManager:191}, {@code SmsGateway:112},
     * {@code HtmlPushAnalyticsJob:195}): resolving them is inter-procedural, deliberately out of scope,
     * and a parameter named identically to a foldable constant must not borrow that constant's value.
     */
    @Test
    void s18_methodParameter_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "ParameterUrlClient", """
                  public String call(String url) {
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        assertNoMint(project, "ParameterUrlClient", "call", List.of("String"));
    }

    /**
     * FR-022 — single assignment is necessary but not sufficient: the initializer must ITSELF recover
     * under S1–S4/S12/S13. A runtime expression recovers nothing, so the local recovers nothing.
     */
    @Test
    void s18_localFromUnrecoverableExpression_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "RuntimeLocalClient", """
                  public String call(String base) {
                    String url = System.getenv("PING_URL");
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        assertNoMint(project, "RuntimeLocalClient", "call", List.of("String"));
    }

    /**
     * FR-022 — "declared in the same method" excludes a FIELD. The field here is non-{@code static},
     * non-{@code final} and holds the matching path verbatim, so it would mint under any rule that let
     * S18 fall through to enclosing scopes — and FR-005 already decided that only a {@code static final}
     * field with a literal initializer folds (S4). S18 must not become a second, laxer field rule.
     */
    @Test
    void s18_nameDeclaredOutsideTheMethod_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "FieldUrlClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class FieldUrlClient {
                  private String url = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call() {
                    return restTemplate.getForObject(url, String.class);
                  }
                }
                """);

        assertNoMint(project, "FieldUrlClient", "call", List.of());
    }

    /**
     * FR-022 — a local initialized from ANOTHER local does not chain. S18 recovers its initializer with
     * S18 switched off, which is what bounds the rule to a single hop: there is no chain to walk and
     * therefore no cycle ({@code String a = b; String b = a;}) to guard against separately.
     */
    @Test
    void s18_localInitializedFromAnotherLocal_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "ChainedLocalClient", """
                  public String call(String base) {
                    String first = base + PING_PATH;
                    String url = first;
                    return restTemplate.getForObject(url, String.class);
                  }
                """);

        assertNoMint(project, "ChainedLocalClient", "call", List.of("String"));
    }

    /** FR-007 — client-side normalisation is {@code normalizeLeading}, the SAME helper the server used (D4). */
    @Test
    void constantWithoutLeadingSlashIsNormalisedBeforeMatching(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "NoLeadingSlashClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class NoLeadingSlashClient {
                  private static final String PING_PATH = "api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        // clientPath is the NORMALISED form, and it is what matched the stored pattern.
        assertSingleMint(project, "NoLeadingSlashClient", "call", List.of("String"));
    }

    /** FR-004 S6 — the {@code ://} refusal applies to a folded CONSTANT, not only to an inline literal. */
    @Test
    void s6_constantHoldingAbsoluteUri_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "AbsoluteConstantClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class AbsoluteConstantClient {
                  private static final String PING_URL = "https://example.invalid/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call() {
                    return restTemplate.getForObject(PING_URL, String.class);
                  }
                }
                """);

        assertNoMint(project, "AbsoluteConstantClient", "call", List.of());
    }

    /** Edge Cases — an empty recovered path and a bare {@code "/"} are not path-shaped; neither mints. */
    @Test
    void emptyAndBareRootPaths_mintZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "DegeneratePathClient", """
                  public String empty(String base) {
                    return restTemplate.getForObject(base + "", String.class);
                  }

                  public String root(String base) {
                    return restTemplate.getForObject(base + "/", String.class);
                  }
                """);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.client.DegeneratePathClient", "empty", List.of("String")),
                javaMethod("com.acme.client.DegeneratePathClient", "root", List.of("String")));

        assertThat(extract(project, artifacts)).isEmpty();
    }

    // ===== receiver shapes =====

    /** FR-012 — the immediate receiver may be {@code this.}-qualified. */
    @Test
    void thisQualifiedReceiver_mintsOneLink(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "ThisReceiverClient", """
                  public String call(String base) {
                    return this.restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "ThisReceiverClient", "call", List.of("String"));
    }

    /** D5 — a local receiver shadows the field of the same name, and it is the LOCAL type that decides. */
    @Test
    void localReceiverShadowingAFieldIsTypedFromTheLocal(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "ShadowedReceiverClient.java", """
                package com.acme.client;

                public class ShadowedReceiverClient {
                  private static final String PING_PATH = "/api/system/ping";
                  private final Object restTemplate = new Object();

                  public String call(String base) {
                    org.springframework.web.client.RestTemplate restTemplate =
                        new org.springframework.web.client.RestTemplate();
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        // The FIELD is an Object; only the local shadowing it is a RestTemplate. A field-first rule would
        // mint nothing here, and a rule ignoring the local's package qualifier would not resolve it either.
        assertSingleMint(project, "ShadowedReceiverClient", "call", List.of("String"));
    }

    /** D5 — two same-named locals with different declared types is ambiguous: no link, no guess. */
    @Test
    void ambiguousReceiverType_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "AmbiguousReceiverClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class AmbiguousReceiverClient {
                  private static final String PING_PATH = "/api/system/ping";

                  public String call(String base) {
                    if (base.isEmpty()) {
                      Object restTemplate = new Object();
                      return String.valueOf(restTemplate);
                    }
                    RestTemplate restTemplate = new RestTemplate();
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        assertNoMint(project, "AmbiguousReceiverClient", "call", List.of("String"));
    }

    /** FR-012 — a bare call with no receiver at all is not a recognised client site. */
    @Test
    void callWithNoReceiver_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "NoReceiverClient", """
                  public String call(String base) {
                    return getForObject(base + PING_PATH, String.class);
                  }

                  private String getForObject(String url, Class<?> type) {
                    return url;
                  }
                """);

        assertNoMint(project, "NoReceiverClient", "call", List.of("String"));
    }

    // ===== FR-013 breadth and link identity =====

    /**
     * FR-013 — the closed method list is not one name: {@code exchange} and {@code postForObject} are
     * client sites too, each sourced at its own enclosing method.
     */
    @Test
    void otherClosedListMethods_areRecognisedClientSites(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "VerbsClient", """
                  public String exchangeCall(String base) {
                    return restTemplate.exchange(base + PING_PATH, null, null, String.class);
                  }

                  public String postCall(String base) {
                    return restTemplate.postForObject(base + PING_PATH, null, String.class);
                  }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.VerbsClient", "exchangeCall", List.of("String")),
                javaMethod("com.acme.client.VerbsClient", "postCall", List.of("String"))));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::sourceId).containsExactlyInAnyOrder(
                ArtifactIds.javaMethod("com.acme.client.VerbsClient", "exchangeCall", List.of("String")),
                ArtifactIds.javaMethod("com.acme.client.VerbsClient", "postCall", List.of("String")));
        assertThat(links).extracting(Link::targetId).containsOnly(PING_ENDPOINT_ID);
        // FR-015: matching is path-only, so the POST site links to the GET endpoint. Stated, not accidental.
        assertThat(links).allSatisfy(link -> assertThat(link.fields()).doesNotContainKey("clientMethod"));
    }

    /**
     * FR-016 — the link id is {@code sourceId:type:targetId}, which carries NO call-site discriminator. Two
     * recognised calls in the SAME method to the SAME endpoint therefore produce two links sharing one id,
     * each with its own evidence span; core's {@code Link.merge} folds same-id links and unions their
     * evidence. Pinned so the id shape's consequence is visible rather than discovered downstream.
     */
    @Test
    void twoCallsInOneMethodToOneEndpointShareTheLinkIdAndKeepDistinctEvidence(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeClient(project, "RepeatedCallClient", """
                  public String call(String base) {
                    restTemplate.getForObject(base + PING_PATH, String.class);
                    return restTemplate.getForObject(base + "/api/system/ping", String.class);
                  }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.RepeatedCallClient", "call", List.of("String"))));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::id).containsOnly(
                ArtifactIds.javaMethod("com.acme.client.RepeatedCallClient", "call", List.of("String"))
                        + ":spring.http.invokes:" + PING_ENDPOINT_ID);
        assertThat(links).flatExtracting(Link::evidence).extracting(e -> e.lineStart())
                .doesNotHaveDuplicates();
        assertThat(Link.merge(links).evidence()).hasSize(2);
    }

    /**
     * RC-003 — the parameter spelling used to narrow the overload set is
     * {@code JavaDeclarationArtifactFactory}'s, which marks a varargs parameter {@code Type...}. Writing
     * the raw {@code getType().asString()} instead would spell it {@code String} and match nothing.
     */
    @Test
    void varargsEnclosingMethod_sourcesTheVarargsSpelling(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "VarargsClient", """
                  public String call(String base, String... headers) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.VarargsClient", "call", List.of("String", "String..."))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(
                ArtifactIds.javaMethod("com.acme.client.VarargsClient", "call", List.of("String", "String...")));
        assertThat(links.get(0).targetId()).isEqualTo(PING_ENDPOINT_ID);
    }

    /**
     * RC-003 — the source is pinned to {@code java.method}. A client call in a CONSTRUCTOR has no enclosing
     * {@code java.method}, so it mints nothing (it must not silently attribute to the class, nor to some
     * other method of the same type). The sibling method in the same class mints, so the zero is the rule.
     */
    @Test
    void callInsideConstructor_mintsZeroLinksWhileASiblingMethodStillMints(@TempDir Path project)
            throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "ConstructorCallClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class ConstructorCallClient {
                  private static final String PING_PATH = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public ConstructorCallClient(String base) {
                    restTemplate.getForObject(base + PING_PATH, String.class);
                  }

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.ConstructorCallClient", "call", List.of("String")),
                SpringLinkTestFixtures.javaClass("com.acme.client.ConstructorCallClient")));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(
                ArtifactIds.javaMethod("com.acme.client.ConstructorCallClient", "call", List.of("String")));
    }

    /** RC-003 — a call in a NESTED type is sourced at {@code Outer.Inner#method}, not at the outer type. */
    @Test
    void nestedClassEnclosingType_sourcesTheNestedTypeMethod(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "OuterClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class OuterClient {

                  public static class Inner {
                    private static final String PING_PATH = "/api/system/ping";
                    private final RestTemplate restTemplate = new RestTemplate();

                    public String call(String base) {
                      return restTemplate.getForObject(base + PING_PATH, String.class);
                    }
                  }
                }
                """);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.OuterClient.Inner", "call", List.of("String")),
                javaMethod("com.acme.client.OuterClient", "call", List.of("String"))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(
                ArtifactIds.javaMethod("com.acme.client.OuterClient.Inner", "call", List.of("String")));
    }

    /** The link carries the run's generation id from the profile, like every other link this plugin mints. */
    @Test
    void mintedLinkCarriesTheProfileGenerationId(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(links).singleElement()
                .satisfies(link -> assertThat(link.generationId()).isEqualTo("spring-test-generation"));
    }

    // ===== refusals implemented in P1 =====

    /**
     * FR-004 S13 — only the RIGHTMOST operand of a {@code +} chain is considered, so
     * {@code base + "/api" + "/ping"} recovers {@code /ping}, which is equal to no stored pattern. Zero
     * links. (It must also not PREFIX-match; the prefix oracle proper is P2.)
     */
    @Test
    void s13_chainedPlus_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13Client", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api" + "/ping", String.class);
                  }
                """);

        assertNoMint(project, "S13Client", "call", List.of("String"));
    }

    /**
     * FR-004 S13a — the discarded left operand is itself a compile-time LITERAL, so discarding it is a lie
     * about the request: {@code "/legacy" + PING_PATH} requests {@code /legacy/api/system/ping}, which is a
     * DIFFERENT contract from the indexed {@code /api/system/ping}. Zero links.
     *
     * <p>The whole fixture tree is otherwise live — {@link #assertNoMint} proves the endpoint and the
     * enclosing {@code java.method} are both indexed — so this zero is the refusal, not a missing artifact.
     */
    @Test
    void s13a_compileTimeLiteralPrefix_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aLiteralClient", """
                  public String call() {
                    return restTemplate.getForObject("/legacy" + PING_PATH, String.class);
                  }
                """);

        assertNoMint(project, "S13aLiteralClient", "call", List.of());
    }

    /**
     * FR-004 S13a — the same refusal when the discarded prefix is a same-compilation-unit CONSTANT rather
     * than an inline literal. The gate is FR-005 resolvability, not the syntactic shape of the operand.
     */
    @Test
    void s13a_compileTimeConstantPrefix_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aConstantClient", """
                  private static final String LEGACY = "/legacy";

                  public String call() {
                    return restTemplate.getForObject(LEGACY + PING_PATH, String.class);
                  }
                """);

        assertNoMint(project, "S13aConstantClient", "call", List.of());
    }

    /**
     * FR-004 S13a — the refusal is bounded by what it can PROVE. An EMPTY compile-time prefix provably does
     * not change the requested path, so it still mints; a refusal here would be an under-fire with no defect
     * behind it. This is the arm that stops S13a from being "refuse whenever there is a {@code +}".
     */
    @Test
    void s13a_emptyCompileTimePrefix_stillMints(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aEmptyClient", """
                  public String call() {
                    return restTemplate.getForObject("" + PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "S13aEmptyClient", "call", List.of());
    }

    /**
     * FR-004 S13a — Witness A must survive: {@code base + PING_PATH} where {@code base} is a PARAMETER folds
     * to nothing at compile time, so the discard stays sound and the link is still minted. Without this the
     * S13a refusal could have been "always refuse" and the three tests above would not have noticed.
     */
    @Test
    void s13a_runtimePrefix_stillMints(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aRuntimeClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "S13aRuntimeClient", "call", List.of("String"));
    }

    /**
     * FR-004 S13a — a PARTLY compile-time chain: {@code base + "/api" + PING_PATH} has a left operand
     * {@code (base + "/api")} that does NOT fold, because {@code base} is runtime. The recursion must return
     * empty for the whole left rather than for its rightmost piece, so this still mints against the
     * rightmost operand's contract.
     */
    @Test
    void s13a_partlyCompileTimeChain_stillMints(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aPartialClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api" + PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "S13aPartialClient", "call", List.of("String"));
    }

    /**
     * FR-004 S13a — a bare absolute base is NOT refused. {@code "http://remote"} folds at compile time, but
     * it contributes AUTHORITY characters, not path characters: that request really does have path
     * {@code /api/system/ping}, on a host FR-014 explicitly declines to assert. Refusing it would be an
     * under-fire, and it would have broken the standing synthetic WebClient S18 fixture.
     */
    @Test
    void s13a_absoluteBasePrefix_stillMints(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aAbsoluteBaseClient", """
                  public String call() {
                    return restTemplate.getForObject("http://remote" + PING_PATH, String.class);
                  }
                """);

        assertSingleMint(project, "S13aAbsoluteBaseClient", "call", List.of());
    }

    /**
     * FR-004 S13a — but the carve-out stops at the AUTHORITY. {@code "http://remote/legacy" + PING_PATH}
     * really does request {@code /legacy/api/system/ping}, so it is refused like any other path prefix.
     * Paired with the test above, this is what stops the {@code ://} carve-out from being a blanket
     * exemption that reopens the whole over-fire.
     */
    @Test
    void s13a_absoluteBaseWithPathSegment_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S13aAbsoluteWithPathClient", """
                  public String call() {
                    return restTemplate.getForObject("http://remote/legacy" + PING_PATH, String.class);
                  }
                """);

        assertNoMint(project, "S13aAbsoluteWithPathClient", "call", List.of());
    }

    /** FR-004 S6 — an argument containing {@code ://} recovers NOTHING; no path is extracted from it. */
    @Test
    void s6_schemeUri_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S6Client", """
                  public String call() {
                    return restTemplate.getForObject(
                        "https://raw.githubusercontent.com/dhis2/dhis2-metadata-repo/master/repo/221/index.json",
                        String.class);
                  }
                """);

        assertNoMint(project, "S6Client", "call", List.of());
    }

    /** FR-004 S16 — {@code String.format} builds no compile-time path. */
    @Test
    void s16_stringFormat_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S16FormatClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(String.format("%s/api/system/ping", base), String.class);
                  }
                """);

        assertNoMint(project, "S16FormatClient", "call", List.of("String"));
    }

    /** FR-004 S16 — {@code String.formatted} likewise. */
    @Test
    void s16_formatted_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S16FormattedClient", """
                  public String call(String base) {
                    return restTemplate.getForObject("%s/api/system/ping".formatted(base), String.class);
                  }
                """);

        assertNoMint(project, "S16FormattedClient", "call", List.of("String"));
    }

    /** FR-004 S16 — {@code MessageFormat.format} likewise. */
    @Test
    void s16_messageFormat_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "S16MessageFormatClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(
                        MessageFormat.format("{0}/api/system/ping", base), String.class);
                  }
                """);

        assertNoMint(project, "S16MessageFormatClient", "call", List.of("String"));
    }

    /**
     * FR-004 S17 / FR-005 — a constant declared in ANOTHER compilation unit is out of scope for v1. The
     * constant is statically imported, so the call site is a bare {@code NameExpr} exactly as in Witness
     * A: the only difference is where the declaration lives.
     */
    @Test
    void s17_crossCuConstant_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client", "ApiPaths.java", """
                package com.acme.client;

                public final class ApiPaths {
                  public static final String PING_PATH = "/api/system/ping";
                }
                """);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "CrossCuClient.java", """
                package com.acme.client;

                import static com.acme.client.ApiPaths.PING_PATH;
                import org.springframework.web.client.RestTemplate;

                public class CrossCuClient {
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        assertNoMint(project, "CrossCuClient", "call", List.of("String"));
    }

    /** FR-004 S17 — a same-CU constant whose initializer is not a String literal is unresolvable. */
    @Test
    void s17_nonLiteralConstantInitializer_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "DerivedConstantClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class DerivedConstantClient {
                  private static final String ROOT = "/api/system";
                  private static final String PING_PATH = ROOT + "/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        assertNoMint(project, "DerivedConstantClient", "call", List.of("String"));
    }

    /** FR-013 — a method simple name outside the closed URI-argument list is not a client call site (S11). */
    @Test
    void unrecognisedRestTemplateMethod_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "UnknownMethodClient", """
                  public String call(String base) {
                    return restTemplate.getForSomething(base + PING_PATH, String.class);
                  }
                """);

        assertNoMint(project, "UnknownMethodClient", "call", List.of("String"));
    }

    /** FR-012 — a receiver whose declared-type simple name is not exactly {@code RestTemplate} (S11). */
    @Test
    void nonRestTemplateReceiver_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "OtherReceiverClient.java", """
                package com.acme.client;

                public class OtherReceiverClient {
                  private static final String PING_PATH = "/api/system/ping";
                  private final HttpHelper restTemplate = new HttpHelper();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        assertNoMint(project, "OtherReceiverClient", "call", List.of("String"));
    }

    // ===== RC-003: source resolution =====

    /**
     * RC-003 — {@code SpringBeanIndex.methodsFor} is a PREFIX query returning EVERY overload id-sorted, so
     * the enclosing method must be narrowed by parameter spelling. The client call deliberately sits in
     * {@code fetch(String,int)}, which is NOT the id-sorted first overload: taking {@code get(0)} would
     * source {@code fetch(String)} and fail this assertion.
     */
    @Test
    void overloadedEnclosingMethod_sourcesTheMatchingOverload(@TempDir Path project) throws IOException {
        writePingController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "OverloadedClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class OverloadedClient {
                  private static final String PING_PATH = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String fetch(String base) {
                    return base;
                  }

                  public String fetch(String base, int timeout) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.client.OverloadedClient", "fetch", List.of("String")),
                javaMethod("com.acme.client.OverloadedClient", "fetch", List.of("String", "int")));
        // Pin the trap: the WRONG overload is the one methodsFor returns first.
        assertThat(List.of(
                ArtifactIds.javaMethod("com.acme.client.OverloadedClient", "fetch", List.of("String")),
                ArtifactIds.javaMethod("com.acme.client.OverloadedClient", "fetch", List.of("String", "int"))))
                .isSorted();

        List<Link> links = extract(project, artifacts);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(
                ArtifactIds.javaMethod("com.acme.client.OverloadedClient", "fetch", List.of("String", "int")));
        assertThat(links.get(0).targetId()).isEqualTo(PING_ENDPOINT_ID);
        assertThat(links.get(0).fields()).containsEntry("clientPath", PING_PATH);
    }

    /**
     * RC-003 (pre-impl gate fold G3) — with the enclosing {@code java.method} ABSENT the extractor mints
     * nothing and does NOT fall back to the enclosing {@code java.class}. The fixture PLANTS that
     * {@code java.class}, so "fell back to the class" and "found no source, minted nothing" are
     * distinguishable; the positive control at the end proves the fixture is otherwise capable of minting.
     */
    @Test
    void missingJavaMethod_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Artifact> withoutMethod = new ArrayList<>(endpoints(project));
        withoutMethod.add(SpringLinkTestFixtures.javaClass("com.acme.sync.SyncUtils"));
        assertThat(withoutMethod).extracting(Artifact::id)
                .contains("java.class:com.acme.sync.SyncUtils"); // the fallback target really is present

        List<Link> links = extract(project, withoutMethod);

        assertThat(links).isEmpty();
        assertThat(links).extracting(Link::sourceId).doesNotContain("java.class:com.acme.sync.SyncUtils");

        // Positive control: the SAME tree with the java.method present does mint, so the zero above is
        // the no-fallback rule and not a broken fixture.
        List<Artifact> withMethod = new ArrayList<>(withoutMethod);
        withMethod.add(javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(extract(project, withMethod)).hasSize(1);
    }

    /** RC-003 — more than one surviving candidate for the enclosing method also mints nothing. */
    @Test
    void duplicateJavaMethodArtifactsForTheEnclosingMethod_mintZeroLinks(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Artifact> artifacts = new ArrayList<>(endpoints(project));
        Artifact method = javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"));
        artifacts.add(method);
        artifacts.add(method); // same qualifiedName twice → 2 survivors → no link

        assertThat(extract(project, artifacts)).isEmpty();
    }

    // ===== matching =====

    /** FR-008 — zero exact {@code urlPatterns} matches mints no link and no empty-target edge. */
    @Test
    void noMatchingEndpoint_mintsZeroLinks(@TempDir Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/ping",
                "OtherController.java", """
                package com.acme.ping;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class OtherController {
                  @GetMapping("/api/other")
                  public String other() {
                    return "other";
                  }
                }
                """);
        writeSyncUtils(project);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(artifacts).extracting(Artifact::kind).contains("spring.endpoint");

        assertThat(extract(project, artifacts)).isEmpty();
    }

    /**
     * FR-016 — two endpoints whose stored {@code urlPatterns} both equal the recovered path are two
     * contracts; each gets its own link. (The {@code spring.http.invokes_ambiguous} diagnostic is P2.)
     */
    @Test
    void twoEndpointsSharingTheExactPath_mintOneLinkEach(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        artifacts.add(SpringLinkTestFixtures.springEndpoint("com.acme.ping.MirrorController", "ping()",
                List.of(PING_PATH)));

        List<Link> links = extract(project, artifacts);

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                PING_ENDPOINT_ID, "spring.endpoint:com.acme.ping.MirrorController#ping()");
        assertThat(links).extracting(Link::sourceId).containsOnly(
                ArtifactIds.javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(links).extracting(Link::confidence).containsOnly(Confidence.INFERRED);
    }

    // ===== P2 (US2): matching refusals and the ambiguity diagnostic =====

    /**
     * SC-003 — prefix refusal. The endpoint's {@code urlPatterns} entry is genuinely COMPOSED (class
     * {@code @RequestMapping("/api/account")} × method {@code @GetMapping("/verifyEmail")}) rather than
     * hand-written, so this also checks the client normalises against the same rules the server composed
     * with. The client's recovered path {@code /api/account} is a proper prefix of it — the exact over-fire
     * shape features 262 and 284 were bitten by — and must match nothing.
     *
     * <p>The endpoint really is produced and the enclosing {@code java.method} really is present, so the
     * zero is the refusal rather than an empty fixture (SC-003's own refutation).
     */
    @Test
    void sc003_prefixDoesNotMatchComposedUrlPatterns(@TempDir Path project) throws IOException {
        writeAccountController(project);
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "AccountPrefixClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class AccountPrefixClient {
                  private static final String ACCOUNT_PATH = "/api/account";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + ACCOUNT_PATH, String.class);
                  }
                }
                """);

        List<Artifact> endpoints = endpoints(project);
        assertThat(endpoints).extracting(Artifact::kind).contains("spring.endpoint");
        // The stored pattern is the COMPOSED path, and the client path is a proper prefix of it.
        assertThat(endpoints).singleElement().satisfies(endpoint ->
                assertThat(endpoint.fields()).containsEntry("urlPatterns", List.of("/api/account/verifyEmail")));

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.client.AccountPrefixClient", "call", List.of("String")));

        assertThat(extract(project, artifacts)).isEmpty();
    }

    /**
     * SC-004 — the {@code ://} refusal, PAIRED, with <b>two</b> baits because the refusal can be broken in
     * two opposite directions and one bait only catches one of them.
     *
     * <p>The argument is the measured dhis2 GitHub-raw literal.
     * <ul>
     *   <li><b>Bait 1 — the URL's path suffix</b> ({@code /dhis2/…/index.json}), which SC-004 names. It
     *       catches the failure the spec's refutation calls out: parsing the absolute URI, taking its path,
     *       and hunting for a collision. That is the collision hunt S6 forbids, and it mints here.</li>
     *   <li><b>Bait 2 — the whole URI, leading-normalised</b> ({@code /https://raw.…}). It catches the
     *       opposite failure: simply DELETING the {@code ://} arm, after which the whole string is treated
     *       as a path. Bait 1 alone cannot see that deletion — the recovered string would then be
     *       {@code /https://raw.…}, which matches no realistic pattern, so the criterion would stay green
     *       over a refusal that no longer exists.</li>
     * </ul>
     * Both baits are real stored patterns, so either breakage mints and this exact-zero goes red.
     */
    @Test
    void sc004_absoluteUriWithPlantedSuffixEndpoint_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "AbsoluteUriClient", """
                  public String call() {
                    return restTemplate.getForObject(
                        "https://raw.githubusercontent.com/dhis2/dhis2-metadata-repo/master/repo/221/index.json",
                        String.class);
                  }
                """);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.client.AbsoluteUriClient", "call", List.of()));
        artifacts.add(SpringLinkTestFixtures.springEndpoint("com.acme.mirror.RawController", "raw()",
                List.of("/dhis2/dhis2-metadata-repo/master/repo/221/index.json")));
        artifacts.add(SpringLinkTestFixtures.springEndpoint("com.acme.mirror.WholeUriController", "whole()",
                List.of("/https://raw.githubusercontent.com/dhis2/dhis2-metadata-repo/master/repo/221/index.json")));

        assertThat(extract(project, artifacts)).isEmpty();
    }

    /**
     * SC-005 — a stored {@code {pathVar}} is NOT a wildcard. The concrete client path {@code /api/patients/123}
     * matches the stored {@code /api/patients/{id}} under no rule this feature implements.
     */
    @Test
    void sc005_templateMismatch_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePatientsController(project);
        writePatientsClient(project, "ConcreteIdClient", "/api/patients/123");

        assertThat(extract(project, withMethods(project,
                javaMethod("com.acme.client.ConcreteIdClient", "call", List.of("String"))))).isEmpty();
    }

    /**
     * SC-005 (second threshold) — verbatim equality still holds: a client path containing the SAME
     * placeholder characters as the stored pattern matches, because FR-008 compares characters and does not
     * interpret them. Paired with the mismatch case so neither is true-by-construction.
     */
    @Test
    void sc005_characterEqualTemplate_mintsOneLink(@TempDir Path project) throws IOException {
        writePatientsController(project);
        writePatientsClient(project, "TemplateLiteralClient", "/api/patients/{id}");

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.client.TemplateLiteralClient", "call", List.of("String"))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(0).sourceId()).isEqualTo(
                ArtifactIds.javaMethod("com.acme.client.TemplateLiteralClient", "call", List.of("String")));
        assertThat(links.get(0).targetId())
                .isEqualTo("spring.endpoint:com.acme.patients.PatientsController#byId(String)");
        assertThat(links.get(0).fields())
                .containsEntry("clientPath", "/api/patients/{id}")
                .containsEntry("matchedPattern", "/api/patients/{id}");
    }

    /**
     * SC-006 — two endpoints declaring the same path are two contracts: exactly TWO links (distinct target
     * ids) AND a {@code spring.http.invokes_ambiguous} WARN naming BOTH ids. Collapsing to the id-sorted
     * first candidate — right for feature 262's name join, wrong for a URI contract — would hide the second
     * dependency, so the count and the diagnostic are both asserted exactly.
     *
     * <p>Both endpoints are produced by the REAL artifact extractor, and the diagnostic is read off
     * {@code context.diagnostics()} (the {@code LinkContext} emission path), not a {@code Consumer} argument
     * — the {@code LinkExtractor} SPI has no such parameter.
     */
    @Test
    void sc006_twoEndpointsSamePath_mintsTwoLinksAndAmbiguousDiagnostic(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeMirrorPingController(project);
        writeSyncUtils(project);

        List<Artifact> artifacts = withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(artifacts).filteredOn(a -> "spring.endpoint".equals(a.kind())).hasSize(2);
        String mirrorEndpointId = "spring.endpoint:com.acme.ping.MirrorPingController#ping()";
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts);

        List<Link> links = new SpringHttpInvokesLinkExtractor().extract(context);

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder(PING_ENDPOINT_ID, mirrorEndpointId);
        assertThat(links).extracting(Link::sourceId).containsOnly(
                ArtifactIds.javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String")));
        assertThat(links).extracting(Link::confidence).containsOnly(Confidence.INFERRED);

        assertThat(context.diagnostics())
                .filteredOn(d -> "spring.http.invokes_ambiguous".equals(d.code()))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(diagnostic.producer()).isEqualTo("spring-beans");
                    // BOTH candidate ids are named — a diagnostic listing only the winner would be the
                    // collapse this criterion exists to refuse, wearing a WARN.
                    assertThat(diagnostic.affectedArtifactIds())
                            .containsExactlyInAnyOrder(PING_ENDPOINT_ID, mirrorEndpointId);
                    assertThat(diagnostic.details()).containsEntry("clientPath", PING_PATH);
                    assertThat(diagnostic.details().get("endpointIds"))
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
                            .containsExactlyInAnyOrder(PING_ENDPOINT_ID, mirrorEndpointId);
                });
    }

    /** FR-016 — a UNIQUE match emits no ambiguity WARN, so the diagnostic is not simply always-on. */
    @Test
    void uniqueMatch_emitsNoAmbiguousDiagnostic(@TempDir Path project) throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project),
                withMethods(project, javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(new SpringHttpInvokesLinkExtractor().extract(context)).hasSize(1);
        assertThat(context.diagnostics()).extracting(d -> d.code())
                .doesNotContain("spring.http.invokes_ambiguous");
    }

    /** FR-016 — zero matches mints nothing AND emits no diagnostic (the string-join precedent). */
    @Test
    void zeroMatches_emitNoAmbiguousDiagnostic(@TempDir Path project) throws IOException {
        writePatientsController(project); // no /api/system/ping endpoint anywhere in this tree
        writeSyncUtils(project);

        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project),
                withMethods(project, javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(new SpringHttpInvokesLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    /**
     * Edge Cases — the server's {@code stripTrailingSlash} applies only to the CLASS-level segment, and the
     * client path is not stripped at all (FR-007's refused normalisation). {@code /api/system/ping/} is
     * therefore a real mismatch, not a formatting detail to be smoothed over.
     */
    @Test
    void trailingSlashMismatch_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "TrailingSlashClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api/system/ping/", String.class);
                  }
                """);

        assertNoMint(project, "TrailingSlashClient", "call", List.of("String"));
    }

    /** FR-017a — a query string is NOT stripped; character equality fails and nothing is minted. */
    @Test
    void queryString_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "QueryStringClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api/system/ping?verbose=true", String.class);
                  }
                """);

        assertNoMint(project, "QueryStringClient", "call", List.of("String"));
    }

    /** FR-017a — a fragment is NOT stripped either. */
    @Test
    void fragment_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeClient(project, "FragmentClient", """
                  public String call(String base) {
                    return restTemplate.getForObject(base + "/api/system/ping#top", String.class);
                  }
                """);

        assertNoMint(project, "FragmentClient", "call", List.of("String"));
    }

    // ===== RC-003b: the enclosing TYPE, resolved the way java-source resolves it =====

    /**
     * RC-003b — an anonymous class body is not a declared type: {@code JavaSourceArtifactExtractor} walks
     * {@code findAll(TypeDeclaration.class)} and an anonymous body is a member list hanging off an
     * {@code ObjectCreationExpr}, so NO {@code java.method} exists for its methods. A client call inside one
     * therefore has no source artifact and must mint NOTHING.
     *
     * <p>The fixture makes the failure mode visible rather than theoretical: the outer class declares its own
     * {@code run()} with no client call in it, so an ancestor search that steps OVER the anonymous body lands
     * on a real sibling {@code java.method} and mints a link sourced at a method that does not make the call.
     * That is strictly worse than the {@code java.class} fallback RC-003 forbids — it names a specific wrong
     * method instead of widening to a type.
     */
    @Test
    void anonymousClassBody_mintsZeroLinks(@TempDir Path project) throws IOException {
        writePingController(project);
        writeAnonymousClient(project);

        List<Artifact> artifacts = withRealJavaArtifacts(project);
        // The trap is armed: the outer run() really is an indexed java.method, and the endpoint really is
        // indexed, so a zero here is the refusal under test and not a missing artifact.
        assertThat(artifacts).extracting(Artifact::id)
                .contains(ArtifactIds.javaMethod("com.acme.client.AnonymousClient", "run", List.of()))
                .contains(PING_ENDPOINT_ID);
        // ...and java-source minted exactly ONE `#run()` method — the outer one. The anonymous body's run()
        // has no artifact at all, which is why there is no honest source for this call site.
        assertThat(artifacts).filteredOn(artifact -> "java.method".equals(artifact.kind()))
                .extracting(Artifact::qualifiedName)
                .containsOnlyOnce("com.acme.client.AnonymousClient#run()");

        assertThat(extract(project, artifacts)).isEmpty();
    }

    /**
     * RC-003b — a nested {@code enum} IS a declared type and java-source mints {@code java.method} artifacts
     * for its methods, so a client call in one resolves and mints, sourced at the ENUM's own method.
     * {@code ClassOrInterfaceDeclaration} does not match an {@code EnumDeclaration}, so before this was fixed
     * the walk stepped past the enum onto the enclosing class.
     */
    @Test
    void nestedEnumMethod_mintsOneLinkSourcedAtTheEnumsOwnMethod(@TempDir Path project) throws IOException {
        writePingController(project);
        writeEnumClient(project);

        List<Artifact> artifacts = withRealJavaArtifacts(project);
        String enumMethodId =
                ArtifactIds.javaMethod("com.acme.client.EnumHostClient.Ping", "call", List.of("String"));
        assertThat(artifacts).extracting(Artifact::id).contains(enumMethodId);

        List<Link> links = extract(project, artifacts);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(enumMethodId);
        assertThat(links.get(0).targetId()).isEqualTo(PING_ENDPOINT_ID);
        assertThat(links.get(0).fields()).containsEntry("clientPath", PING_PATH);
    }

    /**
     * RC-003b — a top-level {@code record} is a declared type too. Before the fix this was a silent zero: the
     * ancestor search found no enclosing {@code ClassOrInterfaceDeclaration} at all and refused.
     */
    @Test
    void topLevelRecordMethod_mintsOneLinkSourcedAtTheRecordsOwnMethod(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeRecordClient(project);

        List<Artifact> artifacts = withRealJavaArtifacts(project);
        String recordMethodId =
                ArtifactIds.javaMethod("com.acme.client.RecordClient", "call", List.of("RestTemplate"));
        assertThat(artifacts).extracting(Artifact::id).contains(recordMethodId);

        List<Link> links = extract(project, artifacts);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(recordMethodId);
        assertThat(links.get(0).targetId()).isEqualTo(PING_ENDPOINT_ID);
    }

    /**
     * RC-003b — a LOCAL class resolves, and its declaring-type spelling is whatever java-source spells, not
     * whatever reads best. Feature 519: java-source stores a local class under every enclosing type
     * ({@code <package>.LocalHostClient.Local}; before 519 it stopped at the body and stored {@code <package>.Local}),
     * and this extractor takes the spelling from java-source's published {@code JavaTypeNames} rather than a
     * mirrored walk. This test asserts agreement with the id java-source actually minted, so the spelling is
     * pinned by the oracle, not by this test's opinion.
     */
    @Test
    void localClassMethod_mintsOneLinkSourcedAtTheIdJavaSourceMinted(@TempDir Path project) throws IOException {
        writePingController(project);
        writeLocalClassClient(project);

        List<Artifact> artifacts = withRealJavaArtifacts(project);
        // Read the oracle FIRST and pin what it says: exactly one java.method named `call`, spelled under its
        // enclosing class (519). If java-source ever changes that spelling this line goes red before the link
        // assertion does, so the two can never drift apart silently.
        String minted = ArtifactIds.javaMethod("com.acme.client.LocalHostClient.Local", "call", List.of("String"));
        assertThat(artifacts)
                .filteredOn(artifact -> "java.method".equals(artifact.kind()))
                .filteredOn(artifact -> artifact.qualifiedName().endsWith("#call(String)"))
                .extracting(Artifact::id)
                .containsExactly(minted);

        List<Link> links = extract(project, artifacts);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(minted);
    }

    /**
     * RC-003b regression — an ordinary NESTED class still mints, sourced at the dotted nested spelling. The
     * enclosing-type fix must not turn the common case into a refusal.
     */
    @Test
    void nestedClassMethod_stillMintsSourcedAtTheNestedType(@TempDir Path project) throws IOException {
        writePingController(project);
        writeNestedClassClient(project);

        List<Artifact> artifacts = withRealJavaArtifacts(project);
        String nestedMethodId =
                ArtifactIds.javaMethod("com.acme.client.NestedHostClient.Inner", "call", List.of("String"));
        assertThat(artifacts).extracting(Artifact::id).contains(nestedMethodId);

        List<Link> links = extract(project, artifacts);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo(nestedMethodId);
    }

    // ===== fixtures =====

    /** SC-003 — the composed-pattern controller: class {@code /api/account} × method {@code /verifyEmail}. */
    private static void writeAccountController(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/account",
                "AccountController.java", """
                package com.acme.account;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                @RequestMapping("/api/account")
                public class AccountController {
                  @GetMapping("/verifyEmail")
                  public String verifyEmail() {
                    return "ok";
                  }
                }
                """);
    }

    /** SC-005 — an endpoint whose stored pattern keeps {@code {id}} verbatim. */
    private static void writePatientsController(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/patients",
                "PatientsController.java", """
                package com.acme.patients;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class PatientsController {
                  @GetMapping("/api/patients/{id}")
                  public String byId(String id) {
                    return id;
                  }
                }
                """);
    }

    /** SC-006 — a SECOND real controller declaring the identical path (two contracts, not a duplicate id). */
    private static void writeMirrorPingController(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/ping",
                "MirrorPingController.java", """
                package com.acme.ping;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                public class MirrorPingController {
                  @GetMapping("/api/system/ping")
                  public String ping() {
                    return "pong";
                  }
                }
                """);
    }

    /** SC-005 — a client whose recovered path is exactly {@code path}, folded from a same-CU constant. */
    private static void writePatientsClient(Path project, String simpleName, String path) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                simpleName + ".java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class %s {
                  private static final String PATIENT_PATH = "%s";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PATIENT_PATH, String.class);
                  }
                }
                """.formatted(simpleName, path));
    }


    /**
     * Witness A, as measured: a path CONSTANT concatenated onto a runtime base, plus a sibling method
     * whose URI argument is an unresolvable variable (SC-002). The two sites are in different methods so
     * their sources are distinguishable.
     */
    private static void writeSyncUtils(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/sync", "SyncUtils.java", """
                package com.acme.sync;

                import org.springframework.web.client.RestTemplate;

                public class SyncUtils {

                  private static final String PING_PATH = "/api/system/ping";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String ping(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }

                  public String pingUnresolved(String url) {
                    return restTemplate.getForObject(url, String.class);
                  }
                }
                """);
    }

    /**
     * RC-003b — a client call inside an ANONYMOUS class body, with an outer {@code run()} of the identical
     * erased signature standing in the exact place a walk that steps over the anonymous body would land.
     */
    private static void writeAnonymousClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "AnonymousClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class AnonymousClient {
                  private static final String PING_PATH = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                  public String run() {
                    return "outer";
                  }

                  public void schedule() {
                    Runnable task = new Runnable() {
                      @Override
                      public void run() {
                        restTemplate.getForObject(PING_PATH, String.class);
                      }
                    };
                    task.run();
                  }
                }
                """);
    }

    /** RC-003b — the client call lives in a NESTED ENUM's method, with the receiver field on the enum. */
    private static void writeEnumClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "EnumHostClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class EnumHostClient {
                  private static final String PING_PATH = "/api/system/ping";

                  public enum Ping {
                    INSTANCE;

                    private final RestTemplate restTemplate = new RestTemplate();

                    public String call(String base) {
                      return restTemplate.getForObject(base + PING_PATH, String.class);
                    }
                  }
                }
                """);
    }

    /** RC-003b — the client call lives in a TOP-LEVEL RECORD's method, receiver typed from a parameter. */
    private static void writeRecordClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "RecordClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public record RecordClient(String base) {
                  private static final String PING_PATH = "/api/system/ping";

                  public String call(RestTemplate restTemplate) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);
    }

    /** RC-003b — the client call lives in a LOCAL class declared inside a method body. */
    private static void writeLocalClassClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "LocalHostClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class LocalHostClient {
                  private static final String PING_PATH = "/api/system/ping";

                  public void schedule() {
                    class Local {
                      private final RestTemplate restTemplate = new RestTemplate();

                      String call(String base) {
                        return restTemplate.getForObject(base + PING_PATH, String.class);
                      }
                    }
                  }
                }
                """);
    }

    /** RC-003b regression — the ordinary nested-class case the fix must keep minting. */
    private static void writeNestedClassClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "NestedHostClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class NestedHostClient {
                  private static final String PING_PATH = "/api/system/ping";

                  public static class Inner {
                    private final RestTemplate restTemplate = new RestTemplate();

                    public String call(String base) {
                      return restTemplate.getForObject(base + PING_PATH, String.class);
                    }
                  }
                }
                """);
    }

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

    /** A one-method RestTemplate client in {@code com.acme.client} carrying the Witness A path constant. */
    private static void writeClient(Path project, String simpleName, String body) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                simpleName + ".java", """
                package com.acme.client;

                import java.net.URI;
                import java.text.MessageFormat;
                import org.springframework.web.client.RestTemplate;

                public class %s {
                  private static final String PING_PATH = "/api/system/ping";
                  private final RestTemplate restTemplate = new RestTemplate();

                %s}
                """.formatted(simpleName, body));
    }

    // ===== Feature 367 (T018): the widening is link-set-preserving, and the two texts on the SPRING case

    /**
     * Feature 367 T-widen-3 — <b>pins</b> FR-002/W3. A {@code spring.endpoint} whose {@code urlPatterns}
     * is EMPTY or ABSENT is admitted by the old kind filter and excluded by the new field predicate. The
     * assertion is on the LINK SET, never on the candidate list: {@code matchedPattern} over an empty
     * list returns {@code Optional.empty()}, so no link could ever have existed for these two, and
     * asserting the candidate list is exactly what FR-002 refuses.
     *
     * <p>Green before the widening and after — it is not reshaped to fail. It is the cell that goes red
     * if the exclusion ever removes a link, which is the only way the widening could break the narrow
     * population it inherits.
     */
    @Test
    void feature367_widen3_springEndpointsWithoutUrlPatternsDoNotChangeTheLinkSet(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeSyncUtils(project);
        Artifact method = javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"));

        List<Link> withoutThem = extract(project, withMethods(project, method));

        Artifact emptyPatterns = withUrlPatterns(
                SpringLinkTestFixtures.springEndpoint("com.acme.empty.EmptyController", "none()",
                        List.of("/unused")), List.of());
        Artifact absentPatterns = withoutUrlPatterns(
                SpringLinkTestFixtures.springEndpoint("com.acme.absent.AbsentController", "none()",
                        List.of("/unused")));
        List<Artifact> widened = withMethods(project, method);
        widened.add(emptyPatterns);
        widened.add(absentPatterns);
        // The two really are spring.endpoint artifacts in the population — the old filter admitted them.
        assertThat(widened).filteredOn(a -> "spring.endpoint".equals(a.kind())).hasSize(3);
        assertThat(emptyPatterns.fields().get("urlPatterns")).isEqualTo(List.of());
        assertThat(absentPatterns.fields()).doesNotContainKey("urlPatterns");

        List<Link> withThem = extract(project, widened);

        assertThat(withThem).extracting(Link::id)
                .containsExactlyElementsOf(withoutThem.stream().map(Link::id).toList());
        assertThat(withThem).hasSize(1); // paired: the set being preserved is a NON-EMPTY set.
    }

    /**
     * Feature 367 T-text-1a — <b>pins</b> FR-004 site 1 on the SPRING case. The description is asserted
     * on its exact string, which W4 leaves character-identical because {@code endpoint.kind()} IS
     * {@code spring.endpoint} here. This cell is what pins that FR-004 changes nothing for a Spring
     * target; the sibling {@code T-text-1b} pins that it changes everything for a foreign one.
     */
    @Test
    void feature367_text1a_springTargetDescriptionIsUnchangedByTheKindHonestyRewrite(@TempDir Path project)
            throws IOException {
        writePingController(project);
        writeSyncUtils(project);

        List<Link> links = extract(project, withMethods(project,
                javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).reason()).isEqualTo(
                "Spring HTTP client path /api/system/ping matches spring.endpoint urlPatterns");
    }

    /**
     * Feature 367 T-text-2a — <b>drives</b> FR-004 site 2 on the SPRING case. Unlike the description,
     * the ambiguity message DOES move even when every match is a {@code spring.endpoint}: it names the
     * sorted distinct SET of matched kinds, because it describes n ≥ 2 targets that need not share one
     * (W4). A single-kind match therefore reads {@code (spring.endpoint)} rather than the old inline
     * {@code " spring.endpoint contracts"}.
     */
    @Test
    void feature367_text2a_ambiguityMessageNamesTheKindSetEvenWhenEveryMatchIsSpring(
            @TempDir Path project) throws IOException {
        writePingController(project);
        writeMirrorPingController(project);
        writeSyncUtils(project);
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project),
                withMethods(project, javaMethod("com.acme.sync.SyncUtils", "ping", List.of("String"))));

        assertThat(new SpringHttpInvokesLinkExtractor().extract(context)).hasSize(2);

        assertThat(context.diagnostics())
                .filteredOn(d -> "spring.http.invokes_ambiguous".equals(d.code()))
                .singleElement()
                .satisfies(diagnostic -> assertThat(diagnostic.message()).isEqualTo(
                        "Client path /api/system/ping matches 2 endpoint contracts (spring.endpoint); "
                                + "one spring.http.invokes link was minted per endpoint."));
    }

    /** Feature 367 T-widen-3 helper — the same artifact with the {@code urlPatterns} key REMOVED. */
    private static Artifact withoutUrlPatterns(Artifact artifact) {
        return rebuild(artifact, fields -> fields.remove("urlPatterns"));
    }

    /**
     * Feature 367 T-widen-3 helper — the same artifact with {@code urlPatterns} replaced. The fixture
     * helper derives the artifact NAME from the patterns, so building it with an empty list throws
     * "name is required"; replacing the value afterwards keeps the artifact legal and the field empty.
     */
    private static Artifact withUrlPatterns(Artifact artifact, List<String> urlPatterns) {
        return rebuild(artifact, fields -> fields.put("urlPatterns", List.copyOf(urlPatterns)));
    }

    private static Artifact rebuild(Artifact artifact,
            java.util.function.Consumer<java.util.Map<String, Object>> mutation) {
        java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>(artifact.fields());
        mutation.accept(fields);
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                artifact.sourceLocation(), fields, artifact.producer(), artifact.generationId(),
                artifact.evidence());
    }

    // ===== harness =====

    private static List<Artifact> endpoints(Path project) {
        return new SpringEndpointArtifactExtractor().extract(project, null, p -> true);
    }

    /** The real {@code spring.endpoint} artifacts from the fixture tree, plus hand-built java.methods. */
    private static List<Artifact> withMethods(Path project, Artifact... methods) {
        List<Artifact> artifacts = new ArrayList<>(endpoints(project));
        artifacts.addAll(List.of(methods));
        return artifacts;
    }

    /**
     * RC-003b — the fixture tree's real {@code spring.endpoint} artifacts PLUS the real {@code java-source}
     * artifacts for the same tree. The hand-built {@link #javaMethod} records elsewhere in this class are a
     * convenience; here the declaring-type spelling is the thing under test, so a hand-built id would be
     * this test asserting its own guess. Running {@link JavaSourceArtifactExtractor} makes the assertion an
     * AGREEMENT check against the ids the graph will really contain.
     */
    private static List<Artifact> withRealJavaArtifacts(Path project) {
        List<Artifact> artifacts = new ArrayList<>(endpoints(project));
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(project));
        return artifacts;
    }

    private static Artifact javaMethod(String declaringClass, String name, List<String> parameterTypes) {
        return SpringLinkTestFixtures.javaMethod(declaringClass, name, parameterTypes);
    }

    private static List<Link> extract(Path project, List<Artifact> artifacts) {
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);
        return new SpringHttpInvokesLinkExtractor().extract(context);
    }

    /** Asserts exactly one mint, pinning source id, target id, clientPath and matchedPattern (RC-003a). */
    private static Link assertSingleMint(Path project, String clientSimpleName, String methodName,
            List<String> parameterTypes) {
        String declaringClass = "com.acme.client." + clientSimpleName;
        List<Link> links = extract(project,
                withMethods(project, javaMethod(declaringClass, methodName, parameterTypes)));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.sourceId())
                .isEqualTo(ArtifactIds.javaMethod(declaringClass, methodName, parameterTypes));
        assertThat(link.targetId()).isEqualTo(PING_ENDPOINT_ID);
        assertThat(link.fields()).containsOnlyKeys("clientPath", "matchedPattern")
                .containsEntry("clientPath", PING_PATH)
                .containsEntry("matchedPattern", PING_PATH);
        return link;
    }

    /**
     * Asserts zero mints for a fixture that is otherwise complete — the endpoint is really indexed and the
     * enclosing {@code java.method} is really present, so the zero is the refusal under test rather than a
     * missing artifact.
     */
    private static void assertNoMint(Path project, String clientSimpleName, String methodName,
            List<String> parameterTypes) {
        String declaringClass = "com.acme.client." + clientSimpleName;
        List<Artifact> artifacts =
                withMethods(project, javaMethod(declaringClass, methodName, parameterTypes));
        assertThat(artifacts).extracting(Artifact::id).contains(PING_ENDPOINT_ID);
        assertThat(artifacts).extracting(Artifact::id)
                .contains(ArtifactIds.javaMethod(declaringClass, methodName, parameterTypes));

        assertThat(extract(project, artifacts)).isEmpty();
    }
}
