package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 151 — {@link ValidateRefactoringTool#handle} input mapping: camelCase + snake_case aliases, the
 * includeInferred default (true) + explicit false, the projectRoot overload split, and the no-facade guard.
 */
class ValidateRefactoringToolHandleTest {

    private static final class CapturingFacade extends McpRetrievalFacade {
        String subject;
        String changeType;
        String newName;
        String newSignature;
        String newPath;
        Boolean includeInferred;
        Path root;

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
            return ok();
        }

        @Override
        public ValidationResult validateRefactoring(String subjectId, String changeType, String newName,
                                                    String newSignature, String newPath, boolean includeInferred,
                                                    Path projectRoot) {
            this.root = projectRoot;
            return validateRefactoring(subjectId, changeType, newName, newSignature, newPath, includeInferred);
        }

        private static ValidationResult ok() {
            return new ValidationResult(ValidationResult.STATUS_OK, null, null, "rename", Severity.SAFE,
                    List.of(), false, 0, null, Map.of(), Map.of(), List.of(), List.of(), null, "g", "g");
        }
    }

    @Test
    void camelCaseInputMapsToTheFacadeWithIncludeInferredDefaultTrue() {
        CapturingFacade facade = new CapturingFacade();
        new ValidateRefactoringTool(facade).handle(Map.of(
                "artifactId", "java.class:org.x.Foo",
                "changeType", "rename",
                "newName", "Bar"));
        assertThat(facade.subject).isEqualTo("java.class:org.x.Foo");
        assertThat(facade.changeType).isEqualTo("rename");
        assertThat(facade.newName).isEqualTo("Bar");
        assertThat(facade.includeInferred).isTrue();
        assertThat(facade.root).isNull();
    }

    @Test
    void camelCaseCanonicalAndIncludeInferredFalseAndProjectRootAreHonored() {
        // Feature 176 (FR-013): canonical camelCase only; snake_case aliases removed.
        CapturingFacade facade = new CapturingFacade();
        new ValidateRefactoringTool(facade).handle(Map.of(
                "artifactId", "java.method:org.x.Foo#m()",
                "changeType", "signature-change",
                "newSignature", "m(int)",
                "includeInferred", "false",
                "projectRoot", "/tmp/p"));
        assertThat(facade.subject).isEqualTo("java.method:org.x.Foo#m()");
        assertThat(facade.changeType).isEqualTo("signature-change");
        assertThat(facade.newSignature).isEqualTo("m(int)");
        assertThat(facade.includeInferred).isFalse();
        assertThat(facade.root).isEqualTo(Path.of("/tmp/p"));
    }

    @Test
    void snakeCaseAliasesAreNoLongerHonored() {
        // Feature 176 (FR-014): former snake_case keys are ignored (no longer threaded into the request).
        CapturingFacade facade = new CapturingFacade();
        new ValidateRefactoringTool(facade).handle(Map.of(
                "artifactId", "java.method:org.x.Foo#m()",
                "changeType", "signature-change",
                "new_signature", "m(int)",        // snake — ignored
                "project_root", "/tmp/p"));       // snake — ignored
        assertThat(facade.newSignature).isNull();
        assertThat(facade.root).isNull();
    }

    @Test
    void newPathCanonicalReachesTheMoveOverload() {
        CapturingFacade facade = new CapturingFacade();
        new ValidateRefactoringTool(facade).handle(Map.of(
                "artifactId", "java.class:org.x.Foo",
                "changeType", "move",
                "newPath", "org/y/Foo.java"));
        assertThat(facade.newPath).isEqualTo("org/y/Foo.java");
    }

    @Test
    void handleWithoutFacadeThrows() {
        assertThatThrownBy(() -> new ValidateRefactoringTool().handle(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("facade");
    }
}
