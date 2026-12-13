package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.InstanceOfExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.PatternExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.IntersectionType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import com.github.javaparser.ast.type.UnionType;
import com.github.javaparser.ast.type.WildcardType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 490 (research R2): every written type name in one compilation unit, with the FR-003 site kind its
 * position gives it. Positions only: nothing here resolves a name or decides attribution. Javadoc, comments and
 * string literals are not AST type nodes, so they produce no site by construction.
 *
 * <p>Three outputs:
 * <ul>
 *   <li>{@link TypeSite}: a type written in a type position (a field type, a cast, a class literal …);</li>
 *   <li>{@link ChainSite}: a name chain in expression position ({@code T.X}, {@code a.b.T.m()},
 *       {@code T::m}) whose leading segments may name a type, decided by the extractor (FR-005 obscuring);</li>
 *   <li>{@link Identifier}: a bare name or an unqualified method name, a candidate use of a statically
 *       imported member (research R4).</li>
 * </ul>
 */
final class JavaTypeReferenceSites {

    static final String ANNOTATION = "annotation";
    static final String CAST = "cast";
    static final String CLASS_LITERAL = "class-literal";
    static final String FIELD = "field";
    static final String GENERIC_ARG = "generic-arg";
    static final String IMPORT_UNUSED = "import-unused";
    static final String IMPORT_USED = "import-used";
    static final String INSTANCEOF = "instanceof";
    static final String LOCAL = "local";
    static final String NEW = "new";
    static final String PARAMETER = "parameter";
    static final String RETURN = "return";
    static final String STATIC_MEMBER = "static-member";
    static final String SUPERTYPE_ARG = "supertype-arg";
    static final String THROWS = "throws";
    static final String TYPE_BOUND = "type-bound";

    /** FR-003's closed vocabulary, sorted. */
    static final List<String> KINDS = List.of(ANNOTATION, CAST, CLASS_LITERAL, FIELD, GENERIC_ARG, IMPORT_UNUSED,
            IMPORT_USED, INSTANCEOF, LOCAL, NEW, PARAMETER, RETURN, STATIC_MEMBER, SUPERTYPE_ARG, THROWS, TYPE_BOUND);

    private JavaTypeReferenceSites() {
    }

    /** A type name written at a type position; {@code node} carries the position and the attribution. */
    record TypeSite(String kind, String name, Node node) {
    }

    /**
     * A name chain in expression position. Its first {@code maxTypePrefix} segments may name a type; the rest are
     * member names. {@code T.X} has one, {@code T.m()} and {@code T::m} have all of theirs.
     */
    record ChainSite(List<String> segments, int maxTypePrefix, Node node) {
    }

    /** A bare name ({@code variable == true}: it may be a variable) or an unqualified method call's name. */
    record Identifier(String name, Node node, boolean variable) {
    }

    record Collected(List<TypeSite> types, List<ChainSite> chains, List<Identifier> identifiers) {
    }

