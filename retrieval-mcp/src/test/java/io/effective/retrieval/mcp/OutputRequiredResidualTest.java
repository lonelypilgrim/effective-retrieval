package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 399 (FR-002, FR-005, SC-002) — output `required` conformance over ALL 30 served tools.
 *
 * <p>Feature 398 gated three, defined by "declares a top-level `data` property". That is not "the
 * row-carrying tools" — `impact` carries rows under `impacted`, `search_source` under `hits`,
 * `resolve_symbol` under `candidates` — and it filed ROADMAP `#316` for the remainder.
 *
 * <p><b>Classification is the new work.</b> An absent `required` key is either:
 * <ul>
 *   <li><b>CLASS A</b> — its declared type is Rule-1-droppable, so `ResponseJson.stripEmpties`
 *       explains the absence. The schema's claim is wrong and the key leaves `required`.</li>
 *   <li><b>CLASS B</b> — its declared type is present and non-droppable, so nothing explains the
 *       absence: the producer never emits it. Not this feature's to fix; an enumerated, asserted
 *       exemption so the disposition stays visible. <b>EMPTY at HEAD</b> — this spec's two candidate
 *       examples ({@code resolve_symbol.truncated}, {@code check_facts.omittedCount}) were refuted
 *       as measurement artifacts, one from unioning branches and one from a malformed request.</li>
 *   <li><b>UNCLASSIFIED</b> — no declared type at all. Cannot be classified and therefore cannot be
 *       exempted; it fails by name. Sabotage S5 found the two-way split silently exempting these.</li>
 * </ul>
 */
class OutputRequiredResidualTest {

    static final ServedSchemas SEAM = ServedSchemas.served();

    /** Feature 411: a fixture type whose declared members have no dependents either. */
    static final String IMPACT_HONEST_ZERO = "java.class:example.GreeterTest";

    /** T005 — the recorded request per tool. `Optional.empty()` means "cannot be served here". */
    static Optional<Map<String, Object>> request(String tool) {
        String id = artifactId();
        return switch (tool) {
            case "assemble_fix_context", "describe_artifact_structure", "get_artifact",
                 "get_code_fragment", "get_test_coverage" ->
                    Optional.of(Map.of("artifactId", id));
            // Feature 411 re-pin: `Greeter`'s honest zero was the #329 defect. Its members have
            // dependents, so impact now answers rows for it. The recorded absence is observed instead on
            // a type with genuinely no dependents (asserted by theImpactRequestIsAGenuineHonestZero).
            case "impact" -> Optional.of(Map.of("artifactId", IMPACT_HONEST_ZERO));
            case "assemble_related_context" -> Optional.of(Map.of("prompt", "how does Greeter work"));
            case "assemble_review_context" ->
                    Optional.of(Map.of("role", "reviewer", "targets", List.of(id)));
            // `subject` is an object with a `ref`, not a bare id — the first version of this
            // request was malformed and the tool answered with a status:error payload. The FR-004
            // bar caught it; the error-envelope check did not, because this tool reports failure in
            // `status` rather than in an `error` key.
            case "check_facts" -> Optional.of(Map.of("claims",
                    List.of(Map.of("predicate", "has-kind",
                            "subject", Map.of("ref", id),
                            "object", Map.of("ref", "java.class")))));
            case "detect_smells", "get_architecture", "get_plugin_info", "quality_report" ->
                    Optional.of(Map.of());
            // Feature 518: a path page (with `to`) with no path between the two; `from` alone answers the flow
            // family, now its own branch.
            case "explain_related" -> Optional.of(Map.of("from", id, "to", IMPACT_HONEST_ZERO));
            case "explain_stack_trace" -> Optional.of(Map.of("stackTrace",
                    "java.lang.RuntimeException\n\tat example.Greeter.greet(Greeter.java:12)"));
            case "find_unreferenced" -> Optional.of(Map.of("mode", "no_test"));
            case "get_tool_docs" -> Optional.of(Map.of("toolName", "search_artifacts"));
            case "manage_project_index" -> Optional.of(Map.of("action", "inspect"));
            case "query_graph" -> Optional.of(Map.of("from", id));
            case "recommend_tests" -> Optional.of(Map.of("artifactIds", List.of(id)));
            case "resolve_symbol" -> Optional.of(Map.of("name", "Greeter"));
            case "search_artifacts" -> Optional.of(Map.of("query", "Greeter"));
            case "search_source" -> Optional.of(Map.of(
                    "query", "greet", "projectRoot", fixture().root().toString()));
            case "structural_search" -> Optional.of(Map.of("match", Map.of("kind", "java.class")));
            case "trace_boundary_flow" -> Optional.of(Map.of("entrypoint", id));
            case "traverse" -> Optional.of(Map.of("fromArtifactId", id));
            // Feature 493 re-pin, as 411 did for impact: `GreeterTest` names `Greeter`, so a Greeter rename now
            // has a java.type-reference finding. The recorded absence of `findings` / `missingEvidence` is observed
            // on the type nothing names instead (asserted by theValidateRequestIsAGenuineZeroFindingAnswer).
            case "validate_refactoring" ->
                    Optional.of(Map.of("artifactId", IMPACT_HONEST_ZERO, "changeType", "rename"));
            // Recorded as unservable HERE, with the reason, rather than served in a way that would
            // make the comparison mean something different from every other row (SC-004).
            case "manage_snapshot", "read_cached_result", "get_cluster_info" -> Optional.empty();
            default -> Optional.empty();
        };
    }

