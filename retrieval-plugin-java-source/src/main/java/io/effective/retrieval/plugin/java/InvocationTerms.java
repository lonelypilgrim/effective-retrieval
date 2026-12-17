package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.expr.*;
import java.util.*;
import java.util.regex.Pattern;

/** Match the operation head and the direct object's head noun, never arbitrary descendant tokens. */
record InvocationTerms(Set<String> verbs,Set<String> objects,String direction) {
    private static final Pattern WORD=Pattern.compile("[A-Z]+(?=[A-Z][a-z]|[^a-zA-Z]|$)|[A-Z]?[a-z]+|[A-Z]+");
    private static final String ACTION="clear empty purge,remove delete discard drop erase,add insert append,restore reinstate recover,"
            +"replace overwrite set,fetch get retrieve obtain acquire,release free unlock,close shut,clone duplicate copy,"
            +"notify inform signal fire,check validate verify,convert transform map,compare match equal,cache store save,"
            +"read load,write output,draw paint render,translate shift move,reset rewind,collect gather capture,"
            +"start begin launch,stop finish end,lock obtain acquire,unregister detach remove,register attach add,"
            +"log record mark,send emit publish";
    private static final String OBJECT="item element entry,argument parameter arg,array arr,buffer buf,clock timer stopwatch,"
            +"stream input output,observer listener subscriber,source input,exception error failure,offset position index,"
            +"collection list set,image bitmap,cache cached,state status,document doc,message text string,"
            +"matcher match,location position,stack deque";
    private static final Set<String> BLOCK=Set.of(("not never no except unless without if otherwise else only either neither nor "
            +"or when while until provided before after and instead cannot don doesn isn won shouldn").split(" "));
    private static List<String> words(String text) {
        return WORD.matcher(text).results().map(m->stem(m.group().toLowerCase(Locale.ROOT))).toList();
    }
    private static String stem(String s) {
        if(s.equals("reading")) return "read";
        if(s.equals("writing")) return "write";
        if(s.endsWith("ies") && s.length()>4) return s.substring(0,s.length()-3)+"y";
        return s.endsWith("s") && s.length()>3 && !s.endsWith("ss")?s.substring(0,s.length()-1):s;
    }
    private static Set<String> expand(String name,String groups) {
        var result=new HashSet<String>();
        result.add(name);
        for(String group:groups.split(",")) {
            var terms=words(group);
            if(terms.contains(name)) result.addAll(terms);
        }
        return result;
    }
    static InvocationTerms parse(String question) {
        var tokens=new ArrayList<>(words(question));
        if(!Collections.disjoint(tokens,BLOCK)) return null;
        if(tokens.size()>=3 && tokens.subList(0,3).equals(List.of("where","do","we"))) tokens.subList(0,3).clear();
        if(tokens.size()<2) return null;
        var verb=tokens.removeFirst();
        if(Set.of("the","a","an").contains(tokens.getFirst())) tokens.removeFirst();
        var directions=new HashSet<String>();
        for(String token:tokens) {
            if(token.equals("read") || token.equals("input")) directions.add("read");
            if(token.equals("write") || token.equals("output")) directions.add("write");
        }
        if(directions.size()>1 || tokens.isEmpty()) return null;
        String qualifier=directions.stream().findFirst().orElse(null);
        String noun=tokens.removeFirst();
        if(noun.equals("read") || noun.equals("write")) {
            if(tokens.isEmpty()) return null;
            noun=tokens.removeFirst();
        } else if((noun.equals("input") || noun.equals("output")) && !tokens.isEmpty()
                && tokens.getFirst().equals("stream")) noun=tokens.removeFirst();
        var objects=noun.equals("input") || noun.equals("output")?Set.of(noun):expand(noun,OBJECT);
        return new InvocationTerms(expand(verb,ACTION),objects,qualifier);
    }
    private boolean object(List<String> parts) {
        if(parts.isEmpty() || !objects.contains(parts.getLast())) return false;
        if(direction==null) return true;
        boolean read=parts.contains("read") || parts.contains("input");
        boolean write=parts.contains("write") || parts.contains("output");
        return read!=write && read==direction.equals("read");
    }
    private boolean direct(Expression e,boolean receiver) {
        if(e instanceof NameExpr n) return object(words(n.getNameAsString()));
        if(e instanceof FieldAccessExpr field) return object(words(field.getNameAsString()));
        return receiver && e instanceof MethodCallExpr getter && getter.getArguments().isEmpty()
                && object(words(getter.getNameAsString()));
    }
    boolean matches(MethodCallExpr call) {
        var parts=words(call.getNameAsString());
        if(parts.isEmpty() || !verbs.contains(parts.getFirst())) return false;
        if(parts.size()>1) return object(parts.subList(1,parts.size()));
        return call.getScope().filter(s->direct(s,true)).isPresent() ||
                call.getArguments().stream().anyMatch(a->direct(a,false));
    }
}
