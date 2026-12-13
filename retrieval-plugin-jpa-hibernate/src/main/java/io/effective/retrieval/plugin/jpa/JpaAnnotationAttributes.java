package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

final class JpaAnnotationAttributes {
    private JpaAnnotationAttributes() {
    }

    static Optional<String> stringValue(AnnotationExpr annotation, String name) {
        return expression(annotation, name)
                .filter(StringLiteralExpr.class::isInstance)
                .map(StringLiteralExpr.class::cast)
                .map(StringLiteralExpr::asString);
    }

    static Optional<String> sourceValue(AnnotationExpr annotation, String name) {
        return expression(annotation, name).map(Expression::toString);
    }

    static Optional<Boolean> booleanValue(AnnotationExpr annotation, String name) {
        return expression(annotation, name)
                .filter(BooleanLiteralExpr.class::isInstance)
                .map(BooleanLiteralExpr.class::cast)
                .map(BooleanLiteralExpr::getValue);
    }

    static Optional<Integer> integerValue(AnnotationExpr annotation, String name) {
        return expression(annotation, name)
                .filter(IntegerLiteralExpr.class::isInstance)
                .map(IntegerLiteralExpr.class::cast)
                .map(IntegerLiteralExpr::asNumber)
                .map(Number::intValue);
    }

    static Map<String, String> sourceValues(AnnotationExpr annotation) {
        Map<String, String> values = new LinkedHashMap<>();
        if (annotation instanceof NormalAnnotationExpr normal) {
            normal.getPairs().forEach(pair -> values.put(pair.getNameAsString(), pair.getValue().toString()));
        } else if (annotation instanceof SingleMemberAnnotationExpr single) {
            values.put("value", single.getMemberValue().toString());
        }
        return values;
    }

    static Optional<Expression> expression(AnnotationExpr annotation, String name) {
        if (annotation instanceof NormalAnnotationExpr normal) {
            return normal.getPairs().stream()
                    .filter(pair -> pair.getNameAsString().equals(name))
                    .map(pair -> pair.getValue())
                    .findFirst();
        }
        if ("value".equals(name) && annotation instanceof SingleMemberAnnotationExpr single) {
            return Optional.of(single.getMemberValue());
        }
        return Optional.empty();
    }
}