    /** Why a tool cannot be observed here. Published, never skipped (SC-004). */
    static final Map<String, String> UNSERVED = Map.of(
            "manage_snapshot", "writes a snapshot file; serving it would mutate the fixture",
            "read_cached_result", "needs a live resultHandle minted by another deferring call",
            "get_cluster_info", "clustering is not enabled on this fixture — it answers "
                    + "clustering.not_indexed, so its branch's absences are a not-configured state "
                    + "rather than a contract violation");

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

    /** One tool's reading: the branch it claimed and the absences, split by class. */
    record Reading(String tool, String reason, Set<String> classA, Set<String> classB,
                   Set<String> unclassified, ServedSchemas.OutputBranch branch) {
        boolean served() {
            return reason == null;
        }
    }

    static Reading read(String tool) {
        return read(tool, SEAM);
    }

    /** The reading over an arbitrary served view, so sabotage S6 can plant one. */
    static Reading read(String tool, ServedSchemas seam) {
        Optional<Map<String, Object>> req = request(tool);
        if (req.isEmpty()) {
            return new Reading(tool, UNSERVED.get(tool), Set.of(), Set.of(), Set.of(), null);
        }
        Object page;
        try {
            page = fixture().invoke(tool, req.get());
        } catch (RuntimeException ex) {
            return new Reading(tool, "threw: " + ex.getMessage(), Set.of(), Set.of(), Set.of(), null);
        }
        if (page instanceof Map<?, ?> m && m.containsKey("error")) {
            return new Reading(tool, "error envelope: " + m.get("code"), Set.of(), Set.of(), Set.of(), null);
        }
        Set<String> wire = OutputRequiredConformanceTest.wireKeys(page);
        ServedSchemas.OutputBranch branch = seam.selectBranch(tool, wire);
        // FR-004: the request must be MEANINGFUL — a non-deferral page carrying at least one of the
        // branch's required keys. A page-emptying request makes everything look absent and must not
        // license a `required` edit (398 learned this on a query-less search_artifacts).
        // A branch that requires NOTHING is trivially conformant; the bar cannot be met and does
        // not need to be. Four tools (get_plugin_info, assemble_related_context,
        // trace_boundary_flow, assemble_review_context) declare an empty `required`.
        boolean meaningful = branch.required().isEmpty()
                || branch.required().stream().anyMatch(wire::contains);
        if (!meaningful) {
            return new Reading(tool, "request empties the page: none of "
                    + branch.required() + " present", Set.of(), Set.of(), Set.of(), branch);
        }
        Set<String> classA = new TreeSet<>();
        Set<String> classB = new TreeSet<>();
        Set<String> unclassified = new TreeSet<>();
        for (String key : branch.required()) {
            if (wire.contains(key)) {
                continue;
            }
            Set<String> types = ServedSchemas.declaredTypes(branch.properties().get(key));
            // THREE outcomes, not two. A key with no declared `type` cannot be classified, and
            // folding it into CLASS B would EXEMPT it — sabotage S5 found exactly that: a no-match
            // resolve_symbol page left `unique` absent, `unique` declares no type, and the guard
            // reported a clean run. "I could not tell" must fail, not pass.
            if (types.isEmpty()) {
                unclassified.add(key);
            } else if (ServedSchemas.isRule1Droppable(types)) {
                classA.add(key);
            } else {
                classB.add(key);
            }
        }
        return new Reading(tool, null, classA, classB, unclassified, branch);
    }

