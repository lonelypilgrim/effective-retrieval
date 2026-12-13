package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T040 — the {@code validate-refactoring} CLI command is routed by {@link JavaRetrievalCli}:
 * the positional id + the required {@code --change-type} + optional flags reach the shared facade, the
 * rendered result goes to stdout, {@code --no-inferred} flips includeInferred, and the missing-id /
 * missing-change-type paths are rejected with usage WITHOUT calling the facade.
 */
class ValidateRefactoringCliDispatchTest {

    private static final String SUBJECT = "java.class:com.example.Svc";

    private static final class CapturingFacade extends RetrievalCliFacade {
        String subject;
        String changeType;
        String newName;
        String newSignature;
        String newPath;
        Boolean includeInferred;
        Path root;
        int calls;

        CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public ValidationResult validateRefactoring(String subjectId, String changeType, String newName,
                                                    String newSignature, String newPath, boolean includeInferred) {
            this.subject = subjectId;
            this.changeType = changeType;
            this.newName = newName;
            this.newSignature = newSignature;
            this.newPath = newPath;
            this.includeInferred = includeInferred;
            this.calls++;
            return okResult();
        }

        @Override
        public ValidationResult validateRefactoring(String subjectId, String changeType, String newName,
                                                    String newSignature, String newPath, boolean includeInferred,
                                                    Path projectRoot) {
            this.root = projectRoot;
            return validateRefactoring(subjectId, changeType, newName, newSignature, newPath, includeInferred);
        }

        private static ValidationResult okResult() {
            Finding finding = new Finding("spring.injection", Severity.REVIEW, "EXACT", "spring.bean:dep",
                    "spring.bean", "injects", List.of(), new Finding.Evidence("ctx.xml", 4, 4), "n", "r");
            return new ValidationResult(ValidationResult.STATUS_OK, null,
                    new ValidationResult.Subject(SUBJECT, "Svc", "com.example.Svc", "java.class", null,
                            "Svc.java", 1, 1, "EXACT"),
                    "rename", Severity.REVIEW, List.of(finding), false, 0, null,
                    Map.of("spring.injection", 1), Map.of("REVIEW", 1), List.of("reflection"), List.of(),
                    null, "g", "g");
        }
    }

    @Test
    void routesIdChangeTypeAndFlagsThroughTheFacadeAndRendersPlain() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "validate-refactoring", SUBJECT, "--change-type", "rename",
                "--new-name", "NewSvc", "--project-root", "/tmp/proj", "--format", "plain");

        assertThat(inv.exitCode()).isZero();
        assertThat(facade.calls).isEqualTo(1);
        assertThat(facade.subject).isEqualTo(SUBJECT);
        assertThat(facade.changeType).isEqualTo("rename");
        assertThat(facade.newName).isEqualTo("NewSvc");
        assertThat(facade.includeInferred).isTrue();
        assertThat(facade.root).isEqualTo(Path.of("/tmp/proj"));
        assertThat(inv.stdout()).contains("validate-refactoring for " + SUBJECT);
        assertThat(inv.stdout()).contains("[REVIEW] spring.injection");
    }

    @Test
    void noInferredFlagFlipsIncludeInferredFalse() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "validate-refactoring", SUBJECT, "--change-type", "delete",
                "--no-inferred", "--format", "plain");

        assertThat(inv.exitCode()).isZero();
        assertThat(facade.includeInferred).isFalse();
        assertThat(facade.changeType).isEqualTo("delete");
    }

    @Test
    void jsonModeEmitsTheSharedToolPayload() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "validate-refactoring", SUBJECT, "--change-type", "rename",
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).contains("\"status\"").contains("\"overall\"").contains("\"findings\"")
                .contains("\"uncheckedDomains\"");
    }

    @Test
    void rejectsMissingArtifactIdWithUsageWithoutCallingTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "validate-refactoring");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stderr()).contains("Missing required argument: artifact-id");
        assertThat(facade.calls).isZero();
        assertThat(inv.stdout()).isEmpty();
    }

    @Test
    void rejectsMissingChangeTypeWithUsageWithoutCallingTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "validate-refactoring", SUBJECT);

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stderr()).contains("Missing required option: --change-type");
        assertThat(facade.calls).isZero();
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
