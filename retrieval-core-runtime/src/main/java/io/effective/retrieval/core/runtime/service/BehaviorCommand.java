package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import java.util.concurrent.locks.LockSupport;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import io.effective.retrieval.core.runtime.output.ResponseJson;

/** Explicit operator class main in the existing distribution. No maintenance tools in MCP. */
public final class BehaviorCommand {
    private BehaviorCommand() {}
    static void requireFresh(String freshness,String observed,String loaded) {
        if (!"FRESH".equals(freshness) || observed==null || !observed.equals(loaded))
            throw new Failure("stale");
    }
    public record Options(Path home,boolean partial,int threshold) {}
    public static Options options(Function<String,String> env) {
        String value=env.apply("ER_BEHAVIOR_HOME");
        String flag=Objects.requireNonNullElse(env.apply("ER_BEHAVIOR_PARTIAL"),"false");
        String limit=env.apply("ER_BEHAVIOR_THRESHOLD");
        if(value==null || !Set.of("true","false").contains(flag) || limit!=null &&
                (!limit.matches("[1-9][0-9]{0,3}") || Integer.parseInt(limit)>8192))
            throw new IllegalArgumentException("Invalid behavior configuration");
        Path home=Path.of(value);
        if(!home.isAbsolute() || !home.normalize().equals(home)) throw new IllegalArgumentException("Invalid behavior home");
        return new Options(home,Boolean.parseBoolean(flag),limit==null?0:Integer.parseInt(limit));
    }
    static String publication(Path root) {
        var state=GenerationPublication.inspect(root);
        return state.reusable() && state.allowsBootstrap()?state.generation()+"/"+state.epoch():null;
    }
    private static void print(Map<String,Object> value) {System.out.println(ResponseJson.toJsonRaw(value));}
    static Map<String,Object> parse(String raw) {
        try {
            var json=new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            Map<String,Object> request=json.readValue(raw,new com.fasterxml.jackson.core.type.TypeReference<>(){});
            return Objects.requireNonNull(request);
        } catch(Exception invalid) {throw new Failure("invalid_request");}
    }
    public static void main(String[] args) {
        var result=run(args,System::getenv);
        print(result);
    }
    static Map<String,Object> run(String[] args,Function<String,String> env) {
        try {
            if(args.length==0 || args.length!=(args[0].equals("query")?2:1)) throw new Failure("invalid_request");
            Options opts;
            Path root;
            try {
                opts=options(env);
                root=Path.of(env.apply("EFFECTIVE_RETRIEVAL_ROOT"));
                if(!root.isAbsolute() || !root.normalize().equals(root)) throw new Failure("invalid_request");
            } catch(IllegalArgumentException | NullPointerException invalid) {throw new Failure("invalid_request");}
            String command=args[0];
            if(!Set.of("init","purge","refresh","status","watch","query").contains(command))
                throw new Failure("invalid_request");
            var query=command.equals("query") ? parse(args[1]) : null;
            if(query!=null) {
                try {BehaviorSearch.Request.parse(query);}
                catch(Failure invalid) {return BehaviorSearch.failureResponse(invalid);}
            }
            var runtime=EmbeddingRuntime.current();
            if(command.equals("init")) {
                runtime.initialize(root,opts.home);
                return Map.of("status","initialized");
            }
            if(command.equals("purge")) {
                return runtime.locked(root,opts.home,s->{
                    s.purge();
                    return Map.of("status","purged");
                });
            }
            var factory=RetrievalRuntimeFactory.localDefault();
            var service=factory.create(root);
            try {
                var project=new AgentProject(root,p->{
                    var loaded=service.loadStoredIndex(p);
                    var status=new ManifestStatusReader().manifestDerived(p,null,null).orElseThrow();
                    requireFresh(loaded.freshness(),status.artifactGenerationId(),loaded.artifactGenerationId());
                    return status;
                },factory.pluginVersions(),List.of(),s->s.endsWith(".java"),s->false);
                var index=BehaviorIndex.configured(project,factory,opts.home,opts.partial,opts.threshold);
                BooleanSupplier stop=Thread.currentThread()::isInterrupted;
                if(query!=null) return new BehaviorSearch(index,null).search(query);
                if(command.equals("status")) return index.status();
                if(command.equals("refresh")) return index.refresh(stop);
                BehaviorBatch.watch(()->System.nanoTime()/1000000,stop,()->publication(project.root()),
                        ()->index.refresh(stop),BehaviorCommand::print,()->LockSupport.parkNanos(250000000L));
                return Map.of("status","stopped");
            } finally {service.release();}
        } catch(Failure failure) {return Map.of("error",failure.getMessage());}
        catch(Exception | LinkageError unavailable) {return Map.of("error","unavailable");}
    }
}
