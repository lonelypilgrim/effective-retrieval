package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.*;
import java.util.*;
import java.util.function.Predicate;

/** Request-local parser. No assignability, inherited methods or erased signatures. */
final class DispatchSyntax implements Dispatch {
    private final JavaInvocation parser=new JavaInvocation();

    public boolean matches(Artifact method,String source,String port,Predicate<String> indexed) {
        var m=parser.method(method,source);
        if (m==null || source.contains("\\u") || m.isStatic() || m.isPrivate() || m.isProtected()
                || !m.getType().isVoidType() || !m.getParameters().isEmpty() || !m.getTypeParameters().isEmpty()
                || !(m.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner)
                || !owner.isTopLevelType() || !owner.getTypeParameters().isEmpty()
                || owner.getMethodsByName(method.name()).size()!=1 || owner.isInterface()!=port.isEmpty()) return false;
        var unit=m.findCompilationUnit().orElseThrow();
        if (unit.findAll(TypeDeclaration.class).size()!=1) return false;
        if (port.isEmpty()) return true;
        if (!m.isPublic() || owner.isAbstract() || m.isAbstract() || m.getBody().isEmpty()
                || unit.getImports().stream().anyMatch(i->i.isAsterisk())) return false;
        var types=new ServiceMembers(unit,indexed);
        return owner.getImplementedTypes().stream().filter(t->port.equals(types.resolve(t))).count()==1;
    }

    public Optional<Receiver> receiver(Artifact caller,String source,String port,String operation,int line,int column,
                                       Predicate<String> indexed) {
        var m=parser.method(caller,source);
        if (m==null || source.contains("\\u") || m.isStatic() || !m.getTypeParameters().isEmpty()
                || !(m.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration type)
                || type.isInterface() || !type.isTopLevelType() || !type.getTypeParameters().isEmpty()
                || !type.getExtendedTypes().isEmpty() || !type.getImplementedTypes().isEmpty()) return Optional.empty();
        var unit=m.findCompilationUnit().orElseThrow();
        if (unit.findAll(TypeDeclaration.class).size()!=1 || unit.getImports().stream().anyMatch(i->i.isAsterisk()))
            return Optional.empty();
        var types=new ServiceMembers(unit,indexed);
        for(var use:types.uses(type,m,source,false)) {
            if (use.line()!=line || use.column()!=column || !operation.equals(use.operation()) || !port.equals(use.type()))
                continue;
            String name=use.field();
            if (!m.findAll(VariableDeclarator.class,v->name.equals(v.getNameAsString())).isEmpty()
                    || !m.findAll(Parameter.class,p->name.equals(p.getNameAsString())).isEmpty()
                    || !m.findAll(TypePatternExpr.class,p->name.equals(p.getNameAsString())).isEmpty()
                    || type.findAll(AssignExpr.class).stream().anyMatch(a->a.getTarget().findAll(SimpleName.class)
                            .stream().anyMatch(n->name.equals(n.asString())))) return Optional.empty();
            var field=type.getFieldByName(name).orElseThrow();
            if (field.isStatic() || field.getVariables().size()!=1 || field.getVariable(0).getInitializer().isPresent()
                    || field.getAnnotations().size()!=2) return Optional.empty();
            String marker=null,annotation=null,value=null;
            for(var a:field.getAnnotations()) {
                String resolved=a.getNameAsString();
                if (!resolved.contains(".")) resolved=types.singleImport(resolved);
                else {
                    String prefix=resolved.substring(0,resolved.indexOf('.'));
                    String local=unit.getPackageDeclaration().map(p->p.getNameAsString()+".").orElse("")+prefix;
                    if (List.of("java.class","java.interface","java.record","java.enum","java.annotation").stream()
                            .anyMatch(kind->indexed.test(kind+":"+local))
                            || prefix.equals(type.getNameAsString()) || unit.getImports().stream()
                            .anyMatch(i->prefix.equals(i.getName().getIdentifier()))) return Optional.empty();
                }
                if (a.isMarkerAnnotationExpr()) marker=resolved;
                if (a instanceof SingleMemberAnnotationExpr single && single.getMemberValue() instanceof StringLiteralExpr s) {
                    annotation=resolved;
                    value=s.getValue();
                }
            }
            if (marker!=null && annotation!=null && value.matches("[A-Za-z0-9_.-]{1,64}"))
                return Optional.of(new Receiver(name,use.declaration(),marker,annotation,value));
        }
        return Optional.empty();
    }
}
