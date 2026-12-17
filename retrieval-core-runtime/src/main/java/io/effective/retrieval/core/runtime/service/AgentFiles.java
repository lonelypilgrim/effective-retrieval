package io.effective.retrieval.core.runtime.service;

import static java.nio.charset.StandardCharsets.UTF_8;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.nio.file.attribute.BasicFileAttributes;

/** One stateless search. Reconstruct ordered hits before accepting any page selector. */
final class AgentFiles {
    private final AgentProject project;
    private final Request r;
    private final Path root;
    private final TreeMap<String,String> paths=new TreeMap<>();
    private final Set<String> warnings=new TreeSet<>();
    private final List<Hit> hits=new ArrayList<>();
    private record Hit(String path,int line,int occurrence) {}
    @FunctionalInterface interface Input {
        java.io.InputStream open(Path source) throws IOException;
    }
    private final Input input;
    private final Map<String,String> selected=new HashMap<>();
    private int entries,bytes;
    private String stamp;
    private boolean textOnly;
    Map<String,Object> usages() throws IOException {
        textOnly=true;
        return page();
    }

    AgentFiles(AgentProject project,Request r) {
        this(project,r,source -> Files.newInputStream(source,NOFOLLOW_LINKS));
    }
    AgentFiles(AgentProject project,Request r,Input input) {
        this.input=input;
        this.project=project;
        this.r=r;
        root=project.root();
    }
    static boolean relative(String path) {
        return !path.contains("\\") && !path.matches("^[A-Za-z]:.*") && path.chars().noneMatch(Character::isISOControl)
                && Arrays.stream(path.split("/",-1)).noneMatch(p -> p.isBlank() || p.equals(".") || p.equals(".."));
    }
    private static void require(boolean safe) throws IOException {
        if (!safe) throw new IOException("unsafe scope");
    }
    void preflight() throws IOException {
        visit(root,0,true,true);
    }
    private void visit(Path file,int depth,boolean all,boolean explicit) throws IOException {
        require(++entries<=50001 && depth<=32);
        String path=root.relativize(file).toString();
        if (!path.isEmpty() && !all && AgentInventory.excluded(file.getFileName().toString())) return;
        var info=Files.readAttributes(file,BasicFileAttributes.class,NOFOLLOW_LINKS);
        if ((!path.isEmpty() && (!relative(path) || !root.resolve(path).equals(file))) || (!info.isDirectory() &&
                (!info.isRegularFile() || !Files.getAttribute(file,"unix:nlink",NOFOLLOW_LINKS).equals(1)))) {
            require(!all && !explicit);
            warnings.add("unsafe_entry");
        } else if (info.isDirectory()) {
            try (var children=Files.newDirectoryStream(file)) {
                for (Path child:children) visit(child,depth+1,all,false);
            }
        } else if (!all) {
            boolean selected=r.scope()==null || project.source(path);
            require(!explicit || selected);
            if (selected) paths.put(path,"");
        }
    }
    private void inventory() throws IOException {
        Path dir=root;
        int depth=0;
        if (r.scope()!=null && !r.scope().equals(".")) {
            require(relative(r.scope()));
            for (String name:r.scope().split("/")) {
                require(!AgentInventory.excluded(name) && Files.isDirectory(dir,NOFOLLOW_LINKS));
                dir=dir.resolve(name);
                require(++depth<=32 && !Files.isSymbolicLink(dir) && dir.equals(dir.toRealPath()));
            }
        }
        visit(dir,depth,false,true);
    }

    private static boolean wildcard(String pattern,String name) {
        int i=0,j=0,star=-1,resume=0;
        while (j<name.length()) {
            if (i<pattern.length() && pattern.charAt(i)=='*') { star=i++; resume=j; }
            else if (i<pattern.length() && (pattern.charAt(i)=='?' || pattern.charAt(i)==name.charAt(j))) { i++; j++; }
            else if (star>=0) { i=star+1; j=++resume; }
            else return false;
        }
        while(i<pattern.length() && pattern.charAt(i)=='*') i++;
        return i==pattern.length();
    }
    private static boolean glob(String[] pattern,String path) {
        if (pattern.length==1) return wildcard(pattern[0],path.substring(path.lastIndexOf('/')+1));
        String[] names=path.split("/");
        var states=new BitSet();
        states.set(0);
        for(String part:pattern) {
            if(states.isEmpty()) return false;
            if (part.equals("**")) states.set(states.nextSetBit(0),names.length+1);
            else {
                var next=new BitSet();
                for(int i=states.nextSetBit(0);i>=0 && i<names.length;i=states.nextSetBit(i+1))
                    if (wildcard(part,names[i])) next.set(i+1);
                states=next;
            }
        }
        return states.get(names.length);
    }
    private void files() {
        String q=r.query();
        boolean glob=r.match().equals("glob") || r.match().equals("auto") && (q.contains("*") || q.contains("?"));
        String[] parts=q.split("/");
        for(String path:paths.keySet()) {
            int rank=path.equals(q)?0:path.endsWith("/"+q)?1:2;
            if (glob ? glob(parts,path) : rank<2 || !r.match().equals("exact") && path.contains(q))
                hits.add(new Hit(path,0,rank));
        }
        hits.sort(Comparator.comparingInt(Hit::occurrence));
    }

