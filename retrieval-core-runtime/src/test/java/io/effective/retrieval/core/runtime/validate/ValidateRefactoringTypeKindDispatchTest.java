package io.effective.retrieval.core.runtime.validate;

import static io.effective.retrieval.core.runtime.validate.ValidateRefactoringTypeReferenceIdentityTest.typeReference;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/**
 * Feature 500 (T003, US1/US2, FR-001-FR-004, TQ-002/TQ-003): {@code java.enum}, {@code java.record} and
 * {@code java.annotation} subjects get exactly the {@code java.class} row.
 *
 * <p>The parity tests are the whole-response oracle. A twin graph gives a new-kind subject and a class subject the
 * same incoming links, in every class-row domain. Every response for the new kind, across every change type, with
 * {@code includeInferred} on and off, and with and without type-reference links in the index, must equal the class
 * subject's response byte for byte, apart from the subject block's id and kind. The explicit tests then pin the
 * cases parity alone cannot: what the findings are, nested subjects, same-kind collisions, the type-level caller
 * boundary, and an outgoing supertype link.
 */
class ValidateRefactoringTypeKindDispatchTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NOTE = "the dependent names this type in its source (an import, a qualified name, "
            + "a simple name or a supertype clause); the change does not compile until that reference is updated.";
    private static final String FIX = "update the dependent's reference to the type (import, qualified name or "
            + "supertype clause) in the same change.";
    private static final List<String> NESTED = List.of("freemarker.template-refs", "java.field-references",
            "java.type-reference.nested-types", "jsp", "mybatis.mapper.not-present-in-index", "reflection",
            "spring.default-bean-naming", "struts.action.not-present-in-index", "template.property-refs",
            "wiring.by-type-vs-by-name");

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    // ===== parity with the class row =====

    /** A graph whose subject {@code <kind>:p.S} has incoming links in every class-row domain. */
    private static GraphSnapshot twin(String kind, boolean withTypeReferences) {
        String s = kind + ":p.S";
        ValidateRefactoringFixtures.Builder b = ValidateRefactoringFixtures.builder()
                .add(s, kind, "S", "src/main/java/p/S.java")
                .add("java.method:p.S#m()", "java.method", "m", "src/main/java/p/S.java")
                .add("spring.bean:sBean", "spring.bean", "sBean", "spring/applicationContext.xml")
                .add("spring.bean:user", "spring.bean", "user", "spring/applicationContext.xml")
                .add("web.servlet:srv", "web.servlet", "srv", "WEB-INF/web.xml")
                .add("java.class:t.STest", "java.class", "STest", "src/test/java/t/STest.java")
                .add("java.method:q.C#m()", "java.method", "m", "src/main/java/q/C.java")
                .add("config.property:p.s", "config.property", "p.s", "config.properties")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.class:q.B", "java.class", "B", "src/main/java/q/B.java")
                .add("java.class:q.U", "java.class", "U", "src/main/java/q/U.java")
                .add("java.class:q.Sub", "java.class", "Sub", "src/main/java/q/Sub.java")
                .add(kind + ":p.Taken", kind, "Taken", "src/main/java/p/Taken.java")
                .link("spring.bean:sBean", s, "configured_as", Confidence.EXACT)
                .link("spring.bean:user", "spring.bean:sBean", "injects", Confidence.EXACT)
                .link("web.servlet:srv", s, "web.handled_by", Confidence.EXACT)
                .link("java.class:t.STest", s, "tests", Confidence.HEURISTIC)
                .link("java.method:q.C#m()", s, "calls", Confidence.INFERRED)
                .link(s, "java.method:p.S#m()", "declares", Confidence.EXACT)
                .link("config.property:p.s", s, "configures", Confidence.INFERRED)
                .link("java.class:q.Sub", s, "implements", Confidence.EXACT);
        if (withTypeReferences) {
            b.rawLink(typeReference("java.class:q.A", s, Confidence.EXACT, false))
                    .rawLink(typeReference("java.class:q.B", s, Confidence.INFERRED, false))
                    .rawLink(typeReference("java.class:q.U", s, Confidence.EXACT, true));
        }
        return b.build();
    }

    private record Change(String name, ChangeType type, String newName, String newPath) {}

    private static List<Change> changes() {
        return List.of(
                new Change("rename", ChangeType.RENAME, null, null),
                new Change("rename-free", ChangeType.RENAME, "Free", null),
                new Change("rename-collides", ChangeType.RENAME, "Taken", null),
                new Change("delete", ChangeType.DELETE, null, null),
                new Change("move-pkg", ChangeType.MOVE, null, "r.S"),
                new Change("move-same", ChangeType.MOVE, null, "p.S"),
                new Change("move-none", ChangeType.MOVE, null, null),
                new Change("signature", ChangeType.SIGNATURE_CHANGE, null, null));
    }

    /**
     * The response with the subject block's id and kind neutralised, so it can be compared across kinds. The
     * collision finding names the same-kind candidate ({@code <kind>:p.Taken}), so its id and kind are neutralised
     * too. It is moved to the end, because {@link Finding#ORDER} sorts by dependent id and the candidate's kind
     * prefix places it differently for each kind. The order of every other finding is still compared, and the
     * caller asserts that the actual list is in {@link Finding#ORDER}.
     */
    private static String comparable(ValidationResult r, String subjectId) throws Exception {
        ObjectNode tree = (ObjectNode) JSON.valueToTree(r);
        if (tree.get("subject") instanceof ObjectNode subject) {
            assertThat(subject.get("id").asText()).isEqualTo(subjectId);
            subject.put("id", "<subject>");
            subject.put("kind", "<kind>");
        }
        if (tree.get("findings") instanceof ArrayNode findings) {
            ArrayNode reordered = JSON.createArrayNode();
            List<ObjectNode> collisions = new ArrayList<>();
            findings.forEach(f -> {
                if (Domains.COLLISION.equals(f.path("domain").asText())) {
                    ObjectNode c = (ObjectNode) f;
                    String kind = subjectId.substring(0, subjectId.indexOf(':'));
                    assertThat(c.get("dependentId").asText()).isEqualTo(kind + ":p.Taken");
                    assertThat(c.get("dependentKind").asText()).isEqualTo(kind);
                    c.put("dependentId", "<candidate>");
                    c.put("dependentKind", "<kind>");
                    collisions.add(c);
                } else {
                    reordered.add(f);
                }
            });
            collisions.forEach(reordered::add);
            tree.set("findings", reordered);
        }
        return JSON.writeValueAsString(tree);
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record", "java.annotation"})
    void everyResponseEqualsTheClassSubjectsResponse(String kind) throws Exception {
        int ok = 0;
        for (boolean withTypeReferences : List.of(true, false)) {
            GraphSnapshot klass = twin(SeverityMatrix.KIND_CLASS, withTypeReferences);
            GraphSnapshot other = twin(kind, withTypeReferences);
            for (Change c : changes()) {
                for (boolean inferred : List.of(true, false)) {
                    String label = kind + "/" + c.name() + "/typeRefs=" + withTypeReferences + "/inferred=" + inferred;
                    ValidationResult expected = readModel.validate(klass, "java.class:p.S", c.type(), c.newName(),
                            null, c.newPath(), inferred);
                    ValidationResult actual = readModel.validate(other, kind + ":p.S", c.type(), c.newName(), null,
                            c.newPath(), inferred);
                    assertThat(comparable(actual, kind + ":p.S")).as(label)
                            .isEqualTo(comparable(expected, "java.class:p.S"));
                    assertThat(actual.findings()).as(label).isSortedAccordingTo(Finding.ORDER);
                    if (ValidationResult.STATUS_OK.equals(actual.status())) {
                        assertThat(actual.subject().kind()).as(label).isEqualTo(kind);
                        ok++;
                    }
                }
            }
        }
        // 2 indexes × 7 non-signature changes × 2 inferred settings answer ok; signature-change is refused.
        assertThat(ok).isEqualTo(28);
    }

    /** The parity oracle is not vacuous: the class responses it compares against carry every class-row domain. */
    @Test
    void theClassTwinExercisesEveryClassRowDomain() {
        ValidationResult r = readModel.validate(twin(SeverityMatrix.KIND_CLASS, true), "java.class:p.S",
                ChangeType.DELETE, null, null, null, true);
        assertThat(r.findings()).extracting(Finding::domain).containsExactlyInAnyOrder(
                Domains.JAVA_TYPE_REFERENCE, Domains.JAVA_TYPE_REFERENCE, Domains.JAVA_TYPE_REFERENCE,
                Domains.SPRING_BEAN_CONFIG, Domains.SPRING_INJECTION, Domains.WEB_SERVLET, Domains.CONFIG_REF,
                Domains.JAVA_CALLER, Domains.JUNIT_CALLER);
        assertThat(readModel.validate(twin(SeverityMatrix.KIND_CLASS, true), "java.class:p.S", ChangeType.RENAME,
                "Taken", null, null, true).findings()).extracting(Finding::domain).contains(Domains.COLLISION);
        assertThat(readModel.validate(twin(SeverityMatrix.KIND_CLASS, true), "java.class:p.S",
                ChangeType.SIGNATURE_CHANGE, null, null, null, true).status())
                .isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
    }

    /**
     * TQ-003 "the not-present-in-index advisory" for each new kind, explicitly. On an index whose links never carry
     * the sites facet the answer comes from extends/implements alone, and the response says so. On an index with
     * type-reference links it does not.
     */
    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record", "java.annotation"})
    void anIndexWithoutTypeReferencesCarriesTheNotPresentAdvisory(String kind) {
        ValidationResult with = readModel.validate(twin(kind, true), kind + ":p.S", ChangeType.RENAME, null, null,
                null, true);
        ValidationResult without = readModel.validate(twin(kind, false), kind + ":p.S", ChangeType.RENAME, null, null,
                null, true);
        assertThat(with.uncheckedDomains()).doesNotContain("java.type-reference.not-present-in-index")
                .contains("java.type-reference.nested-types");
        List<String> expected = new ArrayList<>(with.uncheckedDomains());
        expected.add("java.type-reference.not-present-in-index");
        expected.sort(null);
        assertThat(without.uncheckedDomains()).isEqualTo(expected);
    }

    // ===== explicit enum cases (US1) =====

    private static Finding typeRef(Severity severity, String confidence, String dependent, int line) {
        return new Finding(Domains.JAVA_TYPE_REFERENCE, severity, confidence, dependent, "java.class",
                "references_type", List.of(), new Finding.Evidence("src/main/java/" + dependent
                .substring(dependent.indexOf(':') + 1).replace('.', '/') + ".java", line, line), NOTE, FIX);
    }

    private static Link withSites(Link l, List<String> sites) {
        Map<String, Object> fields = new LinkedHashMap<>(l.fields());
        fields.put("sites", sites);
        return new Link(l.id(), l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), fields,
                l.producer(), l.generationId(), l.evidence());
    }

    private static GraphSnapshot modeGraph() {
        String mode = "java.enum:p.Mode";
        return ValidateRefactoringFixtures.builder()
                .add(mode, "java.enum", "Mode", "src/main/java/p/Mode.java")
                .add("java.method:p.Mode#parse(String)", "java.method", "parse", "src/main/java/p/Mode.java")
                .add("java.class:q.Holder", "java.class", "Holder", "src/main/java/q/Holder.java")
                .add("java.class:q.Reader", "java.class", "Reader", "src/main/java/q/Reader.java")
                .add("java.class:q.StaticUser", "java.class", "StaticUser", "src/main/java/q/StaticUser.java")
                .add("java.class:q.Wild", "java.class", "Wild", "src/main/java/q/Wild.java")
                .add("java.class:q.Unused", "java.class", "Unused", "src/main/java/q/Unused.java")
                .add("java.method:q.Parser#run()", "java.method", "run", "src/main/java/q/Parser.java")
                .add("java.enum:p.Other", "java.enum", "Other", "src/main/java/p/Other.java")
                .add("java.class:p.Klass", "java.class", "Klass", "src/main/java/p/Klass.java")
                .rawLink(typeReference("java.class:q.Holder", mode, Confidence.EXACT, false))
                .rawLink(withSites(typeReference("java.class:q.Reader", mode, Confidence.EXACT, false),
                        List.of("static-member")))
                .rawLink(withSites(typeReference("java.class:q.StaticUser", mode, Confidence.EXACT, false),
                        List.of("import-used", "static-member")))
                .rawLink(typeReference("java.class:q.Wild", mode, Confidence.INFERRED, false))
                .rawLink(typeReference("java.class:q.Unused", mode, Confidence.EXACT, true))
                .link(mode, "java.method:p.Mode#parse(String)", "declares", Confidence.EXACT)
                // A call to the enum's method, not to the type id: the class row does not walk declared methods.
                .link("java.method:q.Parser#run()", "java.method:p.Mode#parse(String)", "calls", Confidence.EXACT)
                .build();
    }

    @Test
    void anEnumRenameListsEveryTypeThatNamesIt() {
        ValidationResult r = readModel.validate(modeGraph(), "java.enum:p.Mode", ChangeType.RENAME, null, null, null,
                true);
        assertThat(r.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(r.findings()).containsExactly(
                typeRef(Severity.BREAKING, "EXACT", "java.class:q.Holder", 7),
                typeRef(Severity.BREAKING, "EXACT", "java.class:q.Reader", 7),
                typeRef(Severity.BREAKING, "EXACT", "java.class:q.StaticUser", 7),
                typeRef(Severity.REVIEW, "INFERRED", "java.class:q.Wild", 7));
        assertThat(r.overall()).isEqualTo(Severity.BREAKING);
        assertThat(r.uncheckedDomains()).isEqualTo(NESTED);
        assertThat(r.subject().kind()).isEqualTo("java.enum");

        // includeInferred=false drops the on-demand-import dependent only.
        assertThat(readModel.validate(modeGraph(), "java.enum:p.Mode", ChangeType.DELETE, null, null, null, false)
                .findings()).extracting(Finding::dependentId)
                .containsExactly("java.class:q.Holder", "java.class:q.Reader", "java.class:q.StaticUser");
    }

    /** Research R2 / spec gate r1: a call to an enum method is not a finding of the enum (type-level only). */
    @Test
    void aCallToAnEnumMethodIsNotAFindingOfTheEnum() {
        ValidationResult r = readModel.validate(modeGraph(), "java.enum:p.Mode", ChangeType.DELETE, null, null, null,
                true);
        assertThat(r.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(r.findings()).isNotEmpty();
        assertThat(r.findings()).extracting(Finding::domain).doesNotContain(Domains.JAVA_CALLER);
        assertThat(r.findings()).extracting(Finding::dependentId).doesNotContain("java.method:q.Parser#run()");
    }

    /** FR-004: the probe matches the subject's own kind only, exactly as a class's probe does. */
    @Test
    void aRenameCollidesOnlyWithAnIdOfTheSameKind() {
        ValidationResult onto = readModel.validate(modeGraph(), "java.enum:p.Mode", ChangeType.RENAME, "Other", null,
                null, true);
        List<Finding> collisions = onto.findings().stream()
                .filter(f -> Domains.COLLISION.equals(f.domain())).toList();
        assertThat(collisions).hasSize(1);
        Finding collision = collisions.get(0);
        assertThat(collision.severity()).isEqualTo(Severity.BREAKING);
        assertThat(collision.dependentId()).isEqualTo("java.enum:p.Other");
        assertThat(collision.note()).endsWith("subtype=nameCollision");

        // java.class:p.Klass exists, java.enum:p.Klass does not: no collision (the cross-kind gap, spec Assumptions).
        assertThat(readModel.validate(modeGraph(), "java.enum:p.Mode", ChangeType.RENAME, "Klass", null, null, true)
                .findings()).extracting(Finding::domain).doesNotContain(Domains.COLLISION);
    }

    @Test
    void anEnumNobodyNamesIsSafeWithTheClassAdvisories() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.enum:p.Lonely", "java.enum", "Lonely", "src/main/java/p/Lonely.java")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.class:p.T", "java.class", "T", "src/main/java/p/T.java")
                .rawLink(typeReference("java.class:q.A", "java.class:p.T", Confidence.EXACT, false))
                .build();
        ValidationResult r = readModel.validate(g, "java.enum:p.Lonely", ChangeType.RENAME, null, null, null, true);
        assertThat(r.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(r.findings()).isEmpty();
        assertThat(r.overall()).isEqualTo(Severity.SAFE);
        assertThat(r.uncheckedDomains()).isEqualTo(NESTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record", "java.annotation"})
    void aSignatureChangeOnATypeIsAnUnsupportedChange(String kind) {
        GraphSnapshot g = ValidateRefactoringFixtures.builder().add(kind + ":p.X", kind, "X", "X.java").build();
        ValidationResult r = readModel.validate(g, kind + ":p.X", ChangeType.SIGNATURE_CHANGE, null, "x()", null,
                true);
        assertThat(r.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
        assertThat(r.findings()).isEmpty();
    }

    /** Edge case "Nested enums" and its record twin: the finding is the nested subject's, never the outer type's. */
    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record"})
    void aNestedSubjectOwnsItsDependents(String kind) {
        String nested = kind + ":p.Order.Status";
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:p.Order", "java.class", "Order", "src/main/java/p/Order.java")
                .add(nested, kind, "Status", "src/main/java/p/Order.java")
                .add("java.class:q.Consumer", "java.class", "Consumer", "src/main/java/q/Consumer.java")
                .rawLink(typeReference("java.class:q.Consumer", nested, Confidence.EXACT, false))
                .build();
        ValidationResult inner = readModel.validate(g, nested, ChangeType.RENAME, null, null, null, true);
        assertThat(inner.findings()).containsExactly(typeRef(Severity.BREAKING, "EXACT", "java.class:q.Consumer", 7));
        ValidationResult outer = readModel.validate(g, "java.class:p.Order", ChangeType.RENAME, null, null, null,
                true);
        assertThat(outer.findings()).isEmpty();
        assertThat(outer.uncheckedDomains()).isEqualTo(NESTED);
    }

    // ===== explicit record and annotation cases (US2) =====

    /** A record's own {@code implements} link is outgoing: the interface it implements is not its dependent. */
    @Test
    void aRecordsOwnSupertypeIsNotItsDependent() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.record:p.Point", "java.record", "Point", "src/main/java/p/Point.java")
                .add("java.interface:p.Shape", "java.interface", "Shape", "src/main/java/p/Shape.java")
                .add("java.class:q.Geo", "java.class", "Geo", "src/main/java/q/Geo.java")
                .link("java.record:p.Point", "java.interface:p.Shape", "implements", Confidence.EXACT)
                .rawLink(withSites(typeReference("java.class:q.Geo", "java.record:p.Point", Confidence.EXACT, false),
                        List.of("parameter")))
                .build();
        ValidationResult r = readModel.validate(g, "java.record:p.Point", ChangeType.RENAME, null, null, null, true);
        assertThat(r.findings()).containsExactly(typeRef(Severity.BREAKING, "EXACT", "java.class:q.Geo", 7));
    }

    @Test
    void anAnnotationTypeListsEachAnnotatedType() {
        String audited = "java.annotation:p.Audited";
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add(audited, "java.annotation", "Audited", "src/main/java/p/Audited.java")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.class:q.B", "java.class", "B", "src/main/java/q/B.java")
                .add("java.class:q.C", "java.class", "C", "src/main/java/q/C.java")
                .add("java.class:q.Unused", "java.class", "Unused", "src/main/java/q/Unused.java")
                .rawLink(withSites(typeReference("java.class:q.A", audited, Confidence.EXACT, false),
                        List.of("annotation")))
                .rawLink(withSites(typeReference("java.class:q.B", audited, Confidence.EXACT, false),
                        List.of("annotation", "import-used")))
                // q.C uses it on a method: since 492 the link's source is the declaring type, with the member listed.
                .rawLink(withSites(typeReference("java.class:q.C", audited, Confidence.INFERRED, false),
                        List.of("annotation")))
                .rawLink(typeReference("java.class:q.Unused", audited, Confidence.EXACT, true))
                .build();
        ValidationResult r = readModel.validate(g, audited, ChangeType.DELETE, null, null, null, true);
        assertThat(r.findings()).containsExactly(
                typeRef(Severity.BREAKING, "EXACT", "java.class:q.A", 7),
                typeRef(Severity.BREAKING, "EXACT", "java.class:q.B", 7),
                typeRef(Severity.REVIEW, "INFERRED", "java.class:q.C", 7));
        assertThat(r.overall()).isEqualTo(Severity.BREAKING);
    }

    /** Same-kind collision for a record and an annotation type (FR-004). */
    @ParameterizedTest
    @ValueSource(strings = {"java.record", "java.annotation"})
    void recordAndAnnotationRenamesProbeTheirOwnKind(String kind) {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add(kind + ":p.X", kind, "X", "src/main/java/p/X.java")
                .add(kind + ":p.Y", kind, "Y", "src/main/java/p/Y.java")
                .build();
        List<Finding> findings = readModel.validate(g, kind + ":p.X", ChangeType.RENAME, "Y", null, null, true)
                .findings();
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).domain()).isEqualTo(Domains.COLLISION);
        assertThat(findings.get(0).dependentId()).isEqualTo(kind + ":p.Y");
    }
}
