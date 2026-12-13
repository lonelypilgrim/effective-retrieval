package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 US1 (FR-001, FR-004, SC-001) — a tool's declared {@code required} membership for
 * {@code projectRoot} must agree with whether it actually rejects a request omitting it.
 *
 * <p>ROADMAP {@code #306}: {@code search_source.schema.json} lists {@code projectRoot} as an
 * ordinary optional property while {@code SearchSourceTool} throws without it, so a client that
 * trusts the schema receives an error the schema says cannot happen.
 *
 * <p><b>Classification is by REASON, not by failure.</b> Nine of the ten tools in P-INPUT can fail
 * a call for reasons that have nothing to do with {@code projectRoot} — an unknown artifact id, a
 * cold index, an unbound project. Counting any of those as a {@code projectRoot} rejection would
 * make this test red on all ten and destroy the measurement SC-001 exists to make.
 */
class InputRequiredConformanceTest {

    static final ServedSchemas SEAM = ServedSchemas.served();

    /** What a call did, once the reason is taken into account. */
    private enum Outcome {
        /** Rejected, and the rejection names the {@code projectRoot} contract. */
        PROJECT_ROOT_CONTRACT,
        /** Rejected for something else entirely — not evidence about {@code projectRoot}. */
        OTHER_REJECTION,
        /** The tool proceeded. */
        SERVED
    }



    /**
     * Lazy so these helpers work when another test class drives them — sabotage S4's standing form
     * calls into this guard, and a @BeforeAll here would never have run for it.
     */
    static SchemaConformanceFixture fixture() {
        try {
            return SchemaConformanceFixture.shared();
        } catch (Exception ex) {
            throw new IllegalStateException("shared conformance fixture unavailable", ex);
        }
    }

    static String artifactId() {
        try {
            return SchemaConformanceFixture.sharedArtifactId();
        } catch (Exception ex) {
            throw new IllegalStateException("shared conformance fixture unavailable", ex);
        }
    }

    /**
     * T004a — the serving matrix: a minimal OTHERWISE WELL-FORMED request per P-INPUT tool, with
     * every other required key present. {@code projectRoot} is varied by the caller and is never
     * part of the base request.
     */
    private static Map<String, Object> baseRequest(String tool) {
        return switch (tool) {
            case "assemble_fix_context" -> Map.of("artifactId", artifactId());
            case "assemble_review_context" -> Map.of("role", "reviewer", "targets", List.of(artifactId()));
            case "get_architecture" -> Map.of();
            case "get_code_fragment" -> Map.of("artifactId", artifactId());
            case "get_test_coverage" -> Map.of("artifactId", artifactId());
            case "manage_project_index" -> Map.of("action", "inspect");
            case "quality_report" -> Map.of();
            case "recommend_tests" -> Map.of("artifactIds", List.of(artifactId()));
            case "search_source" -> Map.of("query", "greet");
            case "validate_refactoring" -> Map.of("artifactId", artifactId(), "changeType", "rename");
            default -> throw new IllegalStateException(
                    "P-INPUT gained '" + tool + "' and this matrix has no request for it. A tool "
                            + "left out here would be silently unmeasured, so this throws rather "
                            + "than skipping (T004a).");
        };
    }

    private static Outcome call(String tool, Map<String, Object> request) {
        Object page;
        try {
            page = fixture().invoke(tool, request);
        } catch (RuntimeException ex) {
            return namesTheProjectRootContract(ex)
                    ? Outcome.PROJECT_ROOT_CONTRACT
                    : Outcome.OTHER_REJECTION;
        }
        // A tool may REJECT by returning an error envelope rather than by throwing — structural_search
        // does exactly that for a malformed `match`. Reading only the throw treats such a rejection as
        // a successful serve, which would hide a projectRoot enforcement that reports itself this way.
        if (page instanceof Map<?, ?> map && map.containsKey("error")) {
            String rendered = String.valueOf(map).toLowerCase(Locale.ROOT);
            boolean namesParameter = rendered.contains("projectroot") || rendered.contains("project_root");
            boolean saysItIsNeeded = rendered.contains("require") || rendered.contains("missing")
                    || rendered.contains("invalid") || rendered.contains("blank");
            return namesParameter && saysItIsNeeded
                    ? Outcome.PROJECT_ROOT_CONTRACT
                    : Outcome.OTHER_REJECTION;
        }
        return Outcome.SERVED;
    }

    /**
     * True only when the failure is ABOUT {@code projectRoot} — the message names the parameter and
     * says it is required/missing/invalid. "Artifact not found" and "index not ready" are not
     * evidence about the project-root contract however loudly they fail.
     */
    private static boolean namesTheProjectRootContract(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            boolean namesParameter = message.contains("projectroot") || message.contains("project_root");
            boolean saysItIsNeeded = message.contains("require") || message.contains("missing")
                    || message.contains("invalid") || message.contains("blank");
            if (namesParameter && saysItIsNeeded) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> with(String tool, String projectRootValue) {
        Map<String, Object> request = new LinkedHashMap<>(baseRequest(tool));
        request.put("projectRoot", projectRootValue);
        return request;
    }

    // ---- FR-001 / SC-001 ------------------------------------------------------------------------

    /** The FR-001 comparison, over an arbitrary served view so sabotage S4 can plant one. */
    static List<String> mismatches(ServedSchemas seam) {
        List<String> mismatches = new ArrayList<>();
        for (String tool : seam.pInput()) {
            boolean declaredRequired = seam.inputRequired(tool).contains("projectRoot");
            boolean enforced = call(tool, baseRequest(tool)) == Outcome.PROJECT_ROOT_CONTRACT;
            if (declaredRequired != enforced) {
                mismatches.add("%s: schema says required=%s, tool enforces=%s"
                        .formatted(tool, declaredRequired, enforced));
            }
        }
        return mismatches;
    }

    @Test
    void declaredRequirednessMatchesEnforcementForProjectRoot() {
        List<String> mismatches = mismatches(SEAM);
        assertThat(mismatches)
                .as("every P-INPUT tool's declared projectRoot requiredness must match what it "
                        + "enforces (FR-001). A client that trusts the schema must not receive an "
                        + "error the schema says cannot happen.")
                .isEmpty();
    }

    /**
     * The measurement SC-001 pins: exactly one tool enforces the parameter. Without this, a change
     * that made every tool reject (or none) would still satisfy the bijection above.
     */
    @Test
    void exactlyOneToolEnforcesProjectRootAndTheRestDoNot() {
        List<String> enforcing = SEAM.pInput().stream()
                .filter(t -> call(t, baseRequest(t)) == Outcome.PROJECT_ROOT_CONTRACT)
                .toList();

        // The other nine must be SERVED, not merely "not PROJECT_ROOT_CONTRACT". Without this, all
        // nine could fail for unrelated reasons -- a cold index, a bad artifact id -- and SC-001's
        // "red on exactly search_source" would still pass while the fixture was broken.
        List<String> notServed = SEAM.pInput().stream()
                .filter(t -> !"search_source".equals(t))
                .filter(t -> call(t, baseRequest(t)) != Outcome.SERVED)
                .toList();
        assertThat(notServed)
                .as("the nine tools that do not enforce projectRoot must actually SERVE a page when "
                        + "it is omitted; anything else means the fixture, not the contract, decided "
                        + "this measurement")
                .isEmpty();

        assertThat(enforcing)
                .as("P3: of the tools declaring a projectRoot property, search_source is the only "
                        + "one that rejects a request omitting it — the other nine take a documented "
                        + "fallback. A different answer here means the population moved and SC-001's "
                        + "'red on exactly search_source' no longer describes this repository.")
                .containsExactly("search_source");
    }

    // ---- FR-004: the tri-state, RECORDED not fixed ----------------------------------------------

    @Test
    void blankAndEmptyAreRecordedAgainstTheSchemasOwnMinLength() {
        // The schema says minLength: 1, so "" violates it while " " does not; the code tests
        // isBlank(), so it rejects both. The disagreement is real and is published rather than
        // silently narrowed — changing minLength would change what a validating client may send.
        assertThat(call("search_source", with("search_source", " ")))
                .as("search_source rejects whitespace-only although the schema's minLength:1 admits it")
                .isEqualTo(Outcome.PROJECT_ROOT_CONTRACT);
        assertThat(call("search_source", with("search_source", "")))
                .as("search_source rejects the empty string, which minLength:1 also forbids")
                .isEqualTo(Outcome.PROJECT_ROOT_CONTRACT);
        assertThat(call("search_source", with("search_source", fixture().root().toString())))
                .as("a real root is served — the guard above must not be passing for a generic reason")
                .isEqualTo(Outcome.SERVED);
    }

    /** The tri-state table for {@code evidence/projectroot-tri-state.md}. */
    @Test
    void emitsTheTriStateTable() {
        StringBuilder table = new StringBuilder(
                "| tool | required? | omitted | \"\" | \" \" |\n|---|:--:|---|---|---|\n");
        for (String tool : SEAM.pInput()) {
            table.append("| `%s` | %s | %s | %s | %s |%n".formatted(
                    tool,
                    SEAM.inputRequired(tool).contains("projectRoot") ? "yes" : "no",
                    call(tool, baseRequest(tool)),
                    call(tool, with(tool, "")),
                    call(tool, with(tool, " "))));
        }
        System.out.println("=== FR-004 projectRoot tri-state ===\n" + table);
        assertThat(table.toString()).contains("search_source");
    }
}
