package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 344 (ROADMAP #167, RC-008 / P4) — the {@code spring.http.invokes} hop is reachable from the
 * SERVED surface, with no new tool and no allow-list entry.
 *
 * <p><b>RC-008 names the wrong mechanism, MEASURED.</b> The spec says the hop survives because feature
 * 343's {@code CallsFacetPolicy} "is fail-open per axis, so a link carrying neither {@code invocationForm}
 * nor {@code targetResolution} is kept". Three successive sabotages of that policy were run against this
 * class and the first two left it GREEN:
 * <ol>
 *   <li>flipping the wholly-unlabelled fail-open ({@code CallsFacetPolicy.java:84}) to {@code false} —
 *       green, because {@code keep} returns at the {@code CALLS}-type gate ({@code :75-77}) long before the
 *       fields branch, and because this link's {@code fields} are NOT empty (they carry {@code clientPath}
 *       and {@code matchedPattern}), so that branch is doubly out of reach;</li>
 *   <li>ALSO deleting the type gate — still green, because the per-axis predicates are written as
 *       {@code equals} on the DROP labels, so an absent key matches neither;</li>
 *   <li>ALSO rewriting both axes as keep-tests ({@code !"direct".equals(...)} / {@code "must".equals(...)})
 *       — RED, all three methods.</li>
 * </ol>
 * So the operative protection is the TYPE SCOPE, with the per-axis drop-label spelling behind it; the
 * empty-fields fail-open the spec cites is not on this path at all. RC-008's conclusion holds; its stated
 * reason is only the third line of defence.
 *
 * <p><b>Why this class exists and why it is not in the plugin module.</b> Every P1–P3 assertion is on the
 * extractor's returned {@code List<Link>}: they prove the link is MINTED, not that an agent asking "who
 * depends on this contract" ever SEES it. A plugin-local reverse walk over that same list would satisfy
 * RC-008's words while never touching the path an agent uses — the plan calls that out explicitly. So this
 * test writes real Java source, indexes it through the real plugin set, and asks the real {@code impact}
 * tool, whose {@code handle(Map)} is the same entry point {@code McpServerMain} dispatches to.
 *
 * <p><b>Defaults are the whole claim, so nothing here is configured.</b> {@code handle} is called with
 * {@code artifactId} ONLY. That means:
 * <ul>
 *   <li>{@code allowedLinkTypes = Set.of()} ({@code ImpactTool.java:62-63}) — the walk is UNRESTRICTED, so
 *       a plugin link type nobody enumerated is crossed. {@link #scopingImpactToCallsHidesTheHopThatTheDefaultUnrestrictedWalkShows}
 *       is the discriminating negative: were the hop arriving for some reason other than the unrestricted
 *       branch, a {@code calls}-scoped walk would still show it.</li>
 *   <li>{@code includeMentions = includeMay = false} — feature 343's calls-facet filters are ON, which is
 *       the strict posture. {@link #theCallsFacetWidensDoNotMoveThisHopInEitherDirection} pins that the two
 *       widens move this hop in neither direction, and is the leg the fail-closed sabotage above is read
 *       against.</li>
 * </ul>
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class SpringHttpInvokesServedSurfaceTest {

    @TempDir
    Path projectRoot;

    /** The SERVED contract — the impact origin. */
    private static final String PING_ENDPOINT_ID = "spring.endpoint:com.acme.ping.PingController#ping()";
    /** The CLIENT-side enclosing method — what an agent must get back. */
    private static final String CLIENT_METHOD_ID = "java.method:com.acme.sync.SyncUtils#ping(String)";
    /** The client method's enclosing class — reached at distance 2 THROUGH the rendezvous hop. */
    private static final String CLIENT_CLASS_ID = "java.class:com.acme.sync.SyncUtils";
    /** The sibling client method whose URI is an unresolvable variable — it must NOT appear. */
    private static final String UNRESOLVED_CLIENT_METHOD_ID =
            "java.method:com.acme.sync.SyncUtils#pingUnresolved(String)";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /**
     * Witness A, end to end: a served {@code @GetMapping("/api/system/ping")} and a {@code RestTemplate}
     * caller composing that same path from a same-compilation-unit constant. The two files are in
     * different packages and there is no Java-level reference between them — {@code spring.http.invokes} is
     * the ONLY thing that can connect them, so a hop from the client to the endpoint cannot arrive over
     * {@code calls} or any structural edge by accident.
     */
    private void writeFixture() throws Exception {
        write("src/main/java/com/acme/ping/PingController.java", """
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
        write("src/main/java/com/acme/sync/SyncUtils.java", """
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
     * Indexes and BINDS the way {@code LexicalControlsParityTest} does — the CLI facade's own
     * {@code index}, then the MCP facade's own {@code switchProject}, both through
     * {@code RetrievalRuntimeFactory.localDefault()} so the real plugin set is discovered by
     * {@code ServiceLoader} exactly as in a shipped run.
     *
     * <p><b>{@code switchProject} alone is not enough, and that mistake is silent.</b> It BINDS a project;
     * it does not build one. Against an unindexed temp dir every impact call returns an empty blast radius
     * with no {@code impact.artifact_not_found} — so a "the bad id is absent" assertion passes, and so does
     * "no not-found diagnostic". That is why {@link #assertFixtureIsReallyIndexed} pins the freshness state
     * and the exact reverse set instead.
     */
    private McpRetrievalFacade indexAndBind() throws Exception {
        writeFixture();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
        return mcp;
    }

    /**
     * The anti-vacuity clamp every leg below runs first: the origin resolved against a REAL generation.
     * {@code NOT_INDEXED} is the state an unbuilt project reports, and under it {@code impacted} is empty
     * and quiet.
     */
    private void assertFixtureIsReallyIndexed(ImpactResult result) {
        assertThat(result.freshnessState()).isNotEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.artifact_not_found");
    }

    /**
     * RC-008 — {@code impact} on the {@code spring.endpoint}, called with {@code artifactId} and nothing
     * else, returns the client {@code java.method} as an inbound hop AT {@code spring.http.invokes}.
     *
     * <p>The {@code linkType} assertion is the point. "some hop exists" would pass on any edge the graph
     * happens to carry between these two artifacts; naming the type is what ties the served answer to the
     * link this feature mints. Distance 1 and {@code INFERRED} pin that it is the direct rendezvous edge
     * rather than a longer path that laundered the confidence band.
     */
    @Test
    void impactOnTheServedEndpointReturnsTheClientMethodOverSpringHttpInvokes() throws Exception {
        McpRetrievalFacade mcp = indexAndBind();

        ImpactResult result = new ImpactTool(mcp).handle(Map.of("artifactId", PING_ENDPOINT_ID));

        assertFixtureIsReallyIndexed(result);
        // containsExactly, not contains: the endpoint's only reverse edge is the rendezvous
        // (spring.endpoint.handled_by runs endpoint -> handler, i.e. FORWARD, so the handler is not a
        // dependent), and the class arrives BEHIND it at distance 2 over the client method's `declares`.
        // Pinning the whole set is what stops a future widening from being invisible here.
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly(CLIENT_METHOD_ID, CLIENT_CLASS_ID);
        assertThat(result.impacted()).first().satisfies(hop -> {
            assertThat(hop.linkType()).isEqualTo("spring.http.invokes");
            assertThat(hop.hopDistance()).isEqualTo(1);
            assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
        });
        // The second hop is reached THROUGH the first, so it is evidence the rendezvous edge was actually
        // crossed rather than the method appearing by some other route.
        assertThat(result.impacted().get(1).hopDistance()).isEqualTo(2);
        assertThat(result.impacted().get(1).linkType()).isEqualTo("declares");
        // The sibling site whose URI is an unresolvable variable is NOT reported as a dependent — the
        // served answer inherits the extractor's refusal rather than widening it back out. This one is
        // load-bearing only because the line above proved the set is non-empty.
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .doesNotContain(UNRESOLVED_CLIENT_METHOD_ID);
    }

    /**
     * RC-008's "no allow-list entry" half, stated as a difference rather than an assumption: the SAME
     * origin in the SAME index yields the hop on the unrestricted walk and NOT on a {@code calls}-scoped
     * one. Without this pair, the first test is consistent with the hop arriving over some edge that a
     * {@code calls}-scoped consumer would also have seen.
     *
     * <p>{@code ImpactTool} has no input key that narrows link types, which is exactly why this leg builds
     * the scoped controls directly and goes through the shared service {@code impact} the tool delegates to.
     */
    @Test
    void scopingImpactToCallsHidesTheHopThatTheDefaultUnrestrictedWalkShows() throws Exception {
        McpRetrievalFacade mcp = indexAndBind();
        RetrievalControls defaults = RetrievalControls.defaults();
        // The served default really is unrestricted — the premise RC-008 rests on, read off the record
        // rather than off ImpactTool's source comment.
        assertThat(defaults.allowedLinkTypes()).isEmpty();

        RetrievalControls scopedToCalls = new RetrievalControls(defaults.minScore(), defaults.maxResults(),
                defaults.maxResponseSize(), defaults.maxHops(), defaults.maxDepth(),
                defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), Set.of("calls"), Set.of());
        ImpactResult unrestricted = new ImpactTool(mcp).handle(Map.of("artifactId", PING_ENDPOINT_ID));
        ImpactResult scoped = mcp.impact(new ImpactQuery(PING_ENDPOINT_ID, scopedToCalls, null));

        assertFixtureIsReallyIndexed(scoped);
        assertThat(unrestricted.impacted()).extracting(ImpactHop::artifactId).contains(CLIENT_METHOD_ID);
        assertThat(scoped.impacted()).extracting(ImpactHop::artifactId).doesNotContain(CLIENT_METHOD_ID);
    }

    /**
     * Feature 343 interaction, verified rather than assumed: the two calls-facet widens are irrelevant to
     * this hop, because {@code CallsFacetPolicy.keep} never consults a link whose type is not {@code calls}
     * ({@code CallsFacetPolicy.java:75-77}). Both widens ON and both OFF must produce the IDENTICAL hop
     * list — not merely "the hop is present in both", which would tolerate the policy quietly moving other
     * edges around this one.
     *
     * <p>This is the leg a fail-closed policy breaks: make {@code keep} drop links carrying no calls-facet
     * keys and the default-posture (both-false) call loses the hop while the both-true call keeps it.
     */
    @Test
    void theCallsFacetWidensDoNotMoveThisHopInEitherDirection() throws Exception {
        McpRetrievalFacade mcp = indexAndBind();
        RetrievalControls defaults = RetrievalControls.defaults();
        // The shipped posture is filters ON / widens OFF, so the first call below is the strict one.
        assertThat(defaults.includeMentions()).isFalse();
        assertThat(defaults.includeMay()).isFalse();

        ImpactResult strict = new ImpactTool(mcp).handle(Map.of("artifactId", PING_ENDPOINT_ID));
        ImpactResult widened = new ImpactTool(mcp).handle(Map.of("artifactId", PING_ENDPOINT_ID,
                "includeMentions", true, "includeMay", true));

        assertFixtureIsReallyIndexed(strict);
        assertThat(strict.impacted()).isEqualTo(widened.impacted());
        assertThat(strict.impacted())
                .filteredOn(hop -> CLIENT_METHOD_ID.equals(hop.artifactId()))
                .singleElement()
                .satisfies(hop -> assertThat(hop.linkType()).isEqualTo("spring.http.invokes"));
    }

    // ===== Feature 367 (T022): the foreign-kind hop on the SERVED surface =====

    /** Feature 367 — an artifact kind invented for the fixture; no allowlist could anticipate it. */
    private static final String PROBE_KIND = "acme.rendezvous.probe";
    private static final String PROBE_ROUTE_ID =
            PROBE_KIND + ":webapp/WEB-INF/routes.xml#/api/probe+get";
    private static final String PROBE_CLIENT_METHOD_ID =
            "java.method:com.acme.sync.ProbeClient#call(String)";
    private static final String PROBE_LINK_REASON =
            "Spring HTTP client path /api/probe matches acme.rendezvous.probe urlPatterns";

    /**
     * Feature 367 {@code T-ss-2a} — FR-013 / SC-009, the SHAPE half. <b>Drives</b>; green at T026.
     *
     * <p>The hop to a target minted by a foreign plugin under an invented kind is reachable through
     * {@code impact} AND {@code traverse} with DEFAULTS ONLY — no new tool, parameter, error code,
     * diagnostic code or allow-list entry — and the response envelope is identical in shape to a
     * {@code spring.endpoint} hop in the SAME index, differing only in the target's own identity fields.
     *
     * <p><b>Membership on the exact id, never {@code count == 1}.</b> A stray {@code spring.endpoint}
     * declaring the same path would false-green the foreign-producer claim exactly as it would in
     * {@code T-ss-1}. And the assertion is on membership plus field-by-field shape, NOT on hop ORDER:
     * {@code declaredArtifactKinds} feeds {@code KindPriority.tier}, which is the impact comparator's
     * SECONDARY key, so an undeclared invented kind is still returned — at tier 1 rather than tier 2 —
     * and an ordered assertion would be silently decided by the tier rather than by this feature.
     */
    @Test
    void feature367_ss2a_theForeignKindHopIsServedByImpactAndTraverseOnDefaultsAlone() throws Exception {
        McpRetrievalFacade mcp = indexAndBindWithForeignRoute();

        ImpactResult foreign = new ImpactTool(mcp).handle(Map.of("artifactId", PROBE_ROUTE_ID));
        ImpactResult spring = new ImpactTool(mcp).handle(Map.of("artifactId", PING_ENDPOINT_ID));

        assertFixtureIsReallyIndexed(foreign);
        assertFixtureIsReallyIndexed(spring);
        assertThat(foreign.impacted()).extracting(ImpactHop::artifactId).contains(PROBE_CLIENT_METHOD_ID);
        ImpactHop foreignHop = hopFor(foreign, PROBE_CLIENT_METHOD_ID);
        ImpactHop springHop = hopFor(spring, CLIENT_METHOD_ID);
        // Envelope shape, field by field: everything except the two hops' own identity is identical.
        assertThat(foreign.freshnessState()).isEqualTo(spring.freshnessState());
        assertThat(foreign.diagnostics()).extracting(Diagnostic::code)
                .isEqualTo(spring.diagnostics().stream().map(Diagnostic::code).toList());
        assertThat(foreignHop.linkType()).isEqualTo(springHop.linkType()).isEqualTo("spring.http.invokes");
        assertThat(foreignHop.hopDistance()).isEqualTo(springHop.hopDistance()).isEqualTo(1);
        assertThat(foreignHop.confidence()).isEqualTo(springHop.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(foreignHop.artifactKind()).isEqualTo(springHop.artifactKind()).isEqualTo("java.method");

        // The generic traverse surface crosses the same edge, defaults only (no link-type filter).
        RetrievalService.TraverseResult traversed = mcp.traverse(new RetrievalService.TraverseQuery(
                PROBE_CLIENT_METHOD_ID, PROBE_ROUTE_ID, 4, 5, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));
        assertThat(traversed.paths()).isNotEmpty();
        assertThat(traversed.paths().getFirst().linkTypes()).containsExactly("spring.http.invokes");
        assertThat(traversed.paths().getFirst().artifactIds())
                .containsExactly(PROBE_CLIENT_METHOD_ID, PROBE_ROUTE_ID);
    }

    /**
     * Feature 367 {@code T-ss-2b} — FR-004 / SC-009, the KIND-NAME half. <b>Drives</b>; red after T026
     * and green only at T027, because the widening alone leaves the description saying
     * {@code spring.endpoint} for a target whose kind is {@code acme.rendezvous.probe}.
     *
     * <p>SC-009 permits the served response to differ from a Spring hop's in exactly one place — the
     * description's kind name — and FR-004 is what requires that difference to exist. {@code T-text-1b}
     * pins the string at the extractor; this cell pins that the served surface carries it unmodified.
     */
    @Test
    void feature367_ss2b_theServedHopsDescriptionNamesTheTargetsOwnKind() throws Exception {
        McpRetrievalFacade mcp = indexAndBindWithForeignRoute();

        RetrievalService.TraverseResult traversed = mcp.traverse(new RetrievalService.TraverseQuery(
                PROBE_CLIENT_METHOD_ID, PROBE_ROUTE_ID, 4, 5, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));

        assertThat(traversed.paths()).isNotEmpty();
        assertThat(traversed.paths().getFirst().linkReasons()).containsExactly(PROBE_LINK_REASON);
    }

    private static ImpactHop hopFor(ImpactResult result, String artifactId) {
        return result.impacted().stream()
                .filter(hop -> artifactId.equals(hop.artifactId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no hop for " + artifactId + " in "
                        + result.impacted().stream().map(ImpactHop::artifactId).toList()));
    }

    /**
     * The Witness A fixture PLUS a second rendezvous whose target is minted by
     * {@code retrieval-plugin-entrypoint-xml} under a kind invented in the fixture's own
     * {@code retrieval-profile.yml}. The two rendezvous use DIFFERENT paths, so neither is ambiguous and
     * each hop is attributable to its own target.
     *
     * <p>The rule declares a {@code handler} map with {@code classAttribute} and {@code methodAttribute}
     * because a rule carrying neither {@code handler} nor {@code join} is skipped as
     * {@code entrypoint-xml.malformed_settings} and would mint nothing at all — a silent fixture fault
     * that would read as a feature failure.
     */
    private McpRetrievalFacade indexAndBindWithForeignRoute() throws Exception {
        writeFixture();
        write("src/main/java/com/acme/probe/ProbeHandler.java", """
                package com.acme.probe;

                public class ProbeHandler {
                  public String probe() { return "probe"; }
                }
                """);
        write("src/main/java/com/acme/sync/ProbeClient.java", """
                package com.acme.sync;

                import org.springframework.web.client.RestTemplate;

                public class ProbeClient {

                  private static final String PROBE_PATH = "/api/probe";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PROBE_PATH, String.class);
                  }
                }
                """);
        write("webapp/WEB-INF/routes.xml", """
                <site-conf xmlns="http://ofbiz.apache.org/Site-Conf">
                  <request-map uri="/api/probe" method="get">
                    <event type="java" path="com.acme.probe.ProbeHandler" invoke="probe"/>
                  </request-map>
                </site-conf>
                """);
        write("retrieval-profile.yml", """
                pluginSettings:
                  entrypoint-xml:
                    rules:
                      - name: acme.routes
                        kind: acme.rendezvous.probe
                        files: ["**/WEB-INF/routes.xml"]
                        element: request-map
                        idAttributes: [uri, method]
                        urlAttribute: uri
                        handler:
                          childElement: event
                          where: { type: java }
                          classAttribute: path
                          methodAttribute: invoke
                """);
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
        return mcp;
    }
}
