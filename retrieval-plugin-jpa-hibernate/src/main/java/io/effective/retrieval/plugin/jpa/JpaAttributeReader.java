package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.constant.FoldResult;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 517 (plan D6): the folding read of a JPA string attribute. A value written as a literal, a
 * concatenation or a {@code static final} String constant the project declares folds to what a literal would
 * give; anything else is {@link AttributeValue#unfoldable} and becomes one {@code jpa.attribute_unresolved}
 * diagnostic naming the operand, so a caller can fall back without publishing a guess.
 */
final class JpaAttributeReader {
    private final JavaConstantTable.Folder folder;
    private final Path projectRoot;
    private final Path file;
    private final String generationId;
    private final List<Diagnostic> diagnostics;

    JpaAttributeReader(JavaConstantTable.Folder folder, Path projectRoot, Path file, String generationId,
            List<Diagnostic> diagnostics) {
        this.folder = folder == null ? withoutTable() : folder;
        this.projectRoot = projectRoot;
        this.file = file;
        this.generationId = generationId;
        this.diagnostics = diagnostics;
    }

    /** Folds name-free values only; every name is unfoldable. For callers with no run context. */
    static JavaConstantTable.Folder withoutTable() {
        return (expression, declaringType, path) -> JavaConstantTable.foldWithoutTable(expression, "");
    }

    /** The attribute's value, reporting an unfoldable one. */
    AttributeValue read(AnnotationExpr annotation, String attribute) {
        Optional<Expression> written = JpaAnnotationAttributes.expression(annotation, attribute);
        if (written.isEmpty()) {
            return AttributeValue.ABSENT;
        }
        Expression expression = written.get();
        FoldResult folded = folder.fold(expression, file).requireText();
        if (folded.folded()) {
            return new AttributeValue(folded.text(), null);
        }
        String name = annotation.getName().getIdentifier();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("annotation", name);
        details.put("attribute", attribute);
        details.put("expression", expression.toString());
        details.put("operand", folded.operand());
        details.put("reason", folded.outcome().reason());
        expression.getRange().ifPresent(range -> details.put("line", range.begin.line));
        diagnostics.add(JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.ATTRIBUTE_UNRESOLVED,
                DiagnosticSeverity.INFO, "@" + name + "." + attribute + " is not a foldable constant: "
                        + folded.operand() + " (" + folded.outcome().reason() + "); the attribute is not published.",
                projectRoot, file, List.of(), List.of(),
                "Write the value as a literal or a static final String constant declared in project source.",
                generationId, details));
        return new AttributeValue(null, folded.operand());
    }

    /**
     * A JPA string attribute: absent, folded ({@code value}), or unfoldable ({@code refusedOperand}, the first
     * operand that did not fold).
     */
    record AttributeValue(String value, String refusedOperand) {
        static final AttributeValue ABSENT = new AttributeValue(null, null);

        boolean unfoldable() {
            return refusedOperand != null;
        }

        /** The folded value when it is not blank (a blank value behaves as a blank literal does: absent). */
        Optional<String> nonBlank() {
            return Optional.ofNullable(value).filter(text -> !text.isBlank());
        }
    }
}
