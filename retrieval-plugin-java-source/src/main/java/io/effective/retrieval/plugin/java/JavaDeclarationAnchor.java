package io.effective.retrieval.plugin.java;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import io.effective.retrieval.core.api.model.ArtifactIds;

/** Use the same declaration identity as extraction. A parser range may start at an annotation. */
final class JavaDeclarationAnchor {
    private JavaDeclarationAnchor() {}

    static int line(String id,String text,int start) {
        if (!id.startsWith("java.method:")) return 0;
        var found=find(parse(text),id,start,text);
        return found==null?0:found.getName().getBegin().orElseThrow().line;
    }
    static CompilationUnit parse(String text) {
        return parse(text,true);
    }
    static CompilationUnit parse(String text,boolean translate) {
        if (translate && text.contains("\\u")) return JavaUnicodeSource.parse(text);
        var result=new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text);
        return result.isSuccessful()?result.getResult().orElseThrow():null;
    }
    static MethodDeclaration find(CompilationUnit unit,String id,int start,String text) {
        if (unit==null) return null;
        String pkg=unit.getPackageDeclaration().map(p->p.getNameAsString()).orElse("");
        MethodDeclaration found=null;
        for (var method:unit.findAll(MethodDeclaration.class)) {
            if (!(method.getParentNode().orElse(null) instanceof TypeDeclaration<?> type)) continue;
            Node node=type;
            while (node instanceof TypeDeclaration<?>) node=node.getParentNode().orElse(null);
            if (!(node instanceof CompilationUnit)) continue;
            String owner=JavaCallLinkExtractor.qualifiedTypeName(type,pkg);
            var parameters=method.getParameters().stream().map(JavaDeclarationArtifactFactory::parameterTypeForSignature).toList();
            if (!id.equals(ArtifactIds.javaMethod(owner,method.getNameAsString(),parameters))) continue;
            if (found!=null) return null;
            found=method;
        }
        if (found==null || found.getBegin().orElseThrow().line!=start) return null;
        var pos=found.getName().getBegin().orElseThrow();
        String line=text.lines().skip(pos.line-1).findFirst().orElse("");
        return line.startsWith(found.getNameAsString(),pos.column-1)?found:null;
    }
}
