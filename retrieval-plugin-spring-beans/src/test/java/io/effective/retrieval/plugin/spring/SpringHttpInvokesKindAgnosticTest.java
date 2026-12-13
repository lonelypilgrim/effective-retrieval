package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 367 (ROADMAP #194 half one, US1/P1) — the rendezvous is KIND-AGNOSTIC: the candidate
 * population is every artifact carrying a non-empty {@code List<String>} {@code urlPatterns}, whatever
 * kind minted it (FR-001, W1).
 *
 * <p><b>Every target kind in this class is INVENTED for the test</b> ({@code acme.rendezvous.probe},
 * {@code zeta.gateway.route}) and neither is {@code jaxrs.endpoint} — TQ-006. That is the whole
 * evidentiary point: a predicate widened to a two-kind allowlist ({@code spring.endpoint} plus one
 * real foreign kind) passes a {@code jaxrs.endpoint} fixture and fails these. A kind nobody could have
 * enumerated is the only fixture that distinguishes "kind-agnostic" from "one entry longer".
 *
 * <p>The two invented kinds are chosen so their artifact ids sort {@code acme… < zeta…}, and
 * {@link #tWiden4_mixedKindPopulationEmitsInAscendingArtifactIdOrder} deliberately hands them to the
 * extractor in the REVERSE order, so the ascending-id emission FR-003 requires is observed rather than
 * inherited from the input list.
 *
 * <p>Cells and their TDD classification (tasks.md Phase 2):
 * <ul>
 *   <li>{@code T-widen-1} <b>drives</b> — SC-006/TQ-006, the invented-kind mint;</li>
 *   <li>{@code T-widen-2} <b>pins</b> — three empty shapes mint nothing today and after;</li>
 *   <li>{@code T-widen-4} <b>drives</b> — FR-003 ordering over a mixed-kind population;</li>
 *   <li>{@code T-amb-1} <b>drives</b> — TQ-010, the cross-kind ambiguity diagnostic;</li>
 *   <li>{@code T-text-1b} / {@code T-text-2b} <b>drive</b> — FR-004/SC-009a exact strings;</li>
 *   <li>{@code T-r4-1..3} <b>pin</b> — TQ-009, R-4 exact equality survives the widening.</li>
 * </ul>
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class SpringHttpInvokesKindAgnosticTest {

    /** An artifact kind no allowlist could anticipate — the point of SC-006 (TQ-006). */
    private static final String PROBE_KIND = "acme.rendezvous.probe";
    /** A SECOND invented kind, so the mixed-kind cells are mixed in kind and not only in id. */
    private static final String GATEWAY_KIND = "zeta.gateway.route";

    private static final String PING_PATH = "/api/ping";
    private static final String PROBE_ID = PROBE_KIND + ":com.acme.probe.ProbeRoute#ping()";
    private static final String GATEWAY_ID = GATEWAY_KIND + ":com.acme.gateway.GatewayRoute#ping()";
    private static final String CLIENT_METHOD_ID =
            ArtifactIds.javaMethod("com.acme.client.ProbeClient", "call", List.of("String"));

    // ===== T-widen-1 (drives): an invented kind carrying urlPatterns is a rendezvous candidate =====

    /**
     * T-widen-1 — SC-006/FR-001/FR-005. Exactly one link, asserted on the exact link id, the exact
     * target id, {@code INFERRED}, and the exact {@code fields} key set with both values equal to the
     * matched path. {@code hasSize(1)} alone would pass against a mint to the wrong target.
     */
    @Test
    void tWiden1_inventedKindWithUrlPatterns_mintsExactlyOneInferredLink(@TempDir Path project)
            throws IOException {
        writeProbeClient(project);
        // CONTROL ARM, and it is what makes the red below readable. The same client, the same path, the
        // same java.method — but a spring.endpoint target — mints today. So when the invented-kind arm
        // mints zero, the difference is the target's KIND and nothing else: not an unrecognised call
        // site, not a missing enclosing method, not a path that failed to recover.
        assertThat(extract(project, artifacts(project, SpringLinkTestFixtures.springEndpoint(
                "com.acme.probe.SpringProbeController", "ping()", List.of(PING_PATH))))).hasSize(1);

        List<Link> links = extract(project, artifacts(project, foreignRoute(PROBE_ID, PROBE_KIND,
                List.of(PING_PATH))));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.id()).isEqualTo(CLIENT_METHOD_ID + ":spring.http.invokes:" + PROBE_ID);
        assertThat(link.sourceId()).isEqualTo(CLIENT_METHOD_ID);
        assertThat(link.targetId()).isEqualTo(PROBE_ID);
        assertThat(link.type()).isEqualTo("spring.http.invokes");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("spring-beans");
        assertThat(link.fields()).containsOnlyKeys("clientPath", "matchedPattern")
                .containsEntry("clientPath", PING_PATH)
                .containsEntry("matchedPattern", PING_PATH);
    }

    // ===== T-widen-2 (pins): the three empty shapes of urlPatterns =====

    /**
     * T-widen-2, shape 1 — <b>pins</b>. A candidate carrying NO {@code urlPatterns} field mints nothing
     * and emits no ambiguity diagnostic. Green before the widening (the kind filter excludes it) and
     * after (the field predicate excludes it); it is not reshaped to fail. What it protects is R-6: the
     * widened predicate adds no guard because {@code SpringBeanIndex.stringListField} already returns
     * {@code List.of()} here, and this cell is what would go red if that stopped being true.
     */
    @Test
    void tWiden2a_inventedKindWithoutUrlPatterns_mintsNothingAndEmitsNoDiagnostic(@TempDir Path project)
            throws IOException {
        assertNoMintAndNoAmbiguity(project, foreignRoute(PROBE_ID, PROBE_KIND, null));
    }

    /** T-widen-2, shape 2 — <b>pins</b>: an EMPTY {@code urlPatterns} list is not a candidate. */
    @Test
    void tWiden2b_inventedKindWithEmptyUrlPatterns_mintsNothingAndEmitsNoDiagnostic(@TempDir Path project)
            throws IOException {
        assertNoMintAndNoAmbiguity(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of()));
    }

    /**
     * T-widen-2, shape 3 — <b>pins</b>: a {@code urlPatterns} list holding only non-{@code String}
     * entries is not a candidate. This is the shape a hand-rolled {@code fields.get("urlPatterns")
     * != null} guard would admit, and {@code stringListField} is what refuses it.
     */
    @Test
    void tWiden2c_inventedKindWithNonStringUrlPatterns_mintsNothingAndEmitsNoDiagnostic(
            @TempDir Path project) throws IOException {
        assertNoMintAndNoAmbiguity(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of(1, 2)));
    }

    // ===== T-widen-4 (drives): ordering across a mixed-kind population =====

    /**
     * T-widen-4 — FR-003/W2. Two targets of DIFFERENT invented kinds declare the same path and are
     * handed to the extractor in DESCENDING id order; the links and the diagnostic's {@code endpointIds}
     * both come back ASCENDING by artifact id, asserted as exact ordered lists. Handing them in reverse
     * is what makes this an ordering assertion rather than an echo of the input.
     */
    @Test
    void tWiden4_mixedKindPopulationEmitsInAscendingArtifactIdOrder(@TempDir Path project)
            throws IOException {
        writeProbeClient(project);
        // Reverse order in, ascending order out.
        List<Artifact> artifacts = artifacts(project,
                foreignRoute(GATEWAY_ID, GATEWAY_KIND, List.of(PING_PATH)),
                foreignRoute(PROBE_ID, PROBE_KIND, List.of(PING_PATH)));
        assertThat(artifacts).extracting(Artifact::id).containsSequence(GATEWAY_ID, PROBE_ID);
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts);

        List<Link> links = new SpringHttpInvokesLinkExtractor().extract(context);

        assertThat(links).extracting(Link::targetId).containsExactly(PROBE_ID, GATEWAY_ID);
        assertThat(ambiguity(context).details().get("endpointIds"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
                .containsExactly(PROBE_ID, GATEWAY_ID);
    }

    // ===== T-amb-1 (drives): a CROSS-KIND ambiguity is one diagnostic naming two distinct ids =====

    /**
     * T-amb-1 — TQ-010/SC-005. Two targets of different kinds declaring one path are two contracts:
     * exactly two links and exactly ONE {@code spring.http.invokes_ambiguous} WARN whose affected-ids
     * list holds two DISTINCT ids. SC-005 fails on its own terms if the widening ever produced an
     * ambiguity WARN naming fewer than two ids, so the distinctness is asserted, not the size alone.
     */
    @Test
    void tAmb1_twoDifferentKindsOnOnePath_mintTwoLinksAndOneAmbiguityNamingBoth(@TempDir Path project)
            throws IOException {
        writeProbeClient(project);
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project),
                artifacts(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of(PING_PATH)),
                        foreignRoute(GATEWAY_ID, GATEWAY_KIND, List.of(PING_PATH))));

        List<Link> links = new SpringHttpInvokesLinkExtractor().extract(context);

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsExactly(PROBE_ID, GATEWAY_ID);
        assertThat(links).extracting(Link::sourceId).containsOnly(CLIENT_METHOD_ID);
        Diagnostic diagnostic = ambiguity(context);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.producer()).isEqualTo("spring-beans");
        assertThat(diagnostic.affectedArtifactIds()).containsExactly(PROBE_ID, GATEWAY_ID);
        assertThat(diagnostic.affectedArtifactIds()).doesNotHaveDuplicates().hasSize(2);
        // FR-005 / W4 freeze: the details map gains no target-kind key; the kind is on the artifact.
        assertThat(diagnostic.details()).containsOnlyKeys("sourceId", "clientPath", "endpointIds");
    }

    // ===== T-text-1b / T-text-2b (drive): FR-004, both texts, on a NON-spring.endpoint target =====

    /**
     * T-text-1b — FR-004 site 1 / SC-009a. The minted link's description names the TARGET'S OWN kind,
     * asserted on the exact string. Today it says {@code spring.endpoint} for a target whose kind is
     * {@code acme.rendezvous.probe}, which is the lie FR-004 exists to remove.
     */
    @Test
    void tText1b_descriptionNamesTheForeignTargetsOwnKind(@TempDir Path project) throws IOException {
        writeProbeClient(project);

        List<Link> links = extract(project, artifacts(project,
                foreignRoute(PROBE_ID, PROBE_KIND, List.of(PING_PATH))));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).reason())
                .isEqualTo("Spring HTTP client path /api/ping matches acme.rendezvous.probe urlPatterns");
    }

    /**
     * T-text-2b — FR-004 site 2 / SC-009a. The ambiguity message names the SORTED DISTINCT SET of the
     * matched targets' kinds, asserted on the exact string. It describes n ≥ 2 targets that need not
     * share a kind, so naming a single kind would re-introduce the same lie in a subtler form (W4).
     */
    @Test
    void tText2b_ambiguityMessageNamesTheSortedDistinctSetOfMatchedKinds(@TempDir Path project)
            throws IOException {
        writeProbeClient(project);
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project),
                artifacts(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of(PING_PATH)),
                        foreignRoute(GATEWAY_ID, GATEWAY_KIND, List.of(PING_PATH))));

        new SpringHttpInvokesLinkExtractor().extract(context);

        assertThat(ambiguity(context).message()).isEqualTo(
                "Client path /api/ping matches 2 endpoint contracts "
                        + "(acme.rendezvous.probe, zeta.gateway.route); "
                        + "one spring.http.invokes link was minted per endpoint.");
    }

    // ===== T-r4-1..3 (pin): R-4 exact character equality, against a foreign target =====

    /**
     * T-r4-1 — <b>pins</b> R-4 (prefix). The stored pattern is {@code /api/ping/detail} and the client
     * path {@code /api/ping} is a proper prefix of it: zero links. Feature 344's {@code :1263} pins the
     * same refusal against a {@code spring.endpoint}; this cell pins that widening the POPULATION did
     * not widen the MATCH — the exact conflation R-4 forbids.
     */
    @Test
    void tR41_prefixAgainstForeignTarget_mintsZeroLinks(@TempDir Path project) throws IOException {
        assertNoMintAndNoAmbiguity(project,
                foreignRoute(PROBE_ID, PROBE_KIND, List.of("/api/ping/detail")));
    }

    /** T-r4-2 — <b>pins</b> R-4 (trailing slash): {@code /api/ping/} is a real mismatch, not formatting. */
    @Test
    void tR42_trailingSlashAgainstForeignTarget_mintsZeroLinks(@TempDir Path project) throws IOException {
        assertNoMintAndNoAmbiguity(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of("/api/ping/")));
    }

    /** T-r4-3 — <b>pins</b> R-4 (case): {@code /API/PING} does not match {@code /api/ping}. */
    @Test
    void tR43_caseMismatchAgainstForeignTarget_mintsZeroLinks(@TempDir Path project) throws IOException {
        assertNoMintAndNoAmbiguity(project, foreignRoute(PROBE_ID, PROBE_KIND, List.of("/API/PING")));
    }

    // ===== harness =====

    /**
     * Asserts a zero that is a REFUSAL rather than an empty fixture: the target artifact and the
     * enclosing {@code java.method} are both really in the population first, and the extractor's own
     * diagnostic code is checked in isolation from any other producer's.
     */
    private static void assertNoMintAndNoAmbiguity(Path project, Artifact target) throws IOException {
        writeProbeClient(project);
        List<Artifact> artifacts = artifacts(project, target);
        assertThat(artifacts).extracting(Artifact::id).contains(target.id(), CLIENT_METHOD_ID);
        LinkContext context = SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts);

        assertThat(new SpringHttpInvokesLinkExtractor().extract(context)).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SpringHttpInvokesLinkExtractor.DIAGNOSTIC_AMBIGUOUS);
    }

    private static Diagnostic ambiguity(LinkContext context) {
        List<Diagnostic> ambiguous = context.diagnostics().stream()
                .filter(d -> SpringHttpInvokesLinkExtractor.DIAGNOSTIC_AMBIGUOUS.equals(d.code()))
                .toList();
        assertThat(ambiguous).hasSize(1);
        return ambiguous.get(0);
    }

    /** The enclosing {@code java.method} plus the foreign-kind targets under test, in the order given. */
    private static List<Artifact> artifacts(Path project, Artifact... targets) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.client.ProbeClient", "call",
                List.of("String")));
        artifacts.addAll(List.of(targets));
        return artifacts;
    }

    /**
     * A target artifact of an INVENTED kind carrying the {@code urlPatterns} shape every one of ER's
     * four route producers writes — a {@code List<String>} under that exact key. A {@code null}
     * {@code urlPatterns} omits the key entirely (the absent shape); anything else is stored verbatim,
     * including a list with no {@code String} entries.
     */
    private static Artifact foreignRoute(String id, String kind, List<?> urlPatterns) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        if (urlPatterns != null) {
            fields.put("urlPatterns", List.copyOf(urlPatterns));
        }
        String qualifiedName = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("foreign-producer", "webapp/routes.xml", 3, 3, "", "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", "/api/ping", qualifiedName, "summary " + id,
                id + " " + qualifiedName, "webapp/routes.xml", fields, "foreign-producer",
                "test-generation", List.of(evidence));
    }

    /** A RestTemplate client whose recovered path is the S1 constant-concat shape feature 344 defined. */
    private static void writeProbeClient(Path project) throws IOException {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/client",
                "ProbeClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class ProbeClient {

                  private static final String PING_PATH = "/api/ping";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);
    }

    private static List<Link> extract(Path project, List<Artifact> artifacts) {
        return new SpringHttpInvokesLinkExtractor().extract(SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts));
    }
}
