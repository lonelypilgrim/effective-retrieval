package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.*;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.*;
import java.util.*;
import java.util.function.Predicate;

/** Single-level, positional generic substitution. Reject unsupported shapes without guessing dispatch. */
record GenericBinding(ClassOrInterfaceDeclaration type,ServiceMembers names) {
    private static void check(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }
    private static <T> T one(List<T> list) {
        check(list.size()==1);
        return list.getFirst();
    }
    private static int line(Node n) { return n.getBegin().orElseThrow().line; }
    private static GenericBinding read(TypeSource input,boolean api,int arity,Predicate<String> exists) {
        var unit=JavaDeclarationAnchor.parse(input.source());
        check(unit!=null && one(unit.getTypes()) instanceof ClassOrInterfaceDeclaration);
        var t=unit.getType(0).asClassOrInterfaceDeclaration();
        check(t.isInterface()==api && t.getFullyQualifiedName().orElse("").equals(input.name())
                && t.getTypeParameters().size()==arity && (api || t.isAbstract()==(arity==2)));
        return new GenericBinding(t,new ServiceMembers(unit,exists));
    }
    private String simple(Type t) {
        String value=names.resolve(t);
        check(value!=null && t.isClassOrInterfaceType());
        return value;
    }
    private String raw(ClassOrInterfaceType t) {
        check(t.getScope().isEmpty());
        var id=names.resolveName(t.getNameAsString());
        check(id!=null);
        return id;
    }
    private List<String> parameters() {
        return type.getTypeParameters().stream().map(t->t.getNameAsString()).toList();
    }
    private List<String> concrete(String parent) {
        var t=one(type.getExtendedTypes());
        check(parent.equals(raw(t)));
        var args=t.getTypeArguments().orElseThrow();
        check(args.size()==2);
        return args.stream().map(this::simple).toList();
    }
    private MethodDeclaration method(String name,boolean api) {
        var m=one(type.getMethodsByName(name));
        check(!m.isStatic() && !m.isPrivate() && m.getTypeParameters().isEmpty() && !one(m.getParameters()).isVarArgs()
                && (api ? m.getBody().isEmpty() : m.isPublic() && m.getBody().isPresent()));
        return m;
    }
    private ConstructorDeclaration constructor() {
        var ctor=one(type.getConstructors());
        check(ctor.getTypeParameters().isEmpty() && !one(ctor.getParameters()).isVarArgs());
        return ctor;
    }
    private static boolean ref(Expression e,String name) {
        return e instanceof NameExpr n && n.getNameAsString().equals(name);
    }
    private static MethodCallExpr operation(MethodDeclaration m,String field) {
        var s=one(m.getBody().orElseThrow().getStatements());
        var expr=s instanceof ReturnStmt r?r.getExpression().orElseThrow():s.asExpressionStmt().getExpression();
        var call=expr.asMethodCallExpr();
        var param=m.getParameter(0).getNameAsString();
        check(!param.equals(field) && ref(call.getScope().orElseThrow(),field) && ref(one(call.getArguments()),param));
        return call;
    }
    static boolean accepts(Binding b,TypeSource repo,Predicate<String> exists) {
        try {
            return b.repository().equals(repo.name()) && read(repo,true,0,exists).concrete(b.marker())
                    .equals(List.of(b.entity(),b.key()));
        } catch (IllegalArgumentException | IllegalStateException | NoSuchElementException unsupported) {
            return false;
        }
    }
    private static Expression target(AssignExpr assign) {
        Expression x=assign.getTarget();
        while (x instanceof EnclosedExpr enclosed) x=enclosed.getInner();
        return x;
    }
    static Optional<Binding> bind(String name,TypeSource port,TypeSource contract,TypeSource impl,TypeSource base,
                                  Optional<TypeSource> ancestor,Predicate<String> exists) {
        try {
            var p=read(port,true,0,exists);
            var c=read(contract,true,2,exists);
            var i=read(impl,false,0,exists);
            var b=read(base,false,2,exists);
            check(b.type.getExtendedTypes().isEmpty());
            if (!c.type.getExtendedTypes().isEmpty()) {
                var extra=ancestor.orElseThrow();
                check(extra.name().equals(c.simple(one(c.type.getExtendedTypes()))));
                var marker=read(extra,true,0,exists).type;
                check(marker.getExtendedTypes().isEmpty() && marker.getMethods().isEmpty());
            } else check(ancestor.isEmpty());
            var args=p.concrete(contract.name());
            var parent=one(b.type.getImplementedTypes());
            check(p.type.getMethodsByName(name).isEmpty() && args.equals(i.concrete(base.name()))
                    && port.name().equals(i.simple(one(i.type.getImplementedTypes())))
                    && contract.name().equals(b.raw(parent))
                    && b.parameters().equals(parent.getTypeArguments().orElseThrow().stream().map(Type::asString).toList()));
            var api=c.method(name,true);
            var inherited=b.method(name,false);
            int pos=c.parameters().indexOf(api.getParameter(0).getType().asString());
            check(pos>=0 && b.parameters().get(pos).equals(inherited.getParameter(0).getType().asString()));
            boolean override=!i.type.getMethodsByName(name).isEmpty();
            var method=override?i.method(name,false):inherited;
            if (override) check(args.get(pos).equals(i.simple(method.getParameter(0).getType())));
            var ctor=i.constructor();
            var pass=ctor.getBody().getStatements().getFirst().orElseThrow().asExplicitConstructorInvocationStmt();
            check(!pass.isThis() && pass.getExpression().isEmpty()
                    && ref(one(pass.getArguments()),ctor.getParameter(0).getNameAsString()));
            var init=b.constructor();
            var input=init.getParameter(0);
            var marker=input.getType().asClassOrInterfaceType();
            check(b.parameters().reversed().equals(marker.getTypeArguments().orElseThrow().stream().map(Type::asString).toList()));
            var assign=one(init.getBody().getStatements().stream().filter(s->s.isExpressionStmt())
                    .map(s->s.asExpressionStmt().getExpression()).filter(Expression::isAssignExpr).map(Expression::asAssignExpr)
                    .filter(a->ref(a.getValue(),input.getNameAsString())).toList());
            var target=assign.getTarget().asFieldAccessExpr();
            var field=target.getNameAsString();
            check(target.getScope() instanceof ThisExpr self && self.getTypeName().isEmpty()
                    && assign.getOperator()==AssignExpr.Operator.ASSIGN && ref(assign.getValue(),input.getNameAsString()));
            check(b.type.findAll(AssignExpr.class).stream().filter(a->a!=assign).map(GenericBinding::target)
                    .noneMatch(x->ref(x,field) || ref(x,input.getNameAsString())
                            || x instanceof FieldAccessExpr f && field.equals(f.getNameAsString())));
            var decl=b.type.getFieldByName(field).orElseThrow();
            var variable=one(decl.getVariables());
            check(decl.isPrivate() && !decl.isStatic() && variable.getInitializer().isEmpty() && marker.equals(variable.getType()));
            var op=override?null:operation(method,field);
            return Optional.of(new Binding(i.simple(ctor.getParameter(0).getType()),b.raw(marker),args.getFirst(),args.getLast(),
                    override,line(pass),line(assign),field,line(variable.getName()),override?"":op.getNameAsString(),
                    override?0:line(op.getName()),line(api.getName()),line(method.getName())));
        } catch (IllegalArgumentException | IllegalStateException | NoSuchElementException unsupported) {
            return Optional.empty();
        }
    }
}
