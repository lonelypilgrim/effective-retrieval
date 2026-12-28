package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.type.TypeParameter;
import io.effective.retrieval.core.api.plugin.InvocationProvider.TestRole;
import java.util.*;
import static io.effective.retrieval.core.api.plugin.InvocationProvider.TestRole.*;

/** Lexical proof only. Unsupported scopes or competing bindings cannot nominate an exercise. */
record TestInvocation(CompilationUnit unit,MethodDeclaration method,String owner) {
    private static final Set<String> INTERCEPTORS=Set.of("mockConstruction","mockConstructionWithAnswer");
    private static final String MOCKITO="org.mockito.Mockito";
    private static final String JUPITER="org.junit.jupiter.api.";

    TestRole classify(MethodCallExpr call,boolean checked) {
        if (!(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration type)
                || !type.isTopLevelType() || !type.getExtendedTypes().isEmpty() || !type.getImplementedTypes().isEmpty())
            return UNKNOWN;
        if (call.getParentNode().orElse(null) instanceof MethodCallExpr outer && outer.getArguments().size()==1
                && outer.getArgument(0)==call && api(outer,"when")) return STUB;
        var scope=call.getScope().orElse(null);
        if (scope instanceof MethodCallExpr verify && api(verify,"verify")
                && verify.getArguments().size()>=1 && verify.getArguments().size()<=2) return INTERACTION;
        var receiver=receiver(scope,call,type);
        if (receiver==ANNOTATION || receiver==FACTORY) return receiver;
        if (method.getAnnotations().isEmpty()) return checked?UNKNOWN:HELPER;
        if (method.getAnnotations().size()!=1 || !method.getTypeParameters().isEmpty()
                || method.getAnnotation(0) instanceof SingleMemberAnnotationExpr
                || method.getAnnotation(0) instanceof NormalAnnotationExpr a && !a.getPairs().isEmpty()) return UNKNOWN;
        String annotation=method.getAnnotation(0).getNameAsString();
        for(String lifecycle:List.of("BeforeEach","BeforeAll","AfterEach","AfterAll"))
            if (origin(annotation,JUPITER+lifecycle)) return SETUP;
        if (!checked || !origin(annotation,JUPITER+"Test") || method.isStatic() || method.isPrivate()
                || !method.getType().isVoidType() || !method.getParameters().isEmpty()
                || !(call.getParentNode().orElse(null) instanceof ExpressionStmt stmt)
                || stmt.getParentNode().orElse(null)!=method.getBody().orElseThrow()) return UNKNOWN;
        // An explicit construction interceptor in this test class can change what new returns.
        if (receiver==EXERCISE && (!type.findAll(MethodCallExpr.class,c->
                INTERCEPTORS.contains(c.getNameAsString())).isEmpty()
                || !type.findAll(MethodReferenceExpr.class,r->INTERCEPTORS.contains(r.getIdentifier())).isEmpty()
                || !type.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class,
                        t->t.getNameAsString().equals("MockedConstruction")).isEmpty())) return UNKNOWN;
        return receiver;
    }

    private boolean factory(Expression expr) {
        return expr instanceof MethodCallExpr mock && api(mock,"mock") && !mock.getArguments().isEmpty()
                && mock.getArgument(0) instanceof ClassExpr;
    }

    private TestRole receiver(Expression scope,MethodCallExpr call,ClassOrInterfaceDeclaration type) {
        if (factory(scope)) return FACTORY;
        if (scope instanceof ObjectCreationExpr created) return constructed(created)?EXERCISE:UNKNOWN;
        boolean explicit=scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr t && t.getTypeName().isEmpty();
        if (!explicit && !(scope instanceof NameExpr)) return UNKNOWN;
        String name=explicit?scope.asFieldAccessExpr().getNameAsString():scope.asNameExpr().getNameAsString();
        if (parameter(name)) return UNKNOWN;
        var variables=method.findAll(VariableDeclarator.class,v->v.getNameAsString().equals(name));
        for(var field:type.getFields()) for(var v:field.getVariables()) if (v.getNameAsString().equals(name)) variables.add(v);
        if (variables.size()!=1) return UNKNOWN;
        var variable=variables.getFirst();
        var declaration=variable.getParentNode().orElse(null);
        var init=variable.getInitializer().orElse(null);
        boolean field=declaration instanceof FieldDeclaration;
        Node search=method;
        if (field) search=type;
        if (search.findAll(AssignExpr.class).stream().anyMatch(a->
                a.getTarget().findAll(SimpleName.class).stream().anyMatch(n->n.asString().equals(name)))) return UNKNOWN;
        if (declaration instanceof FieldDeclaration f) {
            if (f.getAnnotations().size()==1 && init==null && origin(f.getAnnotation(0).getNameAsString(),"org.mockito.Mock"))
                return ANNOTATION;
            if (!f.getAnnotations().isEmpty()) return UNKNOWN;
        } else if (explicit || !(declaration instanceof VariableDeclarationExpr local) || !local.getAnnotations().isEmpty()
                || !(local.getParentNode().orElse(null) instanceof ExpressionStmt stmt)
                || stmt.getParentNode().orElse(null)!=method.getBody().orElseThrow()
                || !stmt.getEnd().orElseThrow().isBefore(call.getBegin().orElseThrow())) return UNKNOWN;
        if (factory(init)) return FACTORY;
        if (field || !(init instanceof ObjectCreationExpr created) || !constructed(created)
                || !variable.getType().isVarType() && !matchesOwner(variable.getType().asString())) return UNKNOWN;
        // Do not follow aliases, escapes into wrappers (including spy), or mutations.
        for(var use:method.findAll(NameExpr.class,n->n.getNameAsString().equals(name)))
            if (!(use.getParentNode().orElse(null) instanceof MethodCallExpr c) || c.getScope().orElse(null)!=use)
                return UNKNOWN;
        return EXERCISE;
    }

    private boolean constructed(ObjectCreationExpr created) {
        return created.getAnonymousClassBody().isEmpty() && created.getScope().isEmpty()
                && created.getType().getAnnotations().isEmpty() && matchesOwner(created.getType().getNameWithScope());
    }

    private boolean matchesOwner(String text) {
        if (origin(text,owner)) return true;
        return !text.contains(".") && clear(text) && imports(text).isEmpty()
                && unit.getPackageDeclaration().map(p->p.getNameAsString()+".").orElse("").concat(text).equals(owner)
                && unit.getImports().stream().noneMatch(ImportDeclaration::isAsterisk);
    }

    private boolean api(MethodCallExpr call,String name) {
        if (!call.getNameAsString().equals(name)) return false;
        if (call.getScope().isPresent()) {
            Expression scope=call.getScope().get();
            if (scope instanceof NameExpr n) return origin(n.getNameAsString(),MOCKITO);
            return scope instanceof FieldAccessExpr f && f.getNameAsString().equals("Mockito")
                    && f.getScope() instanceof FieldAccessExpr pkg && pkg.getNameAsString().equals("mockito")
                    && pkg.getScope() instanceof NameExpr root && root.getNameAsString().equals("org")
                    && origin(MOCKITO,MOCKITO);
        }
        if (unit.getImports().stream().anyMatch(i->i.isStatic() && i.isAsterisk())) return false;
        var matches=imports(name);
        return matches.size()==1 && matches.getFirst().isStatic()
                && matches.getFirst().getNameAsString().equals(MOCKITO+"."+name)
                && unit.findAll(MethodDeclaration.class,m->m.getNameAsString().equals(name)).isEmpty();
    }

    private boolean origin(String text,String expected) {
        String first=text.split("\\.",2)[0];
        if (!clear(first)) return false;
        var matches=imports(first);
        if (text.contains(".")) return expected.equals(text) && matches.isEmpty();
        return matches.size()==1 && !matches.getFirst().isStatic() && matches.getFirst().getNameAsString().equals(expected);
    }

    private List<ImportDeclaration> imports(String name) {
        return unit.getImports().stream().filter(i->!i.isAsterisk() && i.getName().getIdentifier().equals(name)).toList();
    }

    private boolean parameter(String name) {
        return !method.findAll(Parameter.class,p->p.getNameAsString().equals(name)).isEmpty()
                || !method.findAll(TypePatternExpr.class,p->p.getNameAsString().equals(name)).isEmpty();
    }

    private boolean clear(String name) {
        return !parameter(name) && unit.findAll(TypeDeclaration.class,t->t.getNameAsString().equals(name)).isEmpty()
                && unit.findAll(TypeParameter.class,t->t.getNameAsString().equals(name)).isEmpty()
                && unit.findAll(VariableDeclarator.class,v->v.getNameAsString().equals(name)).isEmpty();
    }
}
