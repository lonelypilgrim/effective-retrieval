package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 470 (T030–T031): which Java artifacts carry {@code bodyStringLiterals}, what they leave
 * untouched, and the field-value cap of 16,384 with its {@code valueTruncated} flag.
 */
class JavaBodyLiteralArtifactTest {

    private static final String BODY = JavaArtifactFields.BODY_STRING_LITERALS;
    private static final String BODY_TRUNCATED = JavaArtifactFields.BODY_STRING_LITERALS_TRUNCATED;

    // ---------------------------------------------------------------- members and types (T030)

    @Test
    void aMethodCarriesItsGateFailingLiteralsAfterEveryPreExistingKey(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Dao {
                    String find(String id) {
                        return query("select c from Obs c where c.patient.patientId = :id", "ORDER_STATUS_ID");
                    }
                    String query(String q, String k) { return q; }
                }
                """);
        Artifact method = methodNamed(project, "Dao", "find");

        assertThat(method.fields().get(BODY)).isEqualTo(List.of("select c from Obs c where c.patient.patientId = :id"));
        assertThat(method.fields()).doesNotContainKey(BODY_TRUNCATED);
        // The 287 field still holds the gate-passing literal, and the new field does not repeat it.
        assertThat(method.fields()).containsKey(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS);
        List<String> keys = new ArrayList<>(method.fields().keySet());
        assertThat(keys.getLast()).isEqualTo(BODY);
        assertThat(keys.indexOf(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS)).isLessThan(keys.indexOf(BODY));
    }

    @Test
    void aMemberWithNoKeptLiteralHasNoKeyAndKeepsItsPreFeatureFieldMap(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                abstract class Shape {
                    abstract double area();
                    double twice() { return area() * 2; }
                    String sep() { return ", "; }
                }
                """);
        for (String id : List.of("java.method:com.example.Shape#area()", "java.method:com.example.Shape#twice()",
                "java.method:com.example.Shape#sep()", "java.class:com.example.Shape")) {
            Artifact artifact = byId(project, id);
            assertThat(artifact.fields()).as(id).doesNotContainKeys(BODY, BODY_TRUNCATED);
        }
    }

    @Test
    void constructorsAndCompactConstructorsCarryTheirLiterals(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Client {
                    final String header;
                    Client() { this.header = "Content-Disposition"; }
                }
                record Range(int lo, int hi) {
                    Range {
                        if (lo > hi) throw new IllegalArgumentException("lo-must-not-exceed-hi");
                    }
                }
                """);
        assertThat(byId(project, "java.constructor:com.example.Client#<init>()").fields().get(BODY))
                .isEqualTo(List.of("Content-Disposition"));
        Artifact compact = artifacts(project).stream()
                .filter(a -> a.kind().equals("java.constructor") && a.id().startsWith("java.constructor:com.example.Range#"))
                .findFirst().orElseThrow();
        assertThat(compact.fields().get(BODY)).isEqualTo(List.of("lo-must-not-exceed-hi"));
    }

    @Test
    void initializerBlocksGoToTheEnclosingClassEnumAndRecord(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Registry {
                    static final java.util.Map<String, String> M = new java.util.HashMap<>();
                    static { M.put("tns:col-ArrayList", "x-ray"); }
                    { M.put("instance-block", "y"); }
                }
                enum Mode {
                    A;
                    static { System.setProperty("mode.loaded", "on"); }
                }
                record Pt(int x) {
                    static { System.setProperty("record-init", "yes"); }
                }
                """);
        assertThat(byId(project, "java.class:com.example.Registry").fields().get(BODY))
                .isEqualTo(List.of("tns:col-ArrayList", "x-ray", "instance-block", "y"));
        assertThat(byId(project, "java.enum:com.example.Mode").fields().get(BODY))
                .isEqualTo(List.of("mode.loaded", "on"));
        assertThat(byId(project, "java.record:com.example.Pt").fields().get(BODY))
                .isEqualTo(List.of("record-init", "yes"));
    }

    @Test
    void theTruncationFlagAppearsOnlyWhenTheTotalCapBites(@TempDir Path project) throws IOException {
        StringBuilder calls = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            calls.append("use(\"").append(String.valueOf((char) ('a' + i)).repeat(1000)).append("\");\n");
        }
        write(project, """
                package com.example;
                class Big {
                    void many() {
                        %s
                    }
                    void use(String s) {}
                }
                """.formatted(calls));
        Artifact method = byId(project, "java.method:com.example.Big#many()");
        assertThat(method.fields()).containsEntry(BODY_TRUNCATED, true);
        assertThat((List<?>) method.fields().get(BODY)).hasSize(4);
    }

    @Test
    void aRedactedLocalNeverReachesTheArtifactOrItsSearchableText(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Conn {
                    void open(java.util.Properties p) {
                        String dbPassword = "hunter2-literal";
                        p.setProperty("db.password", "s3cret-literal");
                        p.setProperty("db.url", "jdbc-url-literal");
                    }
                }
                """);
        Artifact method = methodNamed(project, "Conn", "open");
        // "db.password" passes the 287 gate (a dotted key of 8+ characters), so it is in
        // distinctiveStringLiterals and not repeated here; "db.url" is too short for that gate.
        assertThat(method.fields().get(BODY)).isEqualTo(List.of("db.url", "jdbc-url-literal"));
        String text = io.effective.retrieval.core.api.model.SearchableText.indexed(method);
        assertThat(text).doesNotContain("hunter2-literal").doesNotContain("s3cret-literal").contains("jdbc-url-literal");
    }

    @Test
    void theRedactPatternsComeFromTheJavaParseProfileSetting(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Pins {
                    void m() {
                        String cardPin = "pin-literal";
                        String password = "visible-under-custom-patterns";
                    }
                }
                """);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("redactKeyPatterns", List.of("pin"))), List.of(),
                Map.of("java", List.of("src/main/java")), "gen");
        Artifact method = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile).artifacts().stream()
                .filter(a -> a.id().equals("java.method:com.example.Pins#m()")).findFirst().orElseThrow();
        assertThat(method.fields().get(BODY)).isEqualTo(List.of("visible-under-custom-patterns"));
    }

    // ---------------------------------------------------------------- field value cap (T031)

    @Test
    void aFieldValueBetweenTheOldAndNewCapIsKeptWholeWithNoFlag(@TempDir Path project) throws IOException {
        String literal = "x".repeat(2001);
        write(project, fieldSource(literal));
        Artifact field = byId(project, "java.field:com.example.LongVal#DATA");
        assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE, "\"" + literal + "\"");
        assertThat(field.fields()).doesNotContainKey(JavaArtifactFields.VALUE_TRUNCATED);
    }

    @Test
    void aFieldValueExactlyAtTheCapIsWholeAndOneMoreIsCutAndFlagged(@TempDir Path project) throws IOException {
        int cap = JavaBodyLiteralCollector.FIELD_VALUE_CAP;
        write(project, fieldSource("y".repeat(cap - 2)));     // with its two quotes: exactly the cap
        Artifact atCap = byId(project, "java.field:com.example.LongVal#DATA");
        assertThat((String) atCap.fields().get(JavaArtifactFields.VALUE)).hasSize(cap).endsWith("\"");
        assertThat(atCap.fields()).doesNotContainKey(JavaArtifactFields.VALUE_TRUNCATED);

        write(project, fieldSource("y".repeat(cap - 1)));     // one character over
        Artifact over = byId(project, "java.field:com.example.LongVal#DATA");
        assertThat((String) over.fields().get(JavaArtifactFields.VALUE)).hasSize(cap).doesNotEndWith("\"");
        assertThat(over.fields()).containsEntry(JavaArtifactFields.VALUE_TRUNCATED, true);
    }

    @Test
    void theRosterTokenPastCharacterTwoThousandIsNowInTheValue(@TempDir Path project) throws IOException {
        String head = "AAAA ".repeat(600);                 // 3,000 characters
        write(project, fieldSource(head + "END_SEGMENT_STRING"));
        assertThat((String) byId(project, "java.field:com.example.LongVal#DATA").fields().get(JavaArtifactFields.VALUE))
                .contains("END_SEGMENT_STRING");
    }

    @Test
    void aRedactedLongFieldStaysRedactedWithNoTruncationFlag(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class LongVal {
                    private static final String DB_PASSWORD = "%s";
                }
                """.formatted("z".repeat(20_000)));
        Artifact field = byId(project, "java.field:com.example.LongVal#DB_PASSWORD");
        assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE, SecretValueRedactor.REDACTED);
        assertThat(field.fields()).doesNotContainKey(JavaArtifactFields.VALUE_TRUNCATED);
    }

    // ---------------------------------------------------------------- helpers

    private static String fieldSource(String literal) {
        return """
                package com.example;
                class LongVal {
                    private static final String DATA = "%s";
                }
                """.formatted(literal);
    }

    private static Artifact methodNamed(Path project, String type, String name) {
        return artifacts(project).stream()
                .filter(a -> a.kind().equals("java.method") && a.id().startsWith("java.method:com.example." + type + "#" + name + "("))
                .findFirst().orElseThrow();
    }

    private static Artifact byId(Path project, String id) {
        return artifacts(project).stream().filter(a -> a.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no artifact " + id + " in " + artifacts(project).stream().map(Artifact::id).toList()));
    }

    private static List<Artifact> artifacts(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "gen");
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile).artifacts();
    }

    private static void write(Path project, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/Fixture.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
