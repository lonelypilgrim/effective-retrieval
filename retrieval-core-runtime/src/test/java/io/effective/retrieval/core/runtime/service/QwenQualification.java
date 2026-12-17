package io.effective.retrieval.core.runtime.service;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.TimeUnit;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;

/** Run as a test main against the shaded JAR via the private qualification driver. */
public final class QwenQualification {
    private static final List<String> QUESTIONS=List.of("cancel invoice","read invoice");
    private static final String FILE="src/main/java/demo/Invoices.java";
    private static final String METHOD="java.method";
    private static final String ENDPOINT="jaxrs.endpoint";
    private static void require(boolean ok,String problem) {
        if(!ok) throw new AssertionError(problem);
    }

    static final class Observer implements BooleanSupplier {
        final Set<ProcessHandle> children=new HashSet<>();
        final Set<Path> scratch=new HashSet<>();
        final Path root,grant;
        final String scenario;
        boolean seen;
        int observations;
        long next;
        Observer(Path root,Path grant,String scenario) {
            this.root=root;
            this.grant=grant;
            this.scenario=scenario;
        }
        private void inspect(Path process) throws Exception {
            var status=Files.readString(process.resolve("status"));
            if(!status.startsWith("Name:\tllama-server\n")) return;
            var namespace=status.lines().filter(s->s.startsWith("NSpid:")).findFirst().orElseThrow();
            require(namespace.split("\\s+").length>=3,"expected nested PID namespace");
            var devices=Files.readAllLines(process.resolve("net/dev"));
            require(devices.size()==3 && devices.getLast().strip().startsWith("lo:"),"unexpected network device");
            var mounts=Files.readAllLines(process.resolve("mountinfo"));
            require(mounts.stream().noneMatch(line->line.contains(root.toString())),"project mount");
            require(mounts.stream().noneMatch(line->line.contains(grant.getParent().toString())),"grant mount");
            require(mounts.stream().anyMatch(line->line.contains(" /binmodel ro,")),"model mount");
            require(mounts.stream().anyMatch(line->line.contains(" /usr ro,")),"system mount");
            require(mounts.stream().anyMatch(line->line.contains(" /ipc rw,")),"socket mount");
            require(mounts.stream().noneMatch(line->line.contains(" /home ")),"host home");
            var limits=Files.readString(process.resolve("limits"));
            require(limits.lines().anyMatch(s->s.startsWith("Max address space") && s.contains("17179869184")),"address limit");
            require(limits.lines().anyMatch(s->s.matches("Max core file size +0 +0 .*")),"core file");
            for(String mount:mounts) {
                var fields=mount.split(" ");
                if(fields[4].equals("/ipc")) {
                    Path job=Path.of(fields[3]).getParent();
                    require(job.getFileName().toString().startsWith("er-qwen-"),"scratch name");
                    require(Files.isDirectory(job),"scratch absent");
                    require((Files.getAttribute(job,"unix:mode") instanceof Integer mode) && (mode&0777)==0700,"scratch mode");
                    scratch.add(job);
                }
            }
            require(scratch.size()==1,"one worker");
            seen=true;
            observations++;
        }
        @Override public boolean getAsBoolean() {
            try {
                if(!seen && System.nanoTime()-next>=0) {
                    next=System.nanoTime()+5_000_000;
                    for(var child:ProcessHandle.current().descendants().toList()) {
                        children.add(child);
                        var proc=Path.of("/proc",Long.toString(child.pid()));
                        try {inspect(proc);}
                        catch(NoSuchFileException gone) {if(child.isAlive()) throw gone;}
                    }
                }
                if(!seen) return false;
                if(scenario.equals("cancel")) return true;
                if(scenario.equals("revoke") && Files.exists(grant)) Files.delete(grant);
                if(scenario.equals("edit")) Files.writeString(root.resolve(FILE),"// changed\n",StandardOpenOption.APPEND);
                return false;
            } catch(Exception e) {throw new AssertionError(e);}
        }
        void stopped() throws Exception {
            require(seen && observations==1,"no worker observation");
            require(children.size()>=2,"missing PID isolation");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(children.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime()-deadline<0) {
                Thread.sleep(20);
            }
            for(var child:children) require(!child.isAlive(),"leaked child");
            require(ProcessHandle.current().descendants().findAny().isEmpty(),"extra descendants");
            for(var p:scratch) require(Files.notExists(p),"scratch leak");
        }
    }
    private static void verify(Vector vector) {
        require(vector.tokens()>0,"empty vector");
        require(vector.tokens()<=8192,"overflow");
        var values=vector.values();
        require(values.length==1024,"width");
        double sum=0;
        for(float v:values) {
            require(Float.isFinite(v),"non-finite component");
            sum+=v*v;
        }
        require(Math.abs(Math.sqrt(sum)-1)<0.001,"unit norm");
        values[0]+=1;
        require(vector.values()[0]!=values[0],"mutable output");
    }
    private static void validate(Result result,String kind,AgentProject project) {
        require(result.generation().equals(project.publication()),"publication changed");
        require(result.documentSpace().equals(LocalEmbeddings.documentSpace(
                RetrievalRuntimeFactory.localDefault().embeddings(kind))),"unstable representation");
        require(result.querySpace().equals(LocalEmbeddings.querySpace()),"unstable prompt");
        require(!result.documentSpace().equals(result.querySpace()),"role collision");
        require(result.excluded().isEmpty(),"unexpected exclusion");
        require(result.queries().size()==QUESTIONS.size(),"missing answer");
        require(result.documents().size()==2,"missing rows");
        var first=result.documents().getFirst();
        var second=result.documents().getLast();
        require(first.id().startsWith(kind+":demo.Invoices#cancel("),"first ID");
        require(second.id().startsWith(kind+":demo.Invoices#show("),"second ID");
        require(!first.digest().equals(second.digest()),"input collision");
        for(var doc:result.documents()) {
            require(doc.path().equals(FILE),"path");
            require(doc.start()>0 && doc.end()>=doc.start(),"range");
            verify(doc.vector());
            require(!doc.toString().contains(FILE),"diagnostic leak");
        }
        for(var query:result.queries()) verify(query);
        require(!Arrays.equals(first.vector().values(),second.vector().values()),"identical documents");
        require(!Arrays.equals(result.queries().getFirst().values(),result.queries().getLast().values()),"identical queries");
    }
    public static void main(String[] args) throws Exception {
        require(System.getenv("PATH").equals("/nonexistent"),"unexpected PATH");
        Path root=Path.of(args[0]);
        Path grant=Path.of(args[1]);
        String kind=args[2],scenario=args[3];
        require(Set.of(METHOD,ENDPOINT).contains(kind),"kind");
        require(Set.of("ok","cancel","edit","revoke").contains(scenario),"scenario");
        require(root.startsWith("/tmp") && root.getParent().getFileName().toString().startsWith("er-qual-"),"disposable fixtures only");
        require(grant.equals(root.resolveSibling("auth").resolve("lease")),"fixture policy only");
        var factory=RetrievalRuntimeFactory.localDefault();
        var service=factory.create(root);
        try {
            var project=new AgentProject(root,p->{
                var loaded=service.loadStoredIndex(p);
                var derived=new io.effective.retrieval.core.runtime.index.ManifestStatusReader()
                        .manifestDerived(p,null,null).orElseThrow();
                require("FRESH".equals(loaded.freshness()),"unreadable index");
                require(derived.artifactGenerationId().equals(loaded.artifactGenerationId()),"stale binding");
                return derived;
            },factory.pluginVersions(),List.of(),
                    s->s.endsWith(".java"),s->false);
            var status=project.project(Map.of());
            require("FRESH".equals(status.get("freshness")),"cannot bind");
            var observer=new Observer(root,grant,scenario);
            try {
                var result=LocalEmbeddings.encode(project,factory,grant,kind,QUESTIONS,150000,observer);
                require(scenario.equals("ok"),"delivered withdrawn work");
                validate(result,kind,project);
                if(kind.equals(METHOD)) {
                    // Pin the Python control's installed runtime too. Do not execute from the shared build directory.
                    var privateHome=Files.createDirectory(root.resolveSibling("control"));
                    var runtime=Files.createDirectories(privateHome.resolve("llama.cpp/build/bin"));
                    var weights=Files.createDirectories(privateHome.resolve("models/g0-488"));
                    for(var asset:QwenWorker.ASSETS) {
                        asset.stage(Path.of(System.getProperty("user.home")),runtime,()->{});
                        if(asset.name().equals("weights.gguf")) Files.move(runtime.resolve(asset.name()),
                                weights.resolve(Path.of(asset.source()).getFileName()));
                    }
                }
                System.out.println(ResponseJson.toJsonRaw(result));
            } catch(Failure f) {
                require(!scenario.equals("ok"),"encode failed "+f.getMessage());
                String expected=scenario.equals("cancel")?"cancelled":"revoked";
                require(expected.equals(f.getMessage()),"unexpected failure "+f.getMessage());
                require(f.getCause()==null && f.getSuppressed().length==0,"leak");
                require(project.valid(),"lost project");
                System.out.println(ResponseJson.toJsonRaw(Map.of("error",expected)));
            } finally {
                if(!observer.children.isEmpty()) observer.stopped();
            }
            require(observer.seen,"no native exposure");
        } finally {service.release();}
    }
}
