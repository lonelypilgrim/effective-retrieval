package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import io.effective.retrieval.core.api.plugin.StatementProvider;
import static io.effective.retrieval.core.api.plugin.StatementProvider.*;
import java.util.*;

final class JavaInvocationWindow {
    private JavaInvocationWindow() {}
    static Result locate(String id,String text,int start,String query) {
        try {
            if(text.length()>524288 || text.contains("\\u") || text.replace("\r\n","").contains("\r")
                    || text.codePoints().anyMatch(c->c!='\t' && c!='\n' && c!='\r' && !StatementProvider.printable(c)))
                return UNSUPPORTED;
            var method=JavaDeclarationAnchor.find(JavaDeclarationAnchor.parse(text),id,start,text);
            if(method==null || method.getBody().isEmpty()) return UNSUPPORTED;
            int end=method.getEnd().orElseThrow().line;
            if(end-start>=400) return UNSUPPORTED;
            var calls=method.getBody().orElseThrow().findAll(MethodCallExpr.class);
            if(calls.size()>256) return UNSUPPORTED;
            var intent=InvocationTerms.parse(query);
            if(intent==null) return WITHHELD;
            MethodCallExpr selected=null;
            for(var call:calls) {
                if(!intent.matches(call)) continue;
                if(selected!=null) return WITHHELD;
                selected=call;
            }
            if(selected==null) return WITHHELD;
            var controls=controls(method,selected);
            if(controls==null) return WITHHELD;
            int a=selected.getBegin().orElseThrow().line,b=selected.getEnd().orElseThrow().line;
            var at=selected.getName().getBegin().orElseThrow();
            var name=selected.getNameAsString();
            if(a<start || b>end || b-a>=4) return WITHHELD;
            var lines=text.split("\\r?\\n",-1);
            if(!lines[at.line-1].startsWith(name,at.column-1)) return UNSUPPORTED;
            if(String.join("\n",Arrays.copyOfRange(lines,a-1,b)).length()>640) return WITHHELD;
            return new Result(Kind.CANDIDATE,new Window(name,at.line,at.column,a,b,end,controls));
        } catch(RuntimeException | StackOverflowError malformed) {return UNSUPPORTED;}
    }
    private static List<Control> controls(MethodDeclaration method,Node call) {
        var result=new ArrayList<Control>();
        Node parent;
        for(Node child=call;child!=method;child=parent) {
            parent=child.getParentNode().orElseThrow();
            if(parent instanceof LambdaExpr || parent instanceof TypeDeclaration<?> || parent instanceof CallableDeclaration<?>
                    && parent!=method || parent instanceof ObjectCreationExpr obj && obj.getAnonymousClassBody().isPresent()
                    || parent instanceof SwitchStmt || parent instanceof SwitchExpr || parent instanceof AssertStmt
                    || parent instanceof ConditionalExpr || parent instanceof BinaryExpr expr &&
                    (expr.getOperator()==BinaryExpr.Operator.AND || expr.getOperator()==BinaryExpr.Operator.OR)) return null;
            String kind;
            int line=parent.getBegin().orElseThrow().line;
            if(parent instanceof IfStmt branch) {
                if(child==branch.getThenStmt()) kind="then";
                else if(child==branch.getElseStmt().orElse(null)) kind="else";
                else return null;
            } else if(parent instanceof TryStmt attempt) {
                if(child==attempt.getTryBlock()) kind="try";
                else if(child==attempt.getFinallyBlock().orElse(null)) {
                    kind="finally";
                    line=child.getBegin().orElseThrow().line;
                } else if(child instanceof CatchClause) continue;
                else return null;
            } else if(parent instanceof CatchClause) kind="catch";
            else if(parent instanceof SynchronizedStmt sync) kind=child==sync.getBody()?"synchronized":null;
            else if(parent instanceof ForStmt loop) kind=child==loop.getBody()?"for":null;
            else if(parent instanceof ForEachStmt loop) kind=child==loop.getBody()?"foreach":null;
            else if(parent instanceof WhileStmt loop) kind=child==loop.getBody()?"while":null;
            else if(parent instanceof DoStmt loop) kind=child==loop.getBody()?"do":null;
            else continue;
            if(kind==null || result.size()>=4) return null;
            result.add(new Control(kind,line));
        }
        return result;
    }
}