    private String read(String path) throws IOException {
        var source=root.resolve(path);
        long size=Files.readAttributes(source,BasicFileAttributes.class,NOFOLLOW_LINKS).size();
        if (size>(2<<20) || size+bytes>(64<<20)) {
            warnings.add("byte_cap");
            return null;
        }
        try(var stream=input.open(source)) {
            byte[] data=stream.readNBytes((int)size);
            require(data.length==size && Files.size(source)==size);
            bytes+=data.length;
            paths.put(path,FileFactCache.contentHash(data));
            String text=new String(data,UTF_8);
            if (text.indexOf(0)>=0 || !Arrays.equals(data,text.getBytes(UTF_8))) {
                warnings.add("unsafe_text");
                return null;
            }
            return text;
        }
    }
    private void literals() throws IOException {
        var order=Comparator.comparingInt(Hit::occurrence).thenComparing(Hit::path);
        var kept=new PriorityQueue<>(order.reversed());
        for (String path:paths.keySet()) {
            String text=read(path);
            if (text==null) continue;
            int n=0,count=0;
            var lines=text.lines().iterator();
            while(lines.hasNext()) {
                n++;
                if (!lines.next().contains(r.query())) continue;
                if (++count>100) { warnings.add("file_hit_cap"); break; }
                if (count==1) selected.put(path,text);
                kept.add(new Hit(path,n,count));
                if (kept.size()>10000) {
                    kept.remove();
                    warnings.add("hit_cap");
                }
            }
        }
        hits.addAll(kept);
        hits.sort(order);
    }

    private static String hash(Object fields) {
        return FileFactCache.contentHash(ResponseJson.toJsonRaw(fields).getBytes(UTF_8)).substring(7,31);
    }
    private String token(boolean row,int i) {
        return i+"."+hash(List.of(stamp,row,i));
    }
    private int offset() {
        if (r.token()==null) return 0;
        if (r.token().matches("[0-9]{1,5}[.][0-9a-f]{24}")) {
            int i=Integer.parseInt(r.token().split("[.]")[0]);
            if (i<hits.size() && (r.expand() || i>0) && token(r.expand(),i).equals(r.token())) return i;
        }
        return -1;
    }
    private static List<Map<String,Object>> group(List<Map<String,Object>> rows) {
        var groups=new ArrayList<Map<String,Object>>();
        List<Map<String,Object>> members=null;
        for (var row:rows) {
            var item=new LinkedHashMap<>(row);
            var path=item.remove("path");
            if (members==null || !groups.getLast().get("path").equals(path)) {
                members=new ArrayList<>();
                groups.add(Map.of("path",path,"rows",members));
            }
            members.add(item);
        }
        return groups;
    }

    private Map<String,Object> fit(List<Map<String,Object>> rows,int end,int skipped) {
        boolean file=r.scope()==null, incomplete=skipped>0 || !warnings.isEmpty();
        int remaining=hits.size()-(r.expand()?1:end);
        String cursor=file?"fileCursor":"sourceCursor";
        var out=new LinkedHashMap<String,Object>();
        if (textOnly) {
            out.put("textOnly",true);
            out.put("untrusted",true);
        }
        out.put("mode",r.mode());
        out.put("status",incomplete?"incomplete":hits.isEmpty()?"no_candidates":"matches");
        out.put("scope",file?"working files":"current Java text");
        out.put("observed",hits.size());
        out.put("remaining",remaining);
        out.put("truncated",incomplete || remaining>0);
        if (skipped>0) out.put("skipped",skipped);
        if (!warnings.isEmpty()) out.put("diagnostics",warnings);
        if (remaining>0 && !r.expand()) out.put(cursor,token(false,end));
        out.put("next",skipped>0?"Oversized hit. Read directly or increase maxBytes.":out.containsKey(cursor)?
                "Repeat with "+cursor+".":"Check scope. No proof of absence.");
        out.put("rows",List.copyOf(rows));
        if (size(out)<=r.bytes()) return out;
        if (!file && rows.size()>1) {
            out.remove("rows");
            out.put("groups",group(rows));
            if (size(out)<=r.bytes()) return out;
        }
        return null;
    }
    Map<String,Object> page() throws IOException {
        inventory();
        if (r.scope()==null) files(); else literals();
        stamp=hash(List.of(project.identity(),r.query(),r.match(),Objects.toString(r.scope(),""),r.limit(),r.bytes(),
                paths,warnings,hits));
        int start=offset();
        if(start<0) return error("stale_search","Repeat without the token.");
        var rows=new ArrayList<Map<String,Object>>();
        var context=new ArrayList<Map<String,Object>>();
        Map<String,Object> accepted=null;
        boolean detailed=r.expand() || start==0 && hits.size()<=r.limit();
        for (int i=start;i<Math.min(start+r.limit(),hits.size());i++) {
            Hit h=hits.get(i);
            var row=new LinkedHashMap<String,Object>();
            row.put("path",h.path());
            if (h.line()>0) {
                int first=Math.max(1,h.line()-2);
                var block=selected.get(h.path()).lines().skip(first-1).limit(h.line()-first+3).toList();
                row.put("line",h.line());
                row.put("snippet",block.get(h.line()-first));
                row.put("expandMatch",token(true,i));
                if (detailed && size(block)<=r.bytes()) {
                    var full=new LinkedHashMap<>(row);
                    full.put("start",first);
                    full.put("lines",block);
                    context.add(full);
                } else detailed=false;
                if (r.expand()) {
                    var page=detailed?fit(context,i+1,0):null;
                    return page==null ? overflow() : page;
                }
            }
            rows.add(row);
            var trial=fit(rows,i+1,0);
            if (trial==null) return accepted==null ? fit(List.of(),i+1,1) : accepted;
            accepted=trial;
        }
        if (detailed && !context.isEmpty()) {
            var page=fit(context,hits.size(),0);
            if (page!=null) return page;
        }
        return accepted==null ? fit(List.of(),0,0) : accepted;
    }
}
