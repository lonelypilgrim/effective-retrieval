package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 493 (T009, TQ-004, FR-006): outside {@code java.type-reference} nothing changes. The golden was recorded
 * from the read model before the domain existed (branch {@code 757bb02c9}, system property
 * {@code validate493.recordGolden=true}); every case below is re-run on the current read model and projected back
 * onto the old surface: the new domain's findings, its two advisory tokens and its {@code byDomain} key removed, its
 * findings' severities subtracted from {@code bySeverity}. {@code overall} and {@code delivery} are compared only
 * where the new domain added nothing, and the cases where it did are listed, so the skip cannot hide a regression.
 */
class ValidateRefactoringTypeReferenceIdentityTest {

    private static final Path GOLDEN = Path.of("src/test/resources/golden493/validate-identity.golden");
    private static final Set<String> NEW_TOKENS = Set.of("java.type-reference.nested-types",
            "java.type-reference.not-present-in-index");
    private static final String TARGET = "java.class:p.Target";
    private static final String HUB = "java.class:p.Hub";
    private static final String API = "java.interface:p.Api";
    private static final String METHOD = "java.method:p.Target#m()";

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private record Case(String name, String subject, ChangeType change, String newName, String newPath,
                        boolean includeInferred) {}

    private static List<Case> cases() {
        List<Case> cases = new ArrayList<>();
        for (boolean inferred : List.of(true, false)) {
            String s = inferred ? "" : "/no-inferred";
            cases.add(new Case("target-rename" + s, TARGET, ChangeType.RENAME, "Renamed", null, inferred));
            cases.add(new Case("target-delete" + s, TARGET, ChangeType.DELETE, null, null, inferred));
            cases.add(new Case("target-move-pkg" + s, TARGET, ChangeType.MOVE, null, "r.Target", inferred));
            cases.add(new Case("target-move-same" + s, TARGET, ChangeType.MOVE, null, "p.Target", inferred));
            cases.add(new Case("target-move-none" + s, TARGET, ChangeType.MOVE, null, null, inferred));
            cases.add(new Case("hub-rename" + s, HUB, ChangeType.RENAME, null, null, inferred));
            cases.add(new Case("api-delete" + s, API, ChangeType.DELETE, null, null, inferred));
            cases.add(new Case("method-rename" + s, METHOD, ChangeType.RENAME, null, null, inferred));
            cases.add(new Case("bean-delete" + s, "spring.bean:targetBean", ChangeType.DELETE, null, null, inferred));
            cases.add(new Case("entity-rename" + s, "jpa.entity:p.E", ChangeType.RENAME, null, null, inferred));
            cases.add(new Case("table-delete" + s, "db.table:T", ChangeType.DELETE, null, null, inferred));
        }
        return cases;
    }

    /** Cases where the new domain adds at least one finding (so overall and delivery may differ). */
    private static final Set<String> ADDS_FINDINGS = Set.of("target-rename", "target-delete", "target-move-pkg",
            "target-move-none", "hub-rename", "api-delete", "target-rename/no-inferred", "target-delete/no-inferred",
            "target-move-pkg/no-inferred", "target-move-none/no-inferred", "hub-rename/no-inferred",
            "api-delete/no-inferred");

