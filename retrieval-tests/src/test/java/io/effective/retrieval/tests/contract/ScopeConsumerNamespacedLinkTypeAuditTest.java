package io.effective.retrieval.tests.contract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, SC-005 / FR-010 — no SCOPE CONSUMER in core may hard-code a plugin-defined (namespaced)
 * link type.
 *
 * <p>Constitution Principle II: <i>"Closed enums for plugin-defined artifact kinds or link types are
 * forbidden in core APIs."</i> Principle I: core's default implementations <i>"MUST remain unaware of
 * plugin-specific artifact kinds, link types, file conventions, and framework semantics."</i> Before
 * feature 371 these two files held <b>19</b> namespaced names between them — five in
 * {@code GraphExpansionReranker.SCOPED_LINK_TYPES} and fourteen across
 * {@code RelatedExpansionPolicy}'s two tables — naming Struts, Spring, OFBiz, JPA, SQL and Liquibase
 * vocabulary from inside core.
 *
 * <p><b>Why this test exists at all.</b> The pre-impl critique gate found that <i>no task implemented
 * this check</i>, and that the followed-set tests would keep passing with the constants still in Java:
 * they assert what the consumers <i>follow</i>, which the frozen baseline reproduces exactly. Only an
 * audit over the source can tell the two apart.
 *
 * <p><b>Scope of the scan, and what is deliberately NOT scanned.</b> Production Java only.
 * {@code link-scope-baseline-ranking.json} is committed <i>data</i> with a named removal condition, and
 * scanning it would make this criterion unsatisfiable by construction — the whole design is that the
 * frozen record moves out of code and into a file scheduled for deletion. Core-generic bare names
 * ({@code calls}, {@code declares}, {@code tests}) are permitted: the prohibition is on
 * <i>plugin-defined</i> vocabulary, which in this codebase is namespaced by convention
 * (Principle II: <i>"MUST use namespaced strings"</i>).
 */
class ScopeConsumerNamespacedLinkTypeAuditTest {

    /** The two generic scope consumers — the ones whose whole job is "which edge types do I follow". */
    private static final List<String> SCOPE_CONSUMERS = List.of(
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/"
                    + "service/search/GraphExpansionReranker.java",
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/"
                    + "context/RelatedExpansionPolicy.java");

    /**
     * A namespaced link type in a string literal: at least one dot, lower-case segments, no slashes or
     * spaces. Deliberately also matches artifact kinds like {@code java.method} — the two files' only
     * remaining dotted literals are {@code perKindCaps}' artifact kinds, which are listed as accepted
     * exemptions below, so a false positive here is caught and named rather than silently tolerated.
     */
    private static final Pattern NAMESPACED_LITERAL =
            Pattern.compile("\"([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+)\"");

    /**
     * Artifact KINDS, not link types. {@code perKindCaps} bounds how many artifacts of a kind may enter
     * a packet; it is a response-shaping cap, not an edge-following decision, and it is not what
     * Principle II's "closed enum of link types" prohibits.
     *
     * <p>Listed explicitly rather than pattern-excluded: an exemption a future reader cannot see is how
     * an audit rots.
     */
    private static final List<String> ACCEPTED_ARTIFACT_KIND_EXEMPTIONS = List.of(
            "java.method", "java.class", "db.table", "test.method");

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !Files.exists(here.resolve("pom.xml").normalize())
                || (here != null && !Files.exists(here.resolve("retrieval-core-runtime")))) {
            here = here.getParent();
        }
        return here;
    }

    @Test
    @DisplayName("neither scope consumer hard-codes a plugin-defined link type")
    void scopeConsumersHoldNoNamespacedLinkTypes() throws IOException {
        Path root = repoRoot();
        assertThat(root).as("repository root must be locatable from the test working directory").isNotNull();

        List<String> offenders = new ArrayList<>();
        for (String relative : SCOPE_CONSUMERS) {
            Path file = root.resolve(relative);
            assertThat(file)
                    .as("scope consumer %s must exist — if it moved, this audit must move with it", relative)
                    .exists();

            String source = Files.readString(file, StandardCharsets.UTF_8);
            Matcher m = NAMESPACED_LITERAL.matcher(source);
            while (m.find()) {
                String literal = m.group(1);
                if (ACCEPTED_ARTIFACT_KIND_EXEMPTIONS.contains(literal)) {
                    continue;
                }
                offenders.add(relative + " -> \"" + literal + "\"");
            }
        }

        assertThat(offenders)
                .as("Feature 371 SC-005: a scope consumer names plugin-defined link types in core. "
                        + "Move them to link-scope-baseline-ranking.json (frozen record) or resolve them "
                        + "through LinkTypeGroupRegistry (live tier). Baseline before 371 was 19 such "
                        + "names; the target is 0.")
                .isEmpty();
    }

    @Test
    @DisplayName("the audit can actually fail — it finds a planted namespaced literal")
    void auditDetectsAPlantedOffender() {
        // A constancy control on the audit itself. An audit whose pattern silently matches nothing
        // reports a clean tree forever; feature 360 shipped three constant-true controls exactly this
        // way, and this feature's own counting errors twice came from a regex that matched less than it
        // appeared to. Prove the matcher fires before trusting an empty offender list.
        String planted = "Set.of(\"jaxrs.endpoint.handled_by\", \"calls\");";

        Matcher m = NAMESPACED_LITERAL.matcher(planted);
        List<String> found = new ArrayList<>();
        while (m.find()) {
            found.add(m.group(1));
        }

        assertThat(found)
                .as("the audit pattern must match a namespaced literal and must NOT match a bare one")
                .containsExactly("jaxrs.endpoint.handled_by");
    }

    @Test
    @DisplayName("the exemption list is artifact kinds only — no link type may hide in it")
    void exemptionsAreArtifactKindsNotLinkTypes() {
        // The exemption list is the audit's one soft spot: anything added here becomes invisible.
        // Pinning its exact contents means widening it is a reviewed diff rather than a quiet edit.
        assertThat(ACCEPTED_ARTIFACT_KIND_EXEMPTIONS)
                .containsExactly("java.method", "java.class", "db.table", "test.method");
    }
}
