package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import java.util.*;

/** Direct source calls only. Never choose between overlapping proof ranges by incoming order. */
final class JavaInvocation implements InvocationProvider {
    private static final String JAVA="java-source";
    private static final Set<Confidence> STRONG=Set.of(Confidence.EXACT,Confidence.INFERRED);
    private static final List<String> BYTECODE=Arrays.asList("bytecode-confirmed","bytecode-minted");
    private String previous;
    private com.github.javaparser.ast.CompilationUnit unit;
    private String[] lines;
    private com.github.javaparser.ast.CompilationUnit raw;
    @Override public Set<String> annotationNames(Artifact a,String source) {
        var m=method(a,source);
        if (m==null) return Set.of();
        var names=new HashSet<String>();
        for (var annotation:m.getAnnotations()) {
            String name=annotation.getNameAsString();
            if (name.contains(".")) {
                String prefix = name.substring(0, name.indexOf('.'));
                if (unit.getImports().stream().noneMatch(i -> !i.isAsterisk()
                        && i.getName().getIdentifier().equals(prefix)) && annotationVisible(m, prefix, true))
                    names.add(name);
            } else {
                var imports=unit.getImports().stream().filter(i->!i.isAsterisk()
                        && i.getName().getIdentifier().equals(name)).toList();
                if (imports.size()==1 && !imports.getFirst().isStatic() && annotationVisible(m, name, false))
                    names.add(imports.getFirst().getNameAsString());
            }
        }
        return Set.copyOf(names);
    }

    private boolean annotationVisible(MethodDeclaration method, String name, boolean qualified) {
        if (unit.getTypes().stream().anyMatch(t -> t.getNameAsString().equals(name))
                || method.getTypeParameters().stream().anyMatch(p -> p.getNameAsString().equals(name))) return false;
        var scope = method.getParentNode().orElse(null);
        boolean nested = scope instanceof TypeDeclaration<?> owner && owner.isNestedType();
        while (scope instanceof TypeDeclaration<?> type) {
            if (type.getMembers().stream().anyMatch(m -> m instanceof TypeDeclaration<?> t
                    && t.getNameAsString().equals(name))) return false;
            if (type instanceof ClassOrInterfaceDeclaration c
                    && (c.getTypeParameters().stream().anyMatch(p -> p.getNameAsString().equals(name))
                        || qualified && io.effective.retrieval.javaparse.JavaAnnotationScope.inheritedPrefix(c, name)
                        || !qualified && nested && (!c.getExtendedTypes().isEmpty() || !c.getImplementedTypes().isEmpty()))) return false;
            scope = type.getParentNode().orElse(null);
        }
        return scope == unit;
    }

    MethodDeclaration method(Artifact a,String source) {
        if (source==null || !"java.method".equals(a.kind()) || !a.id().equals("java.method:"+a.qualifiedName())
                || !JAVA.equals(a.producer()) || !"artifacts-1".equals(a.generationId())) return null;
        var e=a.evidence().getFirst();
        if (!JAVA.equals(e.producer()) || !Objects.equals(a.sourceLocation(),e.sourcePath())
                || e.lineStart()==null || e.lineEnd()==null || a.evidence().stream().anyMatch(other ->
                !Objects.equals(other.lineStart(),e.lineStart()) || !Objects.equals(other.lineEnd(),e.lineEnd())
                || !JAVA.equals(other.producer()) || !Objects.equals(other.sourcePath(),e.sourcePath()))) return null;
        if (previous!=source) {
            unit=JavaDeclarationAnchor.parse(source);
            raw=source.contains("\\u")?JavaDeclarationAnchor.parse(source,false):unit;
            previous=source;
            lines=source.split("\n",-1);
        }
        var m=JavaDeclarationAnchor.find(unit,a.id(),e.lineStart(),source);
        return m!=null && m.getNameAsString().equals(a.name()) && m.getEnd().orElseThrow().line==e.lineEnd()?m:null;
    }
    public int methodLine(Artifact a,String source) {
        var m=method(a,source);
        return m==null?0:m.getName().getBegin().orElseThrow().line;
    }

    @Override public TestRole testRole(Artifact caller,String source,Artifact target,Token at,boolean checked) {
        var m=method(caller,source);
        if (m==null || raw!=unit || m.getBody().isEmpty()) return TestRole.UNKNOWN;
        for(var call:m.getBody().get().findAll(MethodCallExpr.class)) {
            if (!target.name().equals(call.getNameAsString()) || !enclosed(call,m)) continue;
            var pos=call.getName().getBegin().orElseThrow();
            if (pos.line==at.line() && token(at.evidenceIndex(),call).equals(at))
                return new TestInvocation(unit,m,target.qualifiedName().split("#",2)[0]).classify(call,checked);
        }
        return TestRole.UNKNOWN;
    }

    private static boolean direct(Artifact caller,Artifact target,Link edge) {
        var f=edge.fields();
        if (!edge.type().equals("calls") || !edge.sourceId().equals(caller.id()) || !edge.targetId().equals(target.id())
                || !JAVA.equals(edge.producer()) || !STRONG.contains(edge.confidence())
                || !"method".equals(f.get("callKind")) || !"direct".equals(f.get("invocationForm"))
                || !"must".equals(f.get("targetResolution")) || !Objects.equals(caller.sourceLocation(),f.get("sourcePath")))
            return false;
        var lane=f.get("targetPrecision");
        var strategy=f.get("resolutionStrategy");
        if (BYTECODE.contains(lane) || BYTECODE.contains(strategy))
            return BYTECODE.contains(lane) && lane.equals(strategy) && Integer.valueOf(0).equals(f.get("candidateCount"))
                    && List.of().equals(f.get("candidateIds")) && edge.confidence()==("bytecode-confirmed".equals(lane)
                    ? Confidence.EXACT : Confidence.INFERRED);
        return Integer.valueOf(1).equals(f.get("candidateCount")) && List.of(target.id()).equals(f.get("candidateIds"));
    }