    static List<Reading> readAll() {
        return readAll(SEAM);
    }

    static List<Reading> readAll(ServedSchemas seam) {
        return seam.names().stream().map(t -> read(t, seam)).toList();
    }

    /** The FR-002 violations over an arbitrary served view (sabotage S6). */
    static List<String> violations(ServedSchemas seam) {
        List<String> out = new ArrayList<>();
        for (Reading r : readAll(seam)) {
            if (!r.served()) {
                continue;
            }
            r.classA().forEach(k -> out.add(r.tool() + "." + k));
            r.unclassified().forEach(k -> out.add(r.tool() + "." + k));
        }
        return out;
    }

    /** CLASS_B_EXEMPT, DERIVED here in the same step that classifies (never from a later constant). */
    static Set<String> derivedClassB() {
        Set<String> out = new TreeSet<>();
        readAll().stream().filter(Reading::served)
                .forEach(r -> r.classB().forEach(
                        k -> out.add(r.tool() + "#" + r.branch().index() + "." + k)));
        return out;
    }

    // ---- T006c: coverage. A skip is never a pass. -----------------------------------------------

    /**
     * CLASS-B-EXEMPT, FROZEN. Empty at HEAD — every absence observed on a claimed branch was
     * Rule-1-explicable (spec Finding 5 refutes this feature's own two candidate examples).
     *
     * <p>Empty is a MEASURED result and is asserted as one: it says "we classified every observed
     * absence and none was Class B", not "we did not look". A future boolean or integer required
     * key that stops being emitted reddens the exact-equality assertion below instead of quietly
     * acquiring an exemption nobody reads.
     */
    static final Set<String> CLASS_B_EXEMPT = Set.of();

