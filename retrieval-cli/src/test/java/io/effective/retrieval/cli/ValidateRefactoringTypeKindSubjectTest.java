package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 500 (T004, TQ-001 red-first, US1/US2) end to end. Real sources are indexed by the java-source plugin,
 * then {@code validate_refactoring} runs on an enum, a record, an annotation type and a nested enum, through both the
 * CLI and MCP. Before 500 every one of these subjects was refused with {@code validation.unsupported_subject_kind}.
 *
 * <ul>
 *   <li>{@code p.Mode}: an enum with a constant-specific body. {@code q.Holder} has a {@code Mode} field;
 *       {@code q.Reader} reads {@code Mode.FAST} (a {@code static-member} site); {@code q.Switcher} takes a
 *       {@code Mode} parameter and switches on it with an unqualified {@code case FAST:}; {@code q.StaticUser} uses
 *       {@code import static p.Mode.FAST;}; {@code q.Unused} only imports it, so it is never a finding;</li>
 *   <li>{@code p.Point}: a record named as a parameter by {@code q.Geo};</li>
 *   <li>{@code p.Audited}: an annotation type used on {@code q.A}, {@code q.B} and a method of {@code q.C};</li>
 *   <li>{@code p.Order.Status}: a nested enum named fully qualified by {@code q.Consumer}. That is a finding of the
 *       nested subject, never of {@code p.Order}.</li>
 * </ul>
 */
class ValidateRefactoringTypeKindSubjectTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DOMAIN = "java.type-reference";

    private static Row exact(String dependent, int line) {
        return new Row(DOMAIN, "BREAKING", "EXACT", "java.class:" + dependent, "references_type",
                "src/main/java/" + dependent.replace('.', '/') + ".java", line);
    }

    @Test
    void anEnumRenameListsEveryTypeThatNamesIt(@TempDir Path project) throws Exception {
        fixture(project);
        withService(project, (cli, tool) -> {
            for (String change : List.of("rename", "delete", "move")) {
                List<String> args = new ArrayList<>(List.of("validate-refactoring", "java.enum:p.Mode",
                        "--change-type", change, "--format", "json"));
                Map<String, Object> mcp = new LinkedHashMap<>(Map.of("artifactId", "java.enum:p.Mode",
                        "changeType", change));
                if (change.equals("move")) {
                    args.addAll(List.of("--new-path", "r/Mode.java"));
                    mcp.put("newPath", "r/Mode.java");
                }
                JsonNode payload = cli(cli, args.toArray(String[]::new));
                assertThat(payload.path("status").asText()).as(change).isEqualTo("ok");
                // StaticUser's evidence is line 3, its `import static p.Mode.FAST;`: a static import names the
                // type and breaks on a rename, unlike Unused's plain unused import (never a finding).
                assertThat(rows(payload, DOMAIN)).as(change).containsExactly(
                        exact("q.Holder", 6), exact("q.Reader", 7), exact("q.StaticUser", 3),
                        exact("q.Switcher", 6));
                // The whole list, not only the type-reference rows: the real extractor gives the enum no other
                // finding (no java.caller from the constant-specific body or the switch).
                assertThat(otherDomains(payload)).as(change).isEmpty();
                assertThat(payload.path("findings").size()).as(change).isEqualTo(4);
                assertThat(payload.path("overall").asText()).as(change).isEqualTo("BREAKING");
                assertThat(payload.path("subject").path("kind").asText()).as(change).isEqualTo("java.enum");
                assertParity(tool, mcp, payload, change);
            }
            return null;
        });
    }

    @Test
    void aRecordAndAnAnnotationTypeGetTheClassVerdict(@TempDir Path project) throws Exception {
        fixture(project);
        withService(project, (cli, tool) -> {
            JsonNode point = cli(cli, "validate-refactoring", "java.record:p.Point", "--change-type", "rename",
                    "--format", "json");
            assertThat(point.path("status").asText()).isEqualTo("ok");
            assertThat(rows(point, DOMAIN)).containsExactly(exact("q.Geo", 6));
            assertParity(tool, Map.of("artifactId", "java.record:p.Point", "changeType", "rename"), point, "record");

            JsonNode audited = cli(cli, "validate-refactoring", "java.annotation:p.Audited", "--change-type",
                    "delete", "--format", "json");
            assertThat(audited.path("status").asText()).isEqualTo("ok");
            assertThat(rows(audited, DOMAIN)).containsExactly(exact("q.A", 5), exact("q.B", 5), exact("q.C", 6));
            assertParity(tool, Map.of("artifactId", "java.annotation:p.Audited", "changeType", "delete"), audited,
                    "annotation");
            return null;
        });
    }

    @Test
    void aNestedEnumOwnsItsDependents(@TempDir Path project) throws Exception {
        fixture(project);
        withService(project, (cli, tool) -> {
            JsonNode status = cli(cli, "validate-refactoring", "java.enum:p.Order.Status", "--change-type", "rename",
                    "--format", "json");
            assertThat(status.path("status").asText()).isEqualTo("ok");
            assertThat(rows(status, DOMAIN)).containsExactly(exact("q.Consumer", 6));

            JsonNode order = cli(cli, "validate-refactoring", "java.class:p.Order", "--change-type", "rename",
                    "--format", "json");
            assertThat(rows(order, DOMAIN)).isEmpty();
            assertThat(strings(order.path("uncheckedDomains"))).isEqualTo(List.of("freemarker.template-refs",
                    "java.field-references", "java.type-reference.nested-types", "jsp",
                    "mybatis.mapper.not-present-in-index", "reflection", "spring.default-bean-naming",
                    "struts.action.not-present-in-index", "template.property-refs", "wiring.by-type-vs-by-name"));
            return null;
        });
    }

    private static void fixture(Path project) throws Exception {
        write(project, "src/main/java/p/Mode.java", """
                package p;

                public enum Mode {
                    FAST {
                        @Override
                        int weight() {
                            return 1;
                        }
                    },
                    SLOW;

                    int weight() {
                        return 0;
                    }
                }
                """);
        write(project, "src/main/java/q/Holder.java", """
                package q;

                import p.Mode;

                public class Holder {
                    Mode mode;
                }
                """);
        write(project, "src/main/java/q/Reader.java", """
                package q;

                import p.Mode;

                public class Reader {
                    Object read() {
                        return Mode.FAST;
                    }
                }
                """);
        write(project, "src/main/java/q/Switcher.java", """
                package q;

                import p.Mode;

                public class Switcher {
                    int score(Mode m) {
                        switch (m) {
                            case FAST:
                                return 1;
                            default:
                                return 0;
                        }
                    }
                }
                """);
        write(project, "src/main/java/q/StaticUser.java", """
                package q;

                import static p.Mode.FAST;

                public class StaticUser {
                    Object fast() {
                        return FAST;
                    }
                }
                """);
        write(project, "src/main/java/q/Unused.java", """
                package q;

                import p.Mode;

                public class Unused {
                }
                """);
        write(project, "src/main/java/p/Point.java", """
                package p;

                public record Point(int x, int y) {
                }
                """);
        write(project, "src/main/java/q/Geo.java", """
                package q;

                import p.Point;

                public class Geo {
                    int sum(Point a) {
                        return a.x() + a.y();
                    }
                }
                """);
        write(project, "src/main/java/p/Audited.java", """
                package p;

                public @interface Audited {
                }
                """);
        write(project, "src/main/java/q/A.java", """
                package q;

                import p.Audited;

                @Audited
                public class A {
                }
                """);
        write(project, "src/main/java/q/B.java", """
                package q;

                import p.Audited;

                @Audited
                public class B {
                }
                """);
        write(project, "src/main/java/q/C.java", """
                package q;

                import p.Audited;

                public class C {
                    @Audited
                    void m() {
                    }
                }
                """);
        write(project, "src/main/java/p/Order.java", """
                package p;

                public class Order {
                    public enum Status { OPEN, CLOSED }
                }
                """);
        write(project, "src/main/java/q/Consumer.java", """
                package q;

                public class Consumer {

                    void use() {
                        p.Order.Status s = p.Order.Status.OPEN;
                    }
                }
                """);
    }

    /** CLI and MCP serve the same findings, overall and advisories (RC-003). */
    private static void assertParity(ValidateRefactoringTool tool, Map<String, Object> mcp, JsonNode payload,
                                     String label) throws Exception {
        JsonNode viaMcp = JSON.valueToTree(tool.handle(mcp));
        assertThat(rows(viaMcp, DOMAIN)).as("MCP parity, " + label).isEqualTo(rows(payload, DOMAIN));
        assertThat(viaMcp.path("findings").size()).as("MCP parity, " + label)
                .isEqualTo(payload.path("findings").size());
        assertThat(viaMcp.path("overall")).as("MCP parity, " + label).isEqualTo(payload.path("overall"));
        assertThat(viaMcp.path("uncheckedDomains")).as("MCP parity, " + label)
                .isEqualTo(payload.path("uncheckedDomains"));
        assertThat(viaMcp.path("status")).as("MCP parity, " + label).isEqualTo(payload.path("status"));
    }

    private interface Body<T> {
        T run(RetrievalCliFacade cli, ValidateRefactoringTool tool) throws Exception;
    }

    private static <T> T withService(Path project, Body<T> body) throws Exception {
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(cli(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");
            return body.run(cli, new ValidateRefactoringTool(new McpRetrievalFacade(service)));
        } finally {
            service.release();
        }
    }

    private static void write(Path project, String relative, String text) throws Exception {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static JsonNode cli(RetrievalCliFacade cli, String... args) throws Exception {
        var invocation = CliTestFixture.run(cli, args);
        assertThat(invocation.exitCode()).as("CLI stderr: %s", invocation.stderr()).isZero();
        return JSON.readTree(invocation.stdout());
    }

    private static List<Row> rows(JsonNode payload, String domain) {
        List<Row> rows = new ArrayList<>();
        payload.path("findings").forEach(f -> {
            if (domain.equals(f.path("domain").asText())) {
                JsonNode e = f.path("evidence");
                rows.add(new Row(f.path("domain").asText(), f.path("severity").asText(),
                        f.path("confidence").asText(), f.path("dependentId").asText(), f.path("linkType").asText(),
                        e.path("sourcePath").asText(null), e.path("lineStart").isMissingNode()
                                ? null : e.path("lineStart").asInt()));
            }
        });
        return rows;
    }

    /** Every finding outside the type-reference domain, as domain|dependent|linkType. */
    private static List<String> otherDomains(JsonNode payload) {
        List<String> out = new ArrayList<>();
        payload.path("findings").forEach(f -> {
            if (!DOMAIN.equals(f.path("domain").asText())) {
                out.add(f.path("domain").asText() + "|" + f.path("dependentId").asText() + "|"
                        + f.path("linkType").asText());
            }
        });
        return out;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private record Row(String domain, String severity, String confidence, String dependentId, String linkType,
            String sourcePath, Integer lineStart) {}
}
