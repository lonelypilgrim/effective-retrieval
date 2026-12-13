package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 500 (T002, TQ-004, FR-006): for the six kinds {@code validate_refactoring} already supported, every response
 * is byte-identical to the one master's read model gave. The expected values were captured from master's code
 * ({@code d11df8099}) under {@code -Dvalidate500.capture=true} before any production change, on 493's mixed
 * fixture graph (every class-row domain, type references, supertypes, a capped caller domain, a collision candidate).
 * Each case serializes the whole {@link ValidationResult}, so any change in any field fails it.
 *
 * <p>One change is permitted, and it is named here rather than re-captured: the change-type refusal hint
 * ({@link ValidationResult#UNSUPPORTED_CHANGE_TYPE_HINT}) said move is "java.class/jpa.entity only". After 500 that
 * is false for every Java type kind, so FR-006 was amended (final diff gate, r1) to let that one string change.
 * The golden keeps master's bytes. The comparison swaps the new hint back to {@link #PRE_500_CHANGE_TYPE_HINT}
 * and checks that the swap hit exactly the refusal cases.
 */
class ValidateRefactoringTypeKindByteIdentityTest {

    private static final Path GOLDEN = Path.of("src/test/resources/500/v1-kind-responses.json");
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    /** Master's change-type hint, verbatim (d11df8099, ValidationResult.java:105-107). */
    static final String PRE_500_CHANGE_TYPE_HINT = "changeType must be one of rename, delete, signature-change "
            + "(java.method only), or move (java.class/jpa.entity only).";

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private record Case(String name, String subject, ChangeType change, String newName, String newSignature,
                        String newPath, boolean includeInferred) {}

    private static final String TARGET = "java.class:p.Target";
    private static final String HUB = "java.class:p.Hub";
    private static final String API = "java.interface:p.Api";
    private static final String METHOD = "java.method:p.Target#m()";
    private static final String BEAN = "spring.bean:targetBean";
    private static final String ENTITY = "jpa.entity:p.E";
    private static final String TABLE = "db.table:T";

    private static List<Case> cases() {
        List<Case> cases = new ArrayList<>();
        Map<String, String> subjects = new LinkedHashMap<>();
        subjects.put("class", TARGET);
        subjects.put("hub", HUB);
        subjects.put("interface", API);
        subjects.put("method", METHOD);
        subjects.put("bean", BEAN);
        subjects.put("entity", ENTITY);
        subjects.put("table", TABLE);
        for (boolean inferred : List.of(true, false)) {
            String s = inferred ? "" : "/no-inferred";
            for (Map.Entry<String, String> e : subjects.entrySet()) {
                String n = e.getKey();
                String id = e.getValue();
                cases.add(new Case(n + "-rename" + s, id, ChangeType.RENAME, null, null, null, inferred));
                cases.add(new Case(n + "-delete" + s, id, ChangeType.DELETE, null, null, null, inferred));
                cases.add(new Case(n + "-move-pkg" + s, id, ChangeType.MOVE, null, null, "r.Moved", inferred));
                cases.add(new Case(n + "-move-same" + s, id, ChangeType.MOVE, null, null,
                        id.substring(id.indexOf(':') + 1), inferred));
                cases.add(new Case(n + "-move-none" + s, id, ChangeType.MOVE, null, null, null, inferred));
                cases.add(new Case(n + "-signature" + s, id, ChangeType.SIGNATURE_CHANGE, null, "m(int)", null,
                        inferred));
            }
            // Collision probes: a class renamed onto an existing class (BREAKING), onto a free name, and a method
            // "changed" to its own signature (a self-rename: no probe).
            cases.add(new Case("class-rename-collides" + s, TARGET, ChangeType.RENAME, "Hub", null, null, inferred));
            cases.add(new Case("class-rename-free" + s, TARGET, ChangeType.RENAME, "Free", null, null, inferred));
            cases.add(new Case("method-signature-self" + s, METHOD, ChangeType.SIGNATURE_CHANGE, null, "m()",
                    null, inferred));
        }
        // The refusals that must keep their status (their hint text is FR-005's one permitted change, pinned in
        // ValidateRefactoringReadModelUnsupportedKindTest, so they are not part of this byte pin).
        return cases;
    }

    @Test
    void everyResponseForTheSixV1KindsEqualsMastersBytes() throws IOException {
        GraphSnapshot snapshot = ValidateRefactoringTypeReferenceIdentityTest.mixed();
        Map<String, String> current = new LinkedHashMap<>();
        List<String> swapped = new ArrayList<>();
        for (Case c : cases()) {
            ValidationResult result = readModel.validate(snapshot, c.subject(), c.change(), c.newName(),
                    c.newSignature(), c.newPath(), c.includeInferred());
            String bytes = JSON.writeValueAsString(result);
            String asMaster = bytes.replace(ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT, PRE_500_CHANGE_TYPE_HINT);
            if (!asMaster.equals(bytes)) {
                swapped.add(c.name());
            }
            current.put(c.name(), asMaster);
        }
        if (Boolean.getBoolean("validate500.capture")) {
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(current) + "\n",
                    StandardCharsets.UTF_8);
        }
        Map<String, String> golden = JSON.readValue(Files.readString(GOLDEN, StandardCharsets.UTF_8),
                new TypeReference<LinkedHashMap<String, String>>() { });

        assertThat(golden.keySet()).containsExactlyInAnyOrderElementsOf(current.keySet());
        for (Map.Entry<String, String> e : current.entrySet()) {
            assertThat(e.getValue()).as(e.getKey()).isEqualTo(golden.get(e.getKey()));
        }
        // The swap is exactly the change-type refusals: the golden cases carrying master's hint, nothing else.
        List<String> refusals = golden.entrySet().stream()
                .filter(e -> e.getValue().contains(PRE_500_CHANGE_TYPE_HINT)).map(Map.Entry::getKey).toList();
        assertThat(refusals).hasSize(30);
        assertThat(swapped).containsExactlyInAnyOrderElementsOf(refusals);
    }

    @Test
    void theNewChangeTypeHintDiffersFromMastersOnlyInTheMoveKinds() {
        assertThat(ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT).isNotEqualTo(PRE_500_CHANGE_TYPE_HINT);
        assertThat(ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT.replace("(Java types and jpa.entity only: "
                + "java.class, java.interface, java.enum, java.record, java.annotation, jpa.entity)",
                "(java.class/jpa.entity only)")).isEqualTo(PRE_500_CHANGE_TYPE_HINT);
    }

    /** The pin is not vacuous: it covers ok verdicts with findings in several domains, and both refusal statuses. */
    @Test
    void theCapturedSurfaceExercisesFindingsAndRefusals() throws IOException {
        Map<String, String> golden = JSON.readValue(Files.readString(GOLDEN, StandardCharsets.UTF_8),
                new TypeReference<LinkedHashMap<String, String>>() { });
        assertThat(golden).hasSize(cases().size());
        assertThat(golden.get("class-delete")).contains("\"status\":\"ok\"", "java.type-reference",
                "spring.injection", "web.servlet", "java.caller");
        assertThat(golden.get("class-rename-collides")).contains("nameCollision");
        assertThat(golden.get("method-signature-self")).doesNotContain("Collision");
        assertThat(golden.get("hub-rename")).contains("\"findingsTruncated\":true");
        assertThat(golden.get("bean-move-pkg")).contains("validation.unsupported_change_type");
        assertThat(golden.get("class-signature")).contains("validation.unsupported_change_type");
        assertThat(golden.get("class-move-same")).contains("same-FQN move");
    }
}
