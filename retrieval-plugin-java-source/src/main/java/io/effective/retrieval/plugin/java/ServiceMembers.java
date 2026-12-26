package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.Type;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.*;
import java.util.*;
import java.util.function.Predicate;

/** Conservative source facts, never symbol solving against an external classpath. */
record ServiceMembers(CompilationUnit unit,Predicate<String> exists) {
    static Optional<Member> inspect(Artifact a,String source,Predicate<String> exists) {
        return inspect(a,source,exists,true);
    }
    static Optional<Member> inspect(Artifact a,String source,Predicate<String> exists,boolean resolveSignature) {
        var m=new JavaInvocation().method(a,source);
        if (m==null || m.isStatic() || m.isPrivate() || !m.getTypeParameters().isEmpty()
                || !(m.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration type)
                || !type.getTypeParameters().isEmpty() || !type.isTopLevelType()) return Optional.empty();
        var unit=m.findCompilationUnit().orElseThrow();
        if (unit.getTypes().size()!=1) return Optional.empty();
        var types=new ServiceMembers(unit,exists);
        var signature=new ArrayList<String>();
        if (resolveSignature) for (var param:m.getParameters()) {
            String id=types.parameter(param.getType());
            if (param.isVarArgs() || id==null) return Optional.empty();
            signature.add(id);
        }
        List<Marker> annotations=new ArrayList<>();
        for(var a1:type.getAnnotations()) {
            String name=a1.getNameAsString();
            if (!name.contains(".")) name=types.singleImport(name);
            if (name!=null) annotations.add(new Marker(name,a1.getBegin().orElseThrow().line));
        }
        boolean concrete=!type.isInterface() && !type.isAbstract() && !m.isAbstract() && m.getBody().isPresent();
        return Optional.of(new Member(signature,concrete,annotations,concrete?types.uses(type,m,source,!resolveSignature):List.of()));
    }
    private String singleImport(String name) {
        var imports=unit.getImports().stream().filter(i->!i.isAsterisk() && i.getName().getIdentifier().equals(name)).toList();
        return imports.size()==1 && !imports.getFirst().isStatic()?imports.getFirst().getNameAsString():null;
    }
    // Arrays belong in signatures only. Never peel a receiver field into its component.
    private String parameter(Type type) {
        if (!type.isArrayType()) return resolve(type);
        int rank=0;
        while (type.isArrayType()) {
            if (++rank>255 || !type.getAnnotations().isEmpty()) return null;
            type=type.asArrayType().getComponentType();
        }
        if (!type.getAnnotations().isEmpty() || !type.isPrimitiveType() &&
                (!type.isClassOrInterfaceType() || type.asClassOrInterfaceType().getScope().isPresent()
                        || type.asClassOrInterfaceType().getTypeArguments().isPresent())) return null;
        String leaf=resolve(type);
        return leaf==null?null:leaf+"[]".repeat(rank);
    }

    String resolve(Type type) {
        if (type.isPrimitiveType()) return type.asString();
        return resolveName(type.asString());
    }
    String resolveName(String name) {
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*") || unit.getPackageDeclaration().isEmpty()
                || unit.findAll(TypeDeclaration.class).size()>1) return null;
        String imported=singleImport(name);
        if (imported!=null) return imported;
        return samePackage(name);
    }
    private String samePackage(String name) {
        if (unit.getImports().stream().anyMatch(i->i.isAsterisk() || i.getName().getIdentifier().equals(name))) return null;
        String fq=unit.getPackageDeclaration().get().getNameAsString()+"."+name;
        long count=List.of("java.interface","java.class","java.record","java.enum").stream()
                .filter(k->exists.test(k+":"+fq)).count();
        if (Set.of("String","Integer","Long","Boolean","Short","Byte","Double","Float","Character").contains(name))
            return count==0?"java.lang."+name:null;
        return count==1?fq:null;
    }
    // Only a direct receiver can use this exception. Signatures and generic bindings stay strict.
    private String recordReceiver(ClassOrInterfaceDeclaration owner,String field,Type type) {
        String name=type.asString();
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*") || unit.getPackageDeclaration().isEmpty()
                || !owner.getExtendedTypes().isEmpty() || !owner.getImplementedTypes().isEmpty()) return null;
        var names=new HashSet<String>();
        names.add(owner.getNameAsString());
        names.add(name);
        names.add(field);
        boolean record=false;
        for (var other:unit.findAll(TypeDeclaration.class)) {
            if (other==owner) continue;
            if (!(other instanceof RecordDeclaration) || other.getParentNode().orElse(null)!=owner
                    || !names.add(other.getNameAsString())) return null;
            record=true;
        }
        if (!record) return null;
        String id=samePackage(name);
        return id!=null && id.equals(unit.getPackageDeclaration().get().getNameAsString()+"."+name) ? id : null;
    }

    private List<Use> uses(ClassOrInterfaceDeclaration owner,MethodDeclaration m,String source,boolean receiverOnly) {
        var uses=new ArrayList<Use>();
        var calls=m.findAll(MethodCallExpr.class);
        record Site(int line,String name) {}
        var count=new HashMap<Site,Integer>();
        for(var call:calls) count.merge(new Site(call.getName().getBegin().orElseThrow().line,call.getNameAsString()),1,Integer::sum);
        var shadow=new HashSet<String>();
        m.findAll(VariableDeclarator.class).forEach(n->shadow.add(n.getNameAsString()));
        m.findAll(Parameter.class).forEach(n->shadow.add(n.getNameAsString()));
        m.findAll(TypePatternExpr.class).forEach(n->shadow.add(n.getNameAsString()));
        var lines=source.split("\n",-1);
        for(var call:calls) {
            var pos=call.getName().getBegin().orElseThrow();
            if (call.getBegin().get().line!=pos.line
                    || call.findAncestor(LambdaExpr.class).isPresent() || call.findAncestor(ObjectCreationExpr.class)
                    .filter(x->x.getAnonymousClassBody().isPresent()).isPresent()
                    || call.findAncestor(MethodDeclaration.class).orElse(null)!=m) continue;
            Expression scope=call.getScope().orElse(null);
            String name;
            if (scope instanceof NameExpr n && !shadow.contains(n.getNameAsString())) name=n.getNameAsString();
            else if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr t && t.getTypeName().isEmpty())
                name=f.getNameAsString();
            else continue;
            var fields=owner.getFields().stream().flatMap(f->f.getVariables().stream())
                    .filter(v->name.equals(v.getNameAsString())).toList();
            if (fields.size()!=1) continue;
            var field=fields.getFirst();
            String id=resolve(field.getType());
            if (id==null && receiverOnly) id=recordReceiver(owner,name,field.getType());
            if (id!=null) uses.add(new Use(name,id,field.getName().getBegin().get().line,call.getNameAsString(),pos.line,
                    lines[pos.line-1].codePointCount(0,pos.column-1)+1,count.get(new Site(pos.line,call.getNameAsString()))!=1));
        }
        var repeated=new HashMap<Site,Integer>();
        for (var use:uses) repeated.merge(new Site(use.line(),use.field()),1,Integer::sum);
        uses.replaceAll(u->repeated.get(new Site(u.line(),u.field()))>1?
                new Use(u.field(),u.type(),u.declaration(),u.operation(),u.line(),u.column(),true):u);
        return uses;
    }
}
