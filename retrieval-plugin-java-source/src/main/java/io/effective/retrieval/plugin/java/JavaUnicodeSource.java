package io.effective.retrieval.plugin.java;

import com.github.javaparser.Providers;
import com.github.javaparser.UnicodeEscapeProcessingProvider;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.SimpleName;
import java.io.IOException;
import static com.github.javaparser.GeneratedJavaParserConstants.*;
import java.util.HashMap;

/** Translate with the parser's lexer. Reconcile name columns per physical line, never by a file-wide delta. */
final class JavaUnicodeSource {
    private JavaUnicodeSource() {}

    static String translate(String raw) {
        try(var input=new UnicodeEscapeProcessingProvider(Providers.provider(raw))) {
            char[] block=new char[4096];
            var out=new StringBuilder(raw.length());
            for(int n;(n=input.read(block,0,block.length))>0;) out.append(block,0,n);
            return out.toString();
        } catch(IOException failure) {
            return null;
        }
    }

    static int[] columns(String raw,String translated) {
        int[] map=new int[translated.length()];
        int start=0;
        for(int i=0;i<map.length;i++) {
            map[i]=start;
            if (start>=raw.length()) return null;
            char c=translated.charAt(i);
            if (raw.charAt(start++)==c) continue;
            if (raw.charAt(start-1)!='\\' || !raw.startsWith("u",start)) return null;
            while (raw.startsWith("u",start)) start++;
            if (start+4>raw.length() || Integer.parseInt(raw,start,start+4,16)!=c) return null;
            start+=4;
        }
        return start==raw.length()?map:null;
    }

    private static final java.util.regex.Pattern INVALID=java.util.regex.Pattern.compile(
            "(?<!\\\\)(?:\\\\\\\\)*+\\\\u++(?![0-9a-fA-F]{4})");

    // Extraction sees raw Java. Refuse translated changes to any binding, even outside the selected method.
    private static boolean sameSyntax(CompilationUnit original,CompilationUnit translated) {
        if (original==null) return false;
        var tokens=translated.getTokenRange().orElseThrow().iterator();
        for(var before:original.getTokenRange().orElseThrow()) {
            if (!tokens.hasNext()) return false;
            var after=tokens.next();
            if (before.getKind()!=after.getKind()) return false;
            if (before.getText().equals(after.getText())) continue;
            if (!before.getCategory().isComment() && before.getKind()!=STRING_LITERAL &&
                    before.getKind()!=CHARACTER_LITERAL && before.getKind()!=TEXT_BLOCK_LITERAL) return false;
            if (!after.getText().equals(translate(before.getText()))) return false;
        }
        return !tokens.hasNext();
    }

    static CompilationUnit parse(String raw) {
        if (INVALID.matcher(raw).find()) return null;
        String translated=translate(raw);
        // An escape introducing a backslash or physical line break could change token boundaries.
        if (translated==null || translated.indexOf('\r')>=0 || translated.chars().filter(c->c=='\n').count()!=raw.chars().filter(c->c=='\n').count()
                || java.util.regex.Pattern.compile("\\\\u+005[cC]").matcher(raw).find()) return null;
        var unit=JavaDeclarationAnchor.parse(translated,false);
        if (unit==null || !sameSyntax(JavaDeclarationAnchor.parse(raw,false),unit)) return null;
        String[] input=raw.split("\n",-1), output=translated.split("\n",-1);
        var mapped=new HashMap<Integer,int[]>();
        for(var name:unit.findAll(SimpleName.class)) {
            var range=name.getRange().orElseThrow();
            int line=range.begin.line-1;
            if (input[line].equals(output[line])) continue;
            int[] map=mapped.computeIfAbsent(line,k->columns(input[k],output[k]));
            if (map==null || range.end.line!=line+1 || range.end.column>map.length) return null;
            name.setRange(new com.github.javaparser.Range(range.begin.withColumn(map[range.begin.column-1]+1),
                    range.end.withColumn(map[range.end.column-1]+1)));
        }
        return unit;
    }
}
