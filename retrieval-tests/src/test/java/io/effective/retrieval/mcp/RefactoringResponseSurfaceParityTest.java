package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.RefactoringResponseServedTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.ValidateRefactoringReadModel;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Actual CLI dispatch and JSON-RPC content over the same persisted constructed facts. */
class RefactoringResponseSurfaceParityTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(ints = {262144, 262145})
    void exactProductionBoundaryAgreesOnBothSurfaces(int target) throws Exception {
        assertThat(ValidateRefactoringReadModel.RESPONSE_SIZE_CEILING).isEqualTo(ValidateRefactoringTool.MAX_RESPONSE_SIZE);
        Boundary original = boundary(root, target);
        assertThat(bytes(original.originalText())).as("pre-packing byte precondition").isEqualTo(target);
        try (Fixture fixture = callers(root.resolve("actual"), 1, 0, original.path(), true)) {
            JsonNode out = parity(fixture, SUBJECT, "delete", true);
            if (target == LIMIT) {
                assertThat(fixture.text()).isEqualTo(original.originalText());
                assertThat(out.path("overall").asText()).isEqualTo("BREAKING");
                assertThat(out.path("findings").size()).isEqualTo(1);
            } else {
                assertRefusal(out, "BREAKING", 1, 0, "first_finding_too_large");
                Reply terminal = cli(fixture.service(), SUBJECT, "delete", true, false);
                assertThat(terminal.code()).isZero();
                assertThat(terminal.text()).contains("known risk: BREAKING", "materialized: 1; delivered: 0; byte omitted: 1; count-cap omitted: 0")
                        .doesNotContain("SAFE", "overall:", "null");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/普通/😀.java", "src/\uD800.java", "src/\uDC00.java", "src/trailing\uD800"})
    void unicodeContentMatchesUsingTheExistingUtf8Conversion(String path) throws Exception {
        try (Fixture fixture = callers(root, 2, 0, path, true)) {
            String mcp = fixture.text();
            Reply cli = cli(fixture.service(), SUBJECT, "delete", true, true);
            assertThat(cli.code()).isZero();
            assertThat(cli.text().getBytes(StandardCharsets.UTF_8)).containsExactly(mcp.getBytes(StandardCharsets.UTF_8));
            if (!path.contains("\uD800") && !path.contains("\uDC00")) assertThat(cli.text()).isEqualTo(mcp);
            assertThat(JSON.readTree(cli.text()).path("overall").asText()).isEqualTo("BREAKING");
        }
    }

    @Test
    void safeFilteredAndErrorPathsRetainTheirStatusAndDisclosure() throws Exception {
        try (Fixture fixture = callers(root.resolve("inferred"), 2, 0, "src/D.java", false)) {
            assertThat(parity(fixture, SUBJECT, "delete", true).path("overall").asText()).isEqualTo("REVIEW");
            JsonNode filtered = parity(fixture, SUBJECT, "delete", false);
            assertThat(filtered.path("overall").asText()).isEqualTo("SAFE");
            assertThat(filtered.has("findings")).isFalse();
            assertThat(filtered.path("uncheckedDomains").size()).isPositive();
            assertThat(parity(fixture, SUBJECT, "move", true).path("status").asText()).isEqualTo("validation.unsupported_change_type");
            assertThat(parity(fixture, "java.method:Absent#m()", "delete", true).path("status").asText()).isEqualTo("validate_refactoring.subject_not_found");
        }
        try (Fixture fixture = callers(root.resolve("emptyFindings"), 0, 0, "src/D.java", true)) {
            assertThat(parity(fixture, SUBJECT, "delete", true).path("overall").asText()).isEqualTo("SAFE");
        }
        try (Fixture fixture = persist(root.resolve("emptyGraph"), List.of(), List.of())) {
            assertThat(parity(fixture, SUBJECT, "delete", true).path("status").asText()).isEqualTo("validate_refactoring.subject_not_found");
        }
        String field = "java.field:pkg.C#id";
        try (Fixture fixture = persist(root.resolve("field"), List.of(artifact(field, "java.field", "src/C.java")), List.of())) {
            assertThat(parity(fixture, field, "delete", true).path("status").asText()).isEqualTo("validation.unsupported_subject_kind");
        }
        RetrievalService unbound = new RetrievalService();
        try {
            ValidateRefactoringTool tool = new ValidateRefactoringTool(new McpRetrievalFacade(unbound));
            MaddSeamTestSupport seam = new MaddSeamTestSupport(); seam.gateway.register(tool.descriptor(), tool::handle);
            String text = seam.callText("validate_refactoring", Map.of("artifactId", SUBJECT, "changeType", "delete"));
            assertThat(cli(unbound, SUBJECT, "delete", true, true).text()).isEqualTo(text);
            assertThat(JSON.readTree(text).path("status").asText()).isEqualTo("validate_refactoring.not_indexed");
        } finally { unbound.release(); }
    }

    /**
     * Feature 500 (T015, RC-003): an enum subject answers through the class row with the same bytes on both
     * surfaces, and a member of an enum is still refused on both.
     */
    @Test
    void anEnumSubjectAgreesOnBothSurfaces() throws Exception {
        String mode = "java.enum:pkg.Mode";
        String holder = "java.class:pkg.Holder";
        io.effective.retrieval.core.api.model.Evidence site = new io.effective.retrieval.core.api.model.Evidence(
                "refactoring-fixture", "src/Holder.java", 4, 4, "type reference", "fixture",
                io.effective.retrieval.core.api.model.Confidence.EXACT);
        io.effective.retrieval.core.api.model.Link reference = new io.effective.retrieval.core.api.model.Link(
                "ref:holder", holder, mode, "references_type", io.effective.retrieval.core.api.model.Confidence.EXACT,
                "type reference", Map.of("sites", List.of("field"), "count", 1, "importOnly", false,
                        "members", List.of("mode"), "defaultWalk", "leaf"),
                "refactoring-fixture", GENERATION, List.of(site));
        try (Fixture fixture = persist(root.resolve("enum"), List.of(artifact(mode, "java.enum", "src/Mode.java"),
                artifact(holder, "java.class", "src/Holder.java"),
                artifact("java.enum_constant:pkg.Mode#FAST", "java.enum_constant", "src/Mode.java")),
                List.of(reference))) {
            for (String change : List.of("rename", "delete", "move")) {
                JsonNode out = parity(fixture, mode, change, true);
                assertThat(out.path("status").asText()).as(change).isEqualTo("ok");
                assertThat(out.path("overall").asText()).as(change).isEqualTo("BREAKING");
                assertThat(out.path("subject").path("kind").asText()).as(change).isEqualTo("java.enum");
                assertThat(out.path("findings").size()).as(change).isEqualTo(1);
                JsonNode finding = out.path("findings").get(0);
                JsonNode defaults = out.path("findingsDefaults");
                // A value can be compacted into findingsDefaults; expand it before reading (the served manual).
                assertThat(expanded(finding, defaults, "domain")).as(change).isEqualTo("java.type-reference");
                assertThat(expanded(finding, defaults, "dependentId")).as(change).isEqualTo(holder);
                assertThat(expanded(finding, defaults, "severity")).as(change).isEqualTo("BREAKING");
            }
            assertThat(parity(fixture, mode, "signature-change", true).path("status").asText())
                    .isEqualTo("validation.unsupported_change_type");
            assertThat(parity(fixture, "java.enum_constant:pkg.Mode#FAST", "rename", true).path("status").asText())
                    .isEqualTo("validation.unsupported_subject_kind");
        }
    }

    @Test
    void partialAndMissingEnvelopeRefusalAgreeOnBothSurfaces() throws Exception {
        try (Fixture fixture = longSignatures(root.resolve("partial"))) {
            JsonNode out = parity(fixture, SUBJECT, "delete", true);
            assertThat(out.path("findings").size()).isBetween(1, 49);
            assertThat(out.path("delivery").path("capOmittedCount").asInt()).isEqualTo(1);
            assertThat(cli(fixture.service(), SUBJECT, "delete", true, false).text()).contains("diagnostic locator (not resumable):");
        }
        try (Fixture fixture = callers(root.resolve("missing"), 50, 1800, null, true)) {
            JsonNode out = parity(fixture, SUBJECT, "delete", true);
            assertRefusal(out, "BREAKING", 50, 0, "envelope_too_large");
            assertThat(out.path("missingEvidenceCount").asInt()).isEqualTo(50);
            assertThat(cli(fixture.service(), SUBJECT, "delete", true, false).text()).contains("missing evidence: 50").doesNotContain("SAFE");
        }
    }

    private static String expanded(JsonNode finding, JsonNode defaults, String field) {
        return finding.has(field) ? finding.path(field).asText() : defaults.path(field).asText();
    }

    private JsonNode parity(Fixture fixture, String subject, String change, boolean inferred) throws Exception {
        String text = fixture.seam().callText("validate_refactoring", Map.of("artifactId", subject,
                "changeType", change, "includeInferred", inferred));
        Reply cli = cli(fixture.service(), subject, change, inferred, true);
        assertThat(cli.code()).isZero(); assertThat(cli.text()).isEqualTo(text);
        assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
        JsonNode out = JSON.readTree(text);
        assertThat(RefactoringResponseSchemaTest.matches(out)).isTrue();
        return out;
    }

    private Reply cli(RetrievalService service, String subject, String change, boolean inferred, boolean json) {
        var stdout = new ByteArrayOutputStream(); var stderr = new ByteArrayOutputStream();
        List<String> args = new java.util.ArrayList<>(List.of("validate-refactoring", subject, "--change-type", change,
                "--project-root", root.toString(), "--format", json ? "json" : "plain"));
        if (!inferred) args.add("--no-inferred");
        int code;
        try (var out = new PrintStream(stdout, true, StandardCharsets.UTF_8); var err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            code = JavaRetrievalCli.execute(args.toArray(String[]::new), new RetrievalCliFacade(service), out, err);
        }
        assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
        return new Reply(code, stdout.toString(StandardCharsets.UTF_8).stripTrailing());
    }
    private record Reply(int code, String text) { }
}
