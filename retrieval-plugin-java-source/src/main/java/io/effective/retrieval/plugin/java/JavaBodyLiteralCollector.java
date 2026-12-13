package io.effective.retrieval.plugin.java;

import com.github.javaparser.Position;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 470: the string literals of a member body that become search text
 * ({@link JavaArtifactFields#BODY_STRING_LITERALS}).
 *
 * <p>A literal is kept when it is a string literal or text block, is not blank, holds a letter or a
 * digit, is not already indexed through {@link JavaArtifactFields#DISTINCTIVE_STRING_LITERALS}, and is
 * not bound to a credential key. Output is in source order, each stored value once, at most
 * {@link #PER_LITERAL_CAP} characters per value and {@link #TOTAL_CAP} in total.
 *
 * <p>A literal is bound to a credential key, and withheld, when it sits anywhere inside: the
 * initializer of a variable whose name matches; the value of an assignment whose target's simple name
 * matches; any argument of a call or construction whose method or type name matches; or the argument
 * right after a string-literal argument that itself matches ({@code put("db.password", value)}); what
 * a method whose name matches returns ({@code getPassword()}); or any operand of a call or an
 * {@code ==}/{@code !=} comparison whose receiver or another operand is a variable, field or getter
 * whose name matches ({@code password.equals("x")}, {@code assertEquals("x", u.getPassword())}).
 * "Matches" is {@link SecretValueRedactor#isRedactedKey}, the predicate field redaction uses. A value
 * withheld at one occurrence is withheld at every occurrence within the same roots. Value content is
 * never inspected otherwise.
 *
 * <p>The walk does not enter a nested {@link TypeDeclaration}: local classes and records get their
 * own artifacts. Lambdas and anonymous class bodies have none, so their literals belong here.
 */
final class JavaBodyLiteralCollector {
    static final int PER_LITERAL_CAP = 1_024;
    static final int TOTAL_CAP = 4_096;
    static final int FIELD_VALUE_CAP = 16_384;

    private static final Comparator<Node> SOURCE_ORDER = Comparator
            .comparingInt((Node node) -> begin(node).line)
            .thenComparingInt(node -> begin(node).column)
            .thenComparingInt(node -> end(node).line)
            .thenComparingInt(node -> end(node).column);
    private static final Position NO_POSITION = new Position(0, 0);

    private JavaBodyLiteralCollector() {
    }

    static Result collect(Node root, Set<String> alreadyIndexed, List<Pattern> redactPatterns) {
        return collect(root == null ? List.of() : List.of(root), alreadyIndexed, redactPatterns);
    }

    /** All roots share one {@link #TOTAL_CAP} budget, in the order given, each sorted by position. */
    static Result collect(List<? extends Node> roots, Set<String> alreadyIndexed, List<Pattern> redactPatterns) {
        List<Node> literals = new ArrayList<>();
        Set<Node> withheld = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node root : roots) {
            List<Node> own = new ArrayList<>();
            walk(root, node -> {
                if (node instanceof StringLiteralExpr || node instanceof TextBlockLiteralExpr) {
                    own.add(node);
                }
                markWithheld(node, redactPatterns, withheld);
            });
            own.sort(SOURCE_ORDER); // stable: unpositioned literals keep encounter order
            literals.addAll(own);
        }
        // A value withheld once is withheld at every occurrence these roots share, so a credential is
        // not searchable through a second, unkeyed use of it (an assertion, a toCharArray() receiver).
        Set<String> withheldValues = new HashSet<>();
        for (Node literal : withheld) {
            withheldValues.add(valueOf(literal));
        }
        Set<String> kept = new LinkedHashSet<>();
        int total = 0;
        boolean truncated = false;
        for (Node literal : literals) {
            String value = valueOf(literal);
            if (withheldValues.contains(value)) {
                continue;
            }
            if (value.isBlank() || value.codePoints().noneMatch(Character::isLetterOrDigit)
                    || alreadyIndexed.contains(value)) {
                continue;
            }
            String stored = cut(value);
            if (kept.contains(stored)) {
                continue;
            }
            if (total + stored.length() > TOTAL_CAP) {
                truncated = true;
                break;
            }
            kept.add(stored);
            total += stored.length();
        }
        return new Result(List.copyOf(kept), truncated);
    }

    private static String valueOf(Node literal) {
        return literal instanceof TextBlockLiteralExpr block
                ? block.asString()
                : ((StringLiteralExpr) literal).asString();
    }

    private static void markWithheld(Node node, List<Pattern> patterns, Set<Node> withheld) {
        switch (node) {
            case VariableDeclarator variable -> {
                if (matches(variable.getNameAsString(), patterns)) {
                    variable.getInitializer().ifPresent(init -> withholdAll(init, withheld));
                }
            }
            case AssignExpr assign -> {
                if (matches(simpleName(assign.getTarget()), patterns)) {
                    withholdAll(assign.getValue(), withheld);
                }
            }
            case MethodCallExpr call -> {
                // Context 3 (the callee's name) and context 6 (the receiver or another argument names a
                // credential: password.equals("x"), "x".equals(password), assertEquals("x", u.getPassword())).
                boolean credentialOperand = call.getScope().map(scope -> matches(operandName(scope), patterns)).orElse(false)
                        || call.getArguments().stream().anyMatch(argument -> matches(operandName(argument), patterns));
                if (matches(call.getNameAsString(), patterns) || credentialOperand) {
                    call.getArguments().forEach(argument -> withholdAll(argument, withheld));
                    // The receiver only when it is itself a literal ("x".equals(password)); a receiver that
                    // is a fluent chain holds other calls' literals, which this one does not bind.
                    call.getScope().filter(JavaBodyLiteralCollector::isLiteral).ifPresent(scope -> withholdAll(scope, withheld));
                }
                withholdValueAfterKey(call.getArguments(), patterns, withheld);
            }
            case BinaryExpr binary -> {
                // Context 6 for == and !=: token == "x".
                boolean equality = binary.getOperator() == BinaryExpr.Operator.EQUALS
                        || binary.getOperator() == BinaryExpr.Operator.NOT_EQUALS;
                if (equality && (matches(operandName(binary.getLeft()), patterns)
                        || matches(operandName(binary.getRight()), patterns))) {
                    withholdAll(binary, withheld);
                }
            }
            case ReturnStmt ret -> {
                // Context 5: what a method named like a credential returns (getPassword()).
                boolean credentialMethod = ret.findAncestor(MethodDeclaration.class)
                        .map(method -> matches(method.getNameAsString(), patterns)).orElse(false);
                if (credentialMethod) {
                    ret.getExpression().ifPresent(expression -> withholdAll(expression, withheld));
                }
            }
            case ObjectCreationExpr creation -> {
                if (matches(creation.getType().getNameAsString(), patterns)) {
                    creation.getArguments().forEach(argument -> withholdAll(argument, withheld));
                }
                withholdValueAfterKey(creation.getArguments(), patterns, withheld);
            }
            case ExplicitConstructorInvocationStmt invocation ->
                    withholdValueAfterKey(invocation.getArguments(), patterns, withheld);
            default -> {
            }
        }
    }

    private static void withholdValueAfterKey(List<Expression> arguments, List<Pattern> patterns, Set<Node> withheld) {
        for (int i = 0; i + 1 < arguments.size(); i++) {
            Expression key = arguments.get(i);
            String keyValue = key instanceof StringLiteralExpr literal ? literal.asString()
                    : key instanceof TextBlockLiteralExpr block ? block.asString()
                    : null;
            if (matches(keyValue, patterns)) {
                withholdAll(arguments.get(i + 1), withheld);
            }
        }
    }

    private static void withholdAll(Node scope, Set<Node> withheld) {
        walk(scope, node -> {
            if (node instanceof StringLiteralExpr || node instanceof TextBlockLiteralExpr) {
                withheld.add(node);
            }
        });
    }

    /** Pre-order walk that does not enter a nested type declaration (it has its own artifacts). */
    private static void walk(Node root, java.util.function.Consumer<Node> visitor) {
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            Node node = stack.pop();
            if (node != root && node instanceof TypeDeclaration<?>) {
                continue;
            }
            visitor.accept(node);
            List<Node> children = node.getChildNodes();
            for (int i = children.size() - 1; i >= 0; i--) {
                stack.push(children.get(i));
            }
        }
    }

    private static boolean isLiteral(Expression expression) {
        return expression instanceof StringLiteralExpr || expression instanceof TextBlockLiteralExpr
                || expression instanceof EnclosedExpr enclosed && isLiteral(enclosed.getInner());
    }

    /** The name an operand carries: a variable, a field, or a getter call; null for anything else. */
    private static String operandName(Expression operand) {
        return switch (operand) {
            case NameExpr name -> name.getNameAsString();
            case FieldAccessExpr access -> access.getNameAsString();
            case MethodCallExpr call -> call.getNameAsString();
            case EnclosedExpr enclosed -> operandName(enclosed.getInner());
            default -> null;
        };
    }

    private static String simpleName(Expression target) {
        return switch (target) {
            case NameExpr name -> name.getNameAsString();
            case FieldAccessExpr access -> access.getNameAsString();
            case ArrayAccessExpr array -> simpleName(array.getName());
            case EnclosedExpr enclosed -> simpleName(enclosed.getInner());
            default -> null;
        };
    }

    private static boolean matches(String key, List<Pattern> patterns) {
        return SecretValueRedactor.isRedactedKey(key, patterns);
    }

    private static String cut(String value) {
        if (value.length() <= PER_LITERAL_CAP) {
            return value;
        }
        int end = PER_LITERAL_CAP;
        if (Character.isHighSurrogate(value.charAt(end - 1)) && Character.isLowSurrogate(value.charAt(end))) {
            end--;
        }
        return value.substring(0, end);
    }

    private static Position begin(Node node) {
        return node.getBegin().orElse(NO_POSITION);
    }

    private static Position end(Node node) {
        return node.getEnd().orElse(NO_POSITION);
    }

    record Result(List<String> values, boolean truncated) {
    }
}