    static Collected collect(CompilationUnit unit) {
        List<TypeSite> types = new ArrayList<>();
        Set<Node> handled = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RecordDeclaration record : unit.findAll(RecordDeclaration.class)) {
            for (Parameter component : record.getParameters()) {
                handled.add(component);
                position(component.getType(), FIELD, types);
            }
            record.getImplementedTypes().forEach(type -> typeArguments(type, SUPERTYPE_ARG, types));
        }
        for (FieldDeclaration field : unit.findAll(FieldDeclaration.class)) {
            position(field.getElementType(), FIELD, types);
        }
        for (Parameter parameter : unit.findAll(Parameter.class)) {
            if (!handled.contains(parameter)) {
                position(parameter.getType(), PARAMETER, types);
            }
        }
        for (MethodDeclaration method : unit.findAll(MethodDeclaration.class)) {
            position(method.getType(), RETURN, types);
        }
        for (AnnotationMemberDeclaration member : unit.findAll(AnnotationMemberDeclaration.class)) {
            position(member.getType(), RETURN, types);
        }
        for (CallableDeclaration<?> callable : unit.findAll(CallableDeclaration.class)) {
            callable.getThrownExceptions().forEach(thrown -> position(thrown, THROWS, types));
        }
        for (VariableDeclarationExpr local : unit.findAll(VariableDeclarationExpr.class)) {
            position(local.getElementType(), LOCAL, types);
        }
        for (TypeParameter parameter : unit.findAll(TypeParameter.class)) {
            parameter.getTypeBound().forEach(bound -> position(bound, TYPE_BOUND, types));
        }
        for (ClassOrInterfaceDeclaration declaration : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            // extends/implements of the type itself is not a site (FR-003); its type arguments are.
            declaration.getExtendedTypes().forEach(type -> typeArguments(type, SUPERTYPE_ARG, types));
            declaration.getImplementedTypes().forEach(type -> typeArguments(type, SUPERTYPE_ARG, types));
        }
        for (EnumDeclaration declaration : unit.findAll(EnumDeclaration.class)) {
            declaration.getImplementedTypes().forEach(type -> typeArguments(type, SUPERTYPE_ARG, types));
        }
        for (InstanceOfExpr test : unit.findAll(InstanceOfExpr.class)) {
            position(test.getType(), INSTANCEOF, types);
            // One written name is one site: a pattern binding's type is the instanceof type itself.
            test.getPattern().ifPresent(handled::add);
        }
        for (PatternExpr pattern : unit.findAll(PatternExpr.class)) {
            if (!handled.contains(pattern)) {
                position(pattern.getType(), LOCAL, types);
            }
        }
        for (CastExpr cast : unit.findAll(CastExpr.class)) {
            position(cast.getType(), CAST, types);
        }
        for (ObjectCreationExpr creation : unit.findAll(ObjectCreationExpr.class)) {
            position(creation.getType(), NEW, types);
        }
        for (ArrayCreationExpr creation : unit.findAll(ArrayCreationExpr.class)) {
            position(creation.getElementType(), NEW, types);
        }
        for (ClassExpr literal : unit.findAll(ClassExpr.class)) {
            position(literal.getType(), CLASS_LITERAL, types);
        }
        for (AnnotationExpr annotation : unit.findAll(AnnotationExpr.class)) {
            types.add(new TypeSite(ANNOTATION, annotation.getNameAsString(), annotation));
        }
        List<ChainSite> chains = new ArrayList<>();
        for (MethodReferenceExpr reference : unit.findAll(MethodReferenceExpr.class)) {
            reference.getTypeArguments().ifPresent(args -> args.forEach(arg -> position(arg, GENERIC_ARG, types)));
            Expression scope = reference.getScope();
            if (scope instanceof TypeExpr typeExpr) {
                if ("new".equals(reference.getIdentifier())) {
                    position(typeExpr.getType(), NEW, types);
                } else if (typeExpr.getType() instanceof ClassOrInterfaceType type) {
                    // T::m — JavaParser cannot tell a type from a variable here, so it is an expression chain.
                    typeArguments(type, GENERIC_ARG, types);
                    List<String> segments = List.of(type.getNameWithScope().split("\\."));
                    chains.add(new ChainSite(segments, segments.size(), reference));
                } else {
                    position(typeExpr.getType(), STATIC_MEMBER, types);
                }
            } else {
                nameChain(scope).ifPresent(segments -> chains.add(new ChainSite(segments, segments.size(), reference)));
            }
        }
        List<Identifier> identifiers = new ArrayList<>();
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            call.getTypeArguments().ifPresent(args -> args.forEach(arg -> position(arg, GENERIC_ARG, types)));
            if (call.getScope().isEmpty()) {
                identifiers.add(new Identifier(call.getNameAsString(), call, false));
            } else {
                nameChain(call.getScope().get())
                        .ifPresent(segments -> chains.add(new ChainSite(segments, segments.size(), call)));
            }
        }
        for (FieldAccessExpr access : unit.findAll(FieldAccessExpr.class)) {
            if (isScopeOfAnotherAccess(access)) {
                continue; // the outermost access of a pure name chain decides
            }
            nameChain(access).filter(segments -> segments.size() > 1)
                    .ifPresent(segments -> chains.add(new ChainSite(segments, segments.size() - 1, access)));
        }
        for (NameExpr name : unit.findAll(NameExpr.class)) {
            identifiers.add(new Identifier(name.getNameAsString(), name, true));
        }
        return new Collected(List.copyOf(types), List.copyOf(chains), List.copyOf(identifiers));
    }

    private static boolean isScopeOfAnotherAccess(FieldAccessExpr access) {
        Optional<Node> parent = access.getParentNode();
        if (parent.isEmpty()) {
            return false;
        }
        Node node = parent.get();
        return node instanceof FieldAccessExpr outer && outer.getScope() == access
                || node instanceof MethodCallExpr call && call.getScope().filter(scope -> scope == access).isPresent()
                || node instanceof MethodReferenceExpr reference && reference.getScope() == access;
    }

    /** {@code a.b.c} as {@code [a, b, c]} when the expression is a pure name chain, otherwise empty. */
    static Optional<List<String>> nameChain(Expression expression) {
        List<String> segments = new ArrayList<>();
        Expression current = expression;
        while (current instanceof FieldAccessExpr access) {
            if (access.getTypeArguments().isPresent()) {
                return Optional.empty();
            }
            segments.add(0, access.getNameAsString());
            current = access.getScope();
        }
        if (!(current instanceof NameExpr head)) {
            return Optional.empty();
        }
        segments.add(0, head.getNameAsString());
        return Optional.of(List.copyOf(segments));
    }

    /** A type written at a position: arrays keep the position's kind; type arguments are generic-arg. */
    static void position(Type type, String kind, List<TypeSite> out) {
        collect(type, kind, GENERIC_ARG, out);
    }

    private static void collect(Type type, String kind, String argumentKind, List<TypeSite> out) {
        if (type instanceof ArrayType array) {
            collect(array.getComponentType(), kind, argumentKind, out);
        } else if (type instanceof ClassOrInterfaceType named) {
            out.add(new TypeSite(kind, named.getNameWithScope(), named));
            typeArguments(named, argumentKind, out);
        } else if (type instanceof WildcardType wildcard) {
            wildcard.getExtendedType().ifPresent(bound -> collect(bound, kind, argumentKind, out));
            wildcard.getSuperType().ifPresent(bound -> collect(bound, kind, argumentKind, out));
        } else if (type instanceof UnionType union) {
            union.getElements().forEach(element -> collect(element, kind, argumentKind, out));
        } else if (type instanceof IntersectionType intersection) {
            intersection.getElements().forEach(element -> collect(element, kind, argumentKind, out));
        }
        // Primitive, void, var and an implicit lambda parameter's unknown type name nothing.
    }

    /** The type arguments of {@code type} and of every type in its scope ({@code Outer<A>.Inner<B>}). */
    private static void typeArguments(ClassOrInterfaceType type, String kind, List<TypeSite> out) {
        for (ClassOrInterfaceType current = type; current != null; current = current.getScope().orElse(null)) {
            current.getTypeArguments().ifPresent(args -> args.forEach(arg -> collect(arg, kind, kind, out)));
        }
    }
}