    static GraphSnapshot mixed() {
        ValidateRefactoringFixtures.Builder b = ValidateRefactoringFixtures.builder()
                .add(TARGET, "java.class", "Target", "src/main/java/p/Target.java")
                .add(HUB, "java.class", "Hub", "src/main/java/p/Hub.java")
                .add(API, "java.interface", "Api", "src/main/java/p/Api.java")
                .add(METHOD, "java.method", "m", "src/main/java/p/Target.java")
                .add("spring.bean:targetBean", "spring.bean", "targetBean", "spring/applicationContext.xml")
                .add("spring.bean:user", "spring.bean", "user", "spring/applicationContext.xml")
                .add("web.servlet:s", "web.servlet", "s", "WEB-INF/web.xml")
                .add("java.class:t.TargetTest", "java.class", "TargetTest", "src/test/java/t/TargetTest.java")
                .add("java.method:q.C#m()", "java.method", "m", "src/main/java/q/C.java")
                .add("config.property:p.target", "config.property", "p.target", "config.properties")
                .add("jpa.entity:p.E", "jpa.entity", "E", "src/main/java/p/E.java")
                .add("db.table:T", "db.table", "T", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "liquibase/schema.xml")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.class:q.B", "java.class", "B", "src/main/java/q/B.java")
                .add("java.class:q.U", "java.class", "U", "src/main/java/q/U.java")
                .add("java.class:q.Sub", "java.class", "Sub", "src/main/java/q/Sub.java")
                .add("java.class:q.Impl", "java.class", "Impl", "src/main/java/q/Impl.java")
                .link("spring.bean:targetBean", TARGET, "configured_as", Confidence.EXACT)
                .link("spring.bean:user", "spring.bean:targetBean", "injects", Confidence.EXACT)
                .link("web.servlet:s", TARGET, "web.handled_by", Confidence.EXACT)
                .link("java.class:t.TargetTest", TARGET, "tests", Confidence.HEURISTIC)
                .link("java.method:q.C#m()", TARGET, "calls", Confidence.INFERRED)
                .link("java.method:q.C#m()", METHOD, "calls", Confidence.INFERRED)
                .link(TARGET, METHOD, "declares", Confidence.EXACT)
                .link("config.property:p.target", TARGET, "configures", Confidence.INFERRED)
                .link("jpa.entity:p.E", "db.table:T", "maps_to", Confidence.EXACT)
                .link("liquibase.changeset:c1", "db.table:T", "changeset.creates_table", Confidence.EXACT)
                .rawLink(typeReference("java.class:q.A", TARGET, Confidence.EXACT, false))
                .rawLink(typeReference("java.class:q.B", TARGET, Confidence.INFERRED, false))
                .rawLink(typeReference("java.class:q.U", TARGET, Confidence.EXACT, true))
                .link("java.class:q.Sub", TARGET, "extends", Confidence.EXACT)
                .link("java.class:q.Impl", API, "implements", Confidence.EXACT)
                .rawLink(typeReference("java.class:q.A", HUB, Confidence.EXACT, false));
        // java.caller overflows on the hub (52 > 50) so the follow-up handle is part of the frozen surface.
        for (int i = 0; i < 52; i++) {
            String caller = String.format("java.method:h.C%02d#m()", i);
            b.add(caller, "java.method", "m", "src/main/java/h/C" + i + ".java");
            b.link(caller, HUB, "calls", Confidence.INFERRED);
        }
        return b.build();
    }