    private record Span(int first,int last) {}
    public List<Token> invocations(Artifact caller,String source,Artifact target,Link edge) {
        if (!direct(caller,target,edge)) return List.of();
        var method=method(caller,source);
        if (method==null || method.getBody().isEmpty()) return List.of();
        var calls=locations(method,target.name());
        if (raw!=unit) {
            // The stored edge came from raw extraction. Translation must preserve each candidate token.
            var original=JavaDeclarationAnchor.find(raw,caller.id(),caller.evidence().getFirst().lineStart(),source);
            if (original==null || original.getBody().isEmpty()) return List.of();
            var extracted=locations(original,target.name());
            calls.entrySet().removeIf(row->!positions(row.getValue()).equals(positions(extracted.getOrDefault(row.getKey(),List.of()))));
        }
        var groups=new LinkedHashMap<Span,List<Integer>>();
        for(int i=0;i<edge.evidence().size();i++) {
            var e=edge.evidence().get(i);
            if (JAVA.equals(e.producer()) && e.precision()==EvidencePrecision.EXACT_RANGE && STRONG.contains(e.confidence())
                    && caller.sourceLocation().equals(e.sourcePath()) && e.lineStart()!=null && e.lineEnd()!=null)
                groups.computeIfAbsent(new Span(e.lineStart(),e.lineEnd()),k->new ArrayList<>()).add(i);
        }
        var out=new ArrayList<Token>();
        groups.forEach((span,indexes)->{
            var matches=calls.get(span);
            if (matches==null || matches.stream().anyMatch(c->!enclosed(c,method))) return;
            if (matches.size()==1) {
                for(int i:indexes) out.add(token(i,matches.getFirst()));
            } else if (span.first==span.last && matches.size()==indexes.size() && matches.size()<=64
                    && target.id().endsWith("()") && edge.confidence()==Confidence.INFERRED
                    && "exact-member".equals(edge.fields().get("targetPrecision"))
                    && "exact-member".equals(edge.fields().get("resolutionStrategy")))
                out.addAll(pair(matches,edge,indexes,lines[span.first-1]));
        });
        return out;
    }
    private static boolean enclosed(MethodCallExpr call,MethodDeclaration method) {
        for (var node=call.getParentNode().orElse(null);node!=null;node=node.getParentNode().orElse(null)) {
            if (node instanceof com.github.javaparser.ast.body.BodyDeclaration<?>) return node==method;
        }
        return false;
    }
    private static List<com.github.javaparser.Position> positions(List<MethodCallExpr> calls) {
        return calls.stream().map(c->c.getName().getBegin().orElseThrow()).toList();
    }
    private static Map<Span,List<MethodCallExpr>> locations(MethodDeclaration method,String name) {
        var calls=new HashMap<Span,List<MethodCallExpr>>();
        for (var call:method.getBody().orElseThrow().findAll(MethodCallExpr.class)) {
            if (!name.equals(call.getNameAsString())) continue;
            var r=call.getRange().orElseThrow();
            calls.computeIfAbsent(new Span(r.begin.line,r.end.line),k->new ArrayList<>()).add(call);
        }
        return calls;
    }
    @Override public List<Observation> recover(Map<Artifact,String> callers,Map<Artifact,String> targets,
                                               java.util.function.Predicate<String> indexed) {
        return new SourceRecovery(this,indexed).recover(callers,targets);
    }

    Token token(int index,MethodCallExpr call) {
        var p=call.getName().getBegin().orElseThrow();
        String line=lines[p.line-1];
        if (!line.startsWith(call.getNameAsString(),p.column-1)) throw new IllegalArgumentException("unconfirmed_column");
        return new Token(index,p.line,1+line.codePointCount(0,p.column-1));
    }
    private static boolean simpleReceiver(MethodCallExpr call) {
        var scope = call.getScope().orElse(null);
        if (scope == null) return false;
        if (scope.isNameExpr()) return true;
        return scope.isFieldAccessExpr() && scope.asFieldAccessExpr().getScope().isThisExpr()
                && scope.asFieldAccessExpr().getScope().asThisExpr().getTypeName().isEmpty()
                && call.findAncestor(ClassOrInterfaceDeclaration.class).filter(c -> !c.getExtendedTypes().isEmpty()).isPresent();
    }

    private List<Token> pair(List<MethodCallExpr> calls,Link edge,List<Integer> indexes,String line) {
        if (line.length()>16384 || line.contains("\\u")) return List.of();
        var byExpression=new HashMap<String,MethodCallExpr>();
        for (var call:calls) {
            var range=call.getRange().orElseThrow();
            var value=line.substring(range.begin.column-1,range.end.column);
            if (value.length()>256 || !value.matches("[a-zA-Z_$][a-zA-Z0-9_$]*\\.[^()]+\\(\\)")
                    || !simpleReceiver(call) || !value.equals(call.toString())
                    || byExpression.put(value,call)!=null) return List.of();
        }
        var tokens=new ArrayList<Token>();
        for (int index:indexes) {
            var e=edge.evidence().get(index);
            var expr=byExpression.remove(e.snippet());
            if (expr==null || e.confidence()!=Confidence.INFERRED) return List.of();
            tokens.add(token(index,expr));
        }
        return tokens;
    }
}
