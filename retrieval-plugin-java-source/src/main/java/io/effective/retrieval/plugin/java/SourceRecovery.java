package io.effective.retrieval.plugin.java;

import com.github.javaparser.GeneratedJavaParserTokenManager;
import com.github.javaparser.Providers;
import com.github.javaparser.SimpleCharStream;
import com.github.javaparser.Token;
import com.github.javaparser.TokenMgrException;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.*;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Observation;
import java.util.*;
import java.util.function.Predicate;

/** Request-local declaration checks. Never pair expressions with graph evidence. */
record SourceRecovery(JavaInvocation parser,Predicate<String> indexed) {
    private record Target(Artifact method,boolean visible,String pkg) {}
    List<Observation> recover(Map<Artifact,String> callers,Map<Artifact,String> targets) {
        var selected=new HashMap<String,Target>();
        targets.forEach((a,text)->{
            var m=checked(a,text,false);
            if (m==null || m.isPrivate() || m.isProtected() || !m.getType().isVoidType()
                    || !m.getParameters().isEmpty()) return;
            var owner=(ClassOrInterfaceDeclaration)m.getParentNode().orElseThrow();
            if (!owner.isInterface() && (!m.isPublic() || m.getBody().isEmpty() || m.isAbstract())) return;
            String type=a.qualifiedName().split("#",2)[0];
            for(String kind:List.of("java.class","java.interface","java.enum","java.annotation","java.record"))
                if (indexed.test(kind+":"+type)!=kind.equals(owner.isInterface()?"java.interface":"java.class")) return;
            String pkg=owner.findCompilationUnit().orElseThrow().getPackageDeclaration().map(p->p.getNameAsString()).orElse("");
            if (selected.put(type,new Target(a,owner.isPublic(),pkg))!=null) throw new IllegalArgumentException("duplicate_target");
        });
        var result=new ArrayList<Observation>();
        callers.forEach((a,text)->{
            var m=checked(a,text,true);
            if (m!=null && m.getBody().isPresent()) collect(a,m,selected,result);
        });
        return result;
    }

    private static void checkTokens(String text) {
        if (text==null) throw new IllegalArgumentException("invalid_method");
        var lexer=new GeneratedJavaParserTokenManager(new SimpleCharStream(Providers.provider(text))) {
            private int remaining=65536;
            // Charge special tokens before getNextToken can accumulate them, including the run before EOF.
            @Override protected Token jjFillToken() {
                if (--remaining<0) throw new IllegalArgumentException("token_limit");
                return super.jjFillToken();
            }
        };
        lexer.setStoreTokens(false);
        lexer.setYieldSupported();
        try {
            while (lexer.getNextToken().kind!=GeneratedJavaParserTokenManager.EOF) {}
        } catch (TokenMgrException invalid) {
            throw new IllegalArgumentException("invalid_method");
        }
    }

    private MethodDeclaration checked(Artifact a,String text,boolean caller) {
        checkTokens(text);
        if (text.contains("\\u")) {
            String translated=JavaUnicodeSource.translate(text);
            if (!text.equals(translated)) checkTokens(translated);
        }
        var method=parser.method(a,text);
        if (method==null) throw new IllegalArgumentException("invalid_method");
        var unit=method.findCompilationUnit().orElseThrow();
        if (method.getParentNode().orElse(null) instanceof TypeDeclaration<?> type && type.isTopLevelType()
                && unit.getTypes().stream().filter(t->t.getNameAsString().equals(type.getNameAsString())).count()!=1)
            throw new IllegalArgumentException("duplicate_owner");
        if (caller && method.getBody().isPresent() && method.getBody().get().stream()
                .filter(MethodCallExpr.class::isInstance).limit(129).count()>128)
            throw new IllegalArgumentException("invocation_limit");
        if (text.contains("\\u") || method.isStatic() || !method.getTypeParameters().isEmpty()
                || !(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner)
                || !owner.isTopLevelType() || owner.isAbstract() && !owner.isInterface()
                || !owner.getTypeParameters().isEmpty() || !owner.getExtendedTypes().isEmpty()
                || owner.getMethodsByName(a.name()).size()!=1 || unit.findAll(TypeDeclaration.class).size()!=1
                || unit.getImports().stream().anyMatch(i->i.isAsterisk())) return null;
        return method;
    }

    private void collect(Artifact caller,MethodDeclaration m,Map<String,Target> selected,List<Observation> result) {
        var owner=(ClassOrInterfaceDeclaration)m.getParentNode().orElseThrow();
        if (owner.isInterface() || !owner.getImplementedTypes().isEmpty()) return;
        var types=new ServiceMembers(m.findCompilationUnit().orElseThrow(),indexed);
        var bindings=new HashMap<String,Type>();
        var shadow=new HashSet<String>();
        var fields=new HashSet<String>();
        for(var field:owner.getFields()) for(var v:field.getVariables()) {
            String name=v.getNameAsString();
            if (field.isStatic() || !fields.add(name)) shadow.add(name);
            bindings.put(name,v.getType());
        }
        for(var p:m.getParameters())
            if (p.isVarArgs() || bindings.put(p.getNameAsString(),p.getType())!=null) shadow.add(p.getNameAsString());
        var body=m.getBody().orElseThrow();
        body.findAll(VariableDeclarator.class).forEach(v->shadow.add(v.getNameAsString()));
        body.findAll(Parameter.class).forEach(p->shadow.add(p.getNameAsString()));
        body.findAll(TypePatternExpr.class).forEach(p->shadow.add(p.getNameAsString()));
        for(var nodes=body.stream().iterator();nodes.hasNext();) {
            if (!(nodes.next() instanceof MethodCallExpr call)) continue;
            if (!call.getArguments().isEmpty() || call.getTypeArguments().isPresent()
                    || call.findAncestor(LambdaExpr.class).isPresent()
                    || call.findAncestor(BodyDeclaration.class).orElse(null)!=m) continue;
            var scope=call.getScope().orElse(null);
            String name;
            if (scope instanceof NameExpr n) name=n.getNameAsString();
            else if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr t
                    && t.getTypeName().isEmpty() && fields.contains(f.getNameAsString())) name=f.getNameAsString();
            else continue;
            if (shadow.contains(name) || !(bindings.get(name) instanceof ClassOrInterfaceType type)
                    || type.getScope().isPresent() || type.getTypeArguments().isPresent()
                    || !type.getAnnotations().isEmpty() || type.getNameAsString().equals(owner.getNameAsString())) continue;
            var target=selected.get(types.resolve(type));
            if (target!=null && target.method().name().equals(call.getNameAsString())
                    && (target.visible() || types.unit().getPackageDeclaration().orElseThrow().getNameAsString().equals(target.pkg())))
                result.add(new Observation(caller,target.method(),parser.token(-1,call)));
        }
    }
}
