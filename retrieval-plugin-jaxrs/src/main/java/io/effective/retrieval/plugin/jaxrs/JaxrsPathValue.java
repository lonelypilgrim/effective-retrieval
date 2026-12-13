package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.javaparse.constant.FoldResult;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.util.List;

/**
 * Feature 350 (FR-014, FR-014a) — the SINGLE decision about whether a JAX-RS annotation value is
 * derivable from the source as written.
 *
 * <p>A template is derived from a value the shared constant evaluator folds (feature 517: a literal, a
 * concatenation, or a {@code static final} constant the project's source declares), or from an array
 * whose EVERY element folds. Every other expression is {@link NotDerivable}, carrying the offending text
 * <em>verbatim</em>, the first operand that did not fold and why, so the {@code jaxrs.path.unresolved}
 * diagnostic can quote them.
 *
 * <p>This class is the only place that decides derivability. The census calls it too, so the census
 * cannot score a rule that does not exist (FR-001), and no extractor may re-implement it — a
 * duplicated rule is invisible to every test that exercises only one copy, which is how feature 349
 * shipped ten vacuous guards.
 *
 * <p><b>Why "89.0% of Killbill" is the expected outcome, not a failure.</b> Killbill writes its
 * templates as constant expressions ({@code ACCOUNTS_PATH = PREFIX + "/" + ACCOUNTS}). Guessing at
 * those produces confidently wrong URLs; refusing them produces a visible, countable hole. The
 * refusal is the feature working.
 */
public sealed interface JaxrsPathValue {

    /** Templates written as a string literal, or an array of them (FR-007 keeps the full array). */
    record Literal(List<String> templates) implements JaxrsPathValue {
        public Literal {
            templates = List.copyOf(templates);
        }
    }

    /**
     * The value is not derivable from the source as written. {@code asWritten} is the expression
     * text exactly as it appears, which FR-014 requires the diagnostic to quote.
     */
    record NotDerivable(String asWritten, String operand, String reason, Integer line) implements JaxrsPathValue {
        /** A refusal with no fold behind it: the whole expression is the operand. */
        public NotDerivable(String asWritten) {
            this(asWritten, asWritten, FoldResult.Outcome.UNSUPPORTED_FORM.reason(), null);
        }

        static NotDerivable of(Expression expr, FoldResult refusal) {
            return new NotDerivable(expr.toString(), refusal.operand(), refusal.outcome().reason(),
                    expr.getRange().map(range -> range.begin.line).orElse(null));
        }

        /** The diagnostic details feature 517 adds: the first operand, the reason and the site line. */
        java.util.Map<String, Object> details() {
            java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
            details.put("operand", operand);
            details.put("reason", reason);
            if (line != null) {
                details.put("line", line);
            }
            return details;
        }
    }

    /** Folds one annotation member value in its own declaration's scope (feature 517). */
    @FunctionalInterface
    interface Folder {
        FoldResult fold(Expression expression);

        /** Folds name-free values only; every name refuses as unbound. For tests and the census. */
        static Folder withoutTable() {
            return expression -> JavaConstantTable.foldWithoutTable(expression, "");
        }
    }

    /** True when this value yields at least one usable template. */
    default boolean derivable() {
        return this instanceof Literal;
    }

    /**
     * Classifies an annotation member expression.
     *
     * <p>An array is derivable only when EVERY element is a literal: a mixed array
     * {@code {"/a", CONST}} would otherwise silently publish half its templates, which is the
     * {@code firstStringValue} defect this feature exists partly to avoid (the shipped
     * {@code AnnotationEntrypointArtifactExtractor} keeps only the first element of any array).
     */
    static JaxrsPathValue classify(Expression expr) {
        return classify(expr, Folder.withoutTable());
    }

    static JaxrsPathValue classify(Expression expr, Folder folder) {
        if (expr instanceof ArrayInitializerExpr array) {
            List<String> values = new java.util.ArrayList<>();
            for (Expression element : array.getValues()) {
                FoldResult folded = folder.fold(element).requireText();
                if (!folded.folded()) {
                    return NotDerivable.of(expr, folded);
                }
                values.add(folded.text());
            }
            // An explicitly empty array declares no template; that is derivable and yields none.
            return new Literal(values);
        }
        FoldResult folded = folder.fold(expr).requireText();
        return folded.folded() ? new Literal(List.of(folded.text()))
                : NotDerivable.of(expr, folded);
    }
}
