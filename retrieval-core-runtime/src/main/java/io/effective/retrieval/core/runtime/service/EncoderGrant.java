package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static java.nio.charset.StandardCharsets.UTF_8;
import static io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import static io.effective.retrieval.core.runtime.service.LinuxSourceGuard.require;
import io.effective.retrieval.core.runtime.index.FileFactCache;

final class EncoderGrant implements EmbeddingRuntime.Authority {
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Path root,file;
    private final BooleanSupplier cancelled;
    private final LinuxSourceGuard watch;
    private final long deadline;
    private final long expires;
    private final String identity,content;
    private record Pin(LinuxSourceGuard.Stamp project,LinuxSourceGuard.Stamp folder,LinuxSourceGuard.Stamp file) {}
    private final Pin pin;
    private boolean closed;
    private final boolean partial;
    public boolean partial() {return partial;}
    static EncoderGrant cache(Path root,Path file,BooleanSupplier cancel,long millis) {
        return open(root,file,"java.method","cache",cancel,millis);
    }

    static EncoderGrant open(Path root,Path file,String kind,String scope,BooleanSupplier cancel,long millis) {
        try {
            return new EncoderGrant(root,file,kind,scope,cancel,millis);
        } catch(Failure f) {throw f;}
        catch(Exception invalid) {throw new Failure("denied");}
    }
    private EncoderGrant(Path root,Path file,String kind,String scope,BooleanSupplier cancel,long millis) throws Exception {
        boolean cache="cache".equals(scope);
        require(cache ? "java.method".equals(kind) :
                "indexed-java".equals(scope) && Set.of("java.method","jaxrs.endpoint").contains(kind));
        require(millis>0 && millis<=7200000);
        this.root=root;
        this.file=file;
        cancelled=cancel;
        deadline=System.nanoTime()+millis*1000000;
        clock();
        require(file.isAbsolute() && root.isAbsolute() && file.normalize().equals(file) && root.normalize().equals(root)
                && !file.startsWith(root) && !root.startsWith(file.getParent()));
        Path home=Path.of(System.getProperty("user.home"));
        for(var system:List.of(Path.of("/usr"),home.resolve("llama.cpp/build/bin"),home.resolve("models"))) {
            require(separate(root,file,system));
        }
        watch=new LinuxSourceGuard();
        boolean valid=false;
        try (var project=watch.root(root);var directory=watch.root(file.getParent());
             var grant=watch.child(directory,file.getFileName().toString(),false)) {
            pin=new Pin(project.stamp(),directory.stamp(),grant.stamp());
            require((pin.folder.mode()&07777)==0700 && (pin.file.mode()&07777)==0600 && pin.file.size()<=4096);
            byte[] bytes=read(grant);
            content=FileFactCache.contentHash(bytes);
            var data=JSON.readTree(UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
            var expiry=data.path("expires");
            String given=data.path("scope").textValue();
            partial="indexed-java-cache-partial".equals(given);
            require(cache ? partial || "indexed-java-cache".equals(given) : scope.equals(given));
            require(data.isObject() && data.size()==5 && expiry.isIntegralNumber() && expiry.canConvertToLong()
                    && root.toString().equals(data.path("project").textValue()) && kind.equals(data.path("kind").textValue())
                    && "qwen".equals(data.path("encoder").textValue()));
            expires=expiry.longValue();
            require(live());
            identity=FileFactCache.contentHash((pin.file+content).getBytes(UTF_8));
            check();
            valid=true;
        } finally {if (!valid) watch.close();}
    }
    static boolean separate(Path root,Path file,Path mount) {
        return !root.startsWith(mount) && !mount.startsWith(root)
                && !file.startsWith(mount) && !mount.startsWith(file.getParent());
    }
    private byte[] read(LinuxSourceGuard.Fd grant) throws java.io.IOException {
        try(var stream=Files.newInputStream(grant.path())) {
            byte[] bytes=stream.readNBytes(4097);
            require(bytes.length==pin.file.size());
            return bytes;
        }
    }
    private boolean live() {return System.currentTimeMillis()/1000<expires;}
    private void clock() {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new Failure("cancelled");
        if (System.nanoTime()-deadline>=0) throw new Failure("timeout");
    }
    public void check() {
        if (closed) throw new Failure("revoked");
        clock();
        try(var project=watch.root(root);var directory=watch.root(file.getParent());
            var grant=watch.child(directory,file.getFileName().toString(),false)) {
            require(live() && pin.equals(new Pin(project.stamp(),directory.stamp(),grant.stamp())));
            // Pre-dirtied shared pages can change without an inotify event or a ctime change.
            require(content.equals(FileFactCache.contentHash(read(grant))));
            watch.unchanged();
        } catch(Exception revoked) {throw new Failure("revoked");}
    }
    long expires() {return expires;}
    public String identity() {return identity;}
    public void close() {
        if (closed) return;
        closed=true;
        try {watch.close();}
        catch(Exception error) {throw new Failure("unavailable");}
    }
}