    static Link typeReference(String source, String target, Confidence confidence, boolean importOnly) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sites", importOnly ? List.of("import-unused") : List.of("field"));
        fields.put("count", 1);
        fields.put("importOnly", importOnly);
        fields.put("defaultWalk", importOnly ? "exclude" : "leaf");
        fields.put("members", List.of());
        Evidence evidence = new Evidence("test", "src/main/java/" + source.substring(source.indexOf(':') + 1)
                .replace('.', '/') + ".java", 7, 7, "Target t;", "fixture", confidence);
        return new Link("references_type:" + source + "->" + target, source, target, "references_type", confidence,
                "fixture-link", fields, "test", ValidateRefactoringFixtures.GEN, List.of(evidence));
    }

    @Test
    void everythingOutsideTheNewDomainEqualsTheRecordedSurface() throws IOException {
        GraphSnapshot snapshot = mixed();
        Map<String, Map<String, String>> current = new LinkedHashMap<>();
        Set<String> added = new java.util.TreeSet<>();
        for (Case c : cases()) {
            ValidationResult result = readModel.validate(snapshot, c.subject(), c.change(), c.newName(), null,
                    c.newPath(), c.includeInferred());
            boolean adds = result.findings().stream().anyMatch(f -> Domains.JAVA_TYPE_REFERENCE.equals(f.domain()));
            if (adds) {
                added.add(c.name());
            }
            current.put(c.name(), oldSurface(result, adds));
        }
        if (Boolean.getBoolean("validate493.recordGolden")) {
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, write(current), StandardCharsets.UTF_8);
        }
        Map<String, Map<String, String>> golden = read(Files.readString(GOLDEN, StandardCharsets.UTF_8));

        assertThat(added).isEqualTo(new java.util.TreeSet<>(ADDS_FINDINGS));
        assertThat(golden.keySet()).containsExactlyElementsOf(current.keySet());
        for (Map.Entry<String, Map<String, String>> e : current.entrySet()) {
            Map<String, String> expected = new LinkedHashMap<>(golden.get(e.getKey()));
            if (added.contains(e.getKey())) {
                expected.remove("overall");
                expected.remove("delivery");
            }
            assertThat(e.getValue()).as(e.getKey()).isEqualTo(expected);
        }
    }

    /** The result as the pre-493 surface would show it: the new domain's contributions taken out. */
    private static Map<String, String> oldSurface(ValidationResult r, boolean adds) {
        List<Finding> old = r.findings().stream()
                .filter(f -> !Domains.JAVA_TYPE_REFERENCE.equals(f.domain())).toList();
        Map<String, Integer> bySeverity = new TreeMap<>(r.bySeverity());
        r.findings().stream().filter(f -> Domains.JAVA_TYPE_REFERENCE.equals(f.domain()))
                .forEach(f -> bySeverity.computeIfPresent(f.severity().name(), (k, v) -> v == 1 ? null : v - 1));
        Map<String, Integer> byDomain = new TreeMap<>(r.byDomain());
        byDomain.remove(Domains.JAVA_TYPE_REFERENCE);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("status", r.status());
        out.put("subject", String.valueOf(r.subject()));
        out.put("changeType", r.changeType());
        if (!adds) {
            out.put("overall", String.valueOf(r.overall()));
        }
        for (int i = 0; i < old.size(); i++) {
            out.put("finding." + i, String.valueOf(old.get(i)));
        }
        out.put("findingsTruncated", String.valueOf(r.findingsTruncated()));
        out.put("omittedCount", String.valueOf(r.omittedCount()));
        out.put("followupHandle", String.valueOf(r.followupHandle()));
        out.put("byDomain", byDomain.toString());
        out.put("bySeverity", bySeverity.toString());
        out.put("uncheckedDomains", r.uncheckedDomains().stream().filter(d -> !NEW_TOKENS.contains(d)).toList()
                .toString());
        out.put("missingEvidence", r.missingEvidence().toString());
        out.put("note", String.valueOf(r.note()));
        if (!adds) {
            out.put("delivery", delivery(r.delivery()));
        }
        return out;
    }

    private static String delivery(ValidationResult.Delivery d) {
        if (d == null) {
            return "null";
        }
        return d.reason() + "|" + d.materializedFindings() + "|" + d.returnedFindings() + "|" + d.byteOmittedCount()
                + "|" + d.capOmittedCount() + "|" + d.knownOverall() + "|" + new TreeMap<>(d.knownByDomain()) + "|"
                + new TreeMap<>(d.knownBySeverity()) + "|" + d.missingEvidenceCount() + "|" + d.omittedFields();
    }

    private static String write(Map<String, Map<String, String>> cases) {
        StringBuilder sb = new StringBuilder();
        cases.forEach((name, fields) -> {
            sb.append("== ").append(name).append('\n');
            fields.forEach((k, v) -> sb.append(k).append('=').append(v.replace("\n", "\\n")).append('\n'));
        });
        return sb.toString();
    }

    private static Map<String, Map<String, String>> read(String text) {
        Map<String, Map<String, String>> cases = new LinkedHashMap<>();
        Map<String, String> fields = null;
        for (String line : text.split("\n")) {
            if (line.startsWith("== ")) {
                fields = new LinkedHashMap<>();
                cases.put(line.substring(3), fields);
            } else if (!line.isEmpty() && fields != null) {
                int eq = line.indexOf('=');
                fields.put(line.substring(0, eq), line.substring(eq + 1).replace("\\n", "\n"));
            }
        }
        return cases;
    }
}