    @Test
    @SuppressWarnings("unchecked")
    void theImpactRequestIsAGenuineHonestZero() {
        // Without this, a typo in IMPACT_HONEST_ZERO would answer impact.artifact_not_found, which also
        // omits `impacted`, and the recorded absence would pass for the wrong reason.
        Map<String, Object> page = (Map<String, Object>) fixture().invoke("impact", request("impact").orElseThrow());
        List<String> codes = new ArrayList<>();
        ((List<Map<String, Object>>) page.get("diagnostics")).forEach(d -> codes.add(String.valueOf(d.get("code"))));

        assertThat(codes).contains("impact.member_rollup", "impact.no_dependents")
                .doesNotContain("impact.artifact_not_found");
        assertThat(OutputRequiredConformanceTest.wireKeys(page))
                .doesNotContain("impacted", "responseConfidence").contains("diagnostics");
        // And the old origin is no longer an honest zero: the roll-up is what moved the recorded request.
        Map<String, Object> greeter = (Map<String, Object>) fixture().invoke("impact",
                Map.of("artifactId", artifactId()));
        assertThat((List<?>) greeter.get("impacted")).isNotEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theValidateRequestIsAGenuineZeroFindingAnswer() {
        // A typo in the re-pinned subject would answer validate_refactoring.subject_not_found, which also omits
        // `findings`: the recorded absence must be an ok answer with nothing to report.
        Map<String, Object> page = (Map<String, Object>) fixture().invoke("validate_refactoring",
                request("validate_refactoring").orElseThrow());
        assertThat(page.get("status")).isEqualTo("ok");
        assertThat(page.get("overall")).isEqualTo("SAFE");
        assertThat(OutputRequiredConformanceTest.wireKeys(page)).doesNotContain("findings", "missingEvidence");
        // And the old subject is no longer a zero-finding answer: its type dependent is what moved the request.
        Map<String, Object> greeter = (Map<String, Object>) fixture().invoke("validate_refactoring",
                Map.of("artifactId", artifactId(), "changeType", "rename"));
        assertThat((List<Map<String, Object>>) greeter.get("findings"))
                .anySatisfy(f -> assertThat(f.get("domain")).isEqualTo("java.type-reference"));
    }

    @Test
    void theClassBExemptionIsExactlyTheFrozenSet() {
        assertThat(derivedClassB())
                .as("exact equality, not size. A new Class B key must be a deliberate, visible "
                        + "addition to this constant — never an absence that silently acquires an "
                        + "exemption.")
                .isEqualTo(CLASS_B_EXEMPT);
    }

    /**
     * Anti-overshoot in the direction the other test cannot see: a key PRESENT on the wire must
     * still be required. {@code aDroppableKeyThatIsPresentStaysRequired} iterates keys that remain,
     * so an extra removal is invisible to it — it can only confirm what survived.
     */
    @Test
    void noWirePresentKeyWasRemovedFromItsBranch() {
        List<String> overshot = new ArrayList<>();
        for (Reading r : readAll()) {
            if (!r.served()) {
                continue;
            }
            Set<String> wire = OutputRequiredConformanceTest.wireKeys(
                    fixture().invoke(r.tool(), request(r.tool()).orElseThrow()));
            ResidualContractProseTest.REMOVED.getOrDefault(r.tool(), Set.of()).stream()
                    .filter(wire::contains)
                    .forEach(k -> overshot.add(r.tool() + "." + k));
        }
        assertThat(overshot)
                .as("only OBSERVED ABSENCES move (#316's refusal): a key present on the recorded "
                        + "request must remain in its branch's `required`")
                .isEmpty();
    }

    @Test
    void everyServedToolIsEitherObservedOrPublishedAsUnserved() {
        List<Reading> all = readAll();
        List<String> observed = all.stream().filter(Reading::served).map(Reading::tool).toList();
        List<String> unserved = all.stream().filter(r -> !r.served()).map(Reading::tool).toList();

        // The identity `observed + unserved == names().size()` was asserted here and DELETED: it
        // cannot fail, because readAll() maps names() one-to-one and served() partitions the result.
        // The assertion that actually closes the hole is the exact unserved set below — a tool that
        // stops being servable must be added to UNSERVED deliberately, by name, with a reason.
        assertThat(unserved)
                .as("the tools this fixture cannot serve, published by name rather than skipped")
                .containsExactlyInAnyOrder(UNSERVED.keySet().toArray(String[]::new));
    }

    // ---- T006a: the standing conformance assertion ----------------------------------------------

    @Test
    void everySelectedBranchesRequiredKeysReachTheWireExceptTheExemptOnes() {
        List<String> violations = new ArrayList<>();
        for (Reading r : readAll()) {
            if (!r.served()) {
                continue;
            }
            r.classA().forEach(k -> violations.add(r.tool() + "." + k + " (CLASS-A)"));
            r.unclassified().forEach(k -> violations.add(
                    r.tool() + "." + k + " (UNCLASSIFIED: no declared type — cannot be exempted)"));
        }
        assertThat(violations)
                .as("on the selected branch, `required` minus CLASS-B-EXEMPT must reach the client. "
                        + "A Rule-1-droppable key cannot be `required` and honest at the same time.")
                .isEmpty();
    }

    // ---- T006b: anti-overshoot -------------------------------------------------------------------
    // `aDroppableKeyThatIsPresentStaysRequired` lived here and was DELETED as vacuous: classA is
    // built under `if (wire.contains(key)) continue;`, so a wire-present key can never be in it and
    // no mutation could redden the assertion. `noWirePresentKeyWasRemovedFromItsBranch` above is the
    // real form — it reads the frozen REMOVED set against the wire.


    // ---- the freeze report -----------------------------------------------------------------------

    @Test
    void emitsTheHeadClassification() {
        StringBuilder out = new StringBuilder(
                "| tool | branch | CLASS-A (Rule 1 explains) | CLASS-B (nothing does) | note |\n"
                        + "|---|---|---|---|---|\n");
        for (Reading r : readAll()) {
            out.append("| `%s` | %s | %s | %s | %s |%n".formatted(
                    r.tool(),
                    r.branch() == null ? "—" : "#" + r.branch().index(),
                    r.classA().isEmpty() ? "—" : r.classA(),
                    r.classB().isEmpty() ? "—" : r.classB() + (r.unclassified().isEmpty() ? ""
                            : " UNCLASSIFIED" + r.unclassified()),
                    r.reason() == null ? "" : r.reason()));
        }
        System.out.println("=== FR-005 HEAD classification ===\n" + out);
        System.out.println("=== derived CLASS_B_EXEMPT === " + derivedClassB());
        assertThat(readAll()).isNotEmpty();
    }
}
