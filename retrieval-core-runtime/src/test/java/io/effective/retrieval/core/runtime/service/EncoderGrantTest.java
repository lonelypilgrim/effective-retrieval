package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class EncoderGrantTest {
    @TempDir Path temp;
    Path root,area,file;
    static final String KIND="java.method",SCOPE="indexed-java";
    long expires=System.currentTimeMillis()/1000+3600;
    AtomicBoolean cancel=new AtomicBoolean();
    Map<String,Object> policy;
    @BeforeEach void setup() throws Exception {
        root=Files.createDirectory(temp.toRealPath().resolve("private-project"));
        area=Files.createDirectory(temp.toRealPath().resolve("private-area"));
        file=area.resolve("grant.json");
        mode(root,"rwx------");
        mode(area,"rwx------");
        policy=new HashMap<>(Map.of("project",root.toString(),"kind",KIND,"scope",SCOPE,"expires",expires,"encoder","qwen"));
        save();
    }
    void mode(Path p,String mode) throws Exception {
        Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(mode));
    }
    void save() throws Exception {
        Files.writeString(file,ResponseJson.toJsonRaw(policy));
        mode(file,"rw-------");
    }
    EncoderGrant open() {return EncoderGrant.open(root,file,KIND,SCOPE,cancel::get,60000);}
    void expect(String code,Runnable action) {
        var f=assertThrows(LocalEmbeddings.Failure.class,action::run);
        assertThat(f.getMessage()).isEqualTo(code);
        assertThat(f.toString()).doesNotContain(root.toString(),area.toString(),"grant.json","private","scope");
        assertThat(f.getCause()).isNull();
        assertThat(f.getSuppressed()).isEmpty();
    }
    @Test void explicitCurrentGrant() {
        try(var grant=open()) {
            grant.check();
            grant.check();
            assertThat(grant.toString()).doesNotContain("private","qwen",KIND);
            assertThat(grant.expires()).isEqualTo(expires);
            assertThat(grant.identity()).isNotBlank();
        }
        try(var a=open();var b=open()) {
            assertThat(a.identity()).isEqualTo(b.identity());
            a.check();
            b.check();
        }
    }
    @Test void allFieldsTypedAndRequired() throws Exception {
        for(String key:List.copyOf(policy.keySet())) {
            Object original=policy.remove(key);
            save();
            expect("denied",this::open);
            for(Object bad:List.of(false,1.0,1,"wrong",List.of(original),"",Map.of(key,original))) {
                policy.put(key,bad);
                save();
                expect("denied",this::open);
            }
            policy.put(key,original);
        }
        policy.put("other","private");
        save();
        expect("denied",this::open);
        policy.remove("other");
        policy.put("encoder","coderank");
        save();
        expect("denied",this::open);
    }
    @Test void expirationHasNoNumericCoercions() throws Exception {
        for(Object bad:List.of(0,-1,expires-7200,String.valueOf(expires),Double.valueOf(expires),Long.MAX_VALUE+"0")) {
            policy.put("expires",bad);
            save();
            expect("denied",this::open);
        }
        policy.put("expires",System.currentTimeMillis()/1000);
        save();
        expect("denied",this::open);
    }
    @Test void closedSchemaAndStrictParsing() throws Exception {
        String valid=Files.readString(file);
        for(String bad:List.of("",valid+"{}",valid+" true","["+valid+"]","null","X".repeat(4097),
                "{\"encoder\":\"qwen\","+valid.substring(1),valid.substring(0,valid.length()-1)+",\"scope\":\"indexed-java\"}")) {
            Files.writeString(file,bad);
            expect("denied",this::open);
        }
        Files.write(file,new byte[]{(byte)0xff});
        expect("denied",this::open);
        Files.delete(file);
        expect("denied",this::open);
    }
    @Test void strictPermissionsAndNoLinkTraversal() throws Exception {
        for(String mode:List.of("rw-r-----","rw-rw----","rwx------","r--------")) {
            mode(file,mode);
            expect("denied",this::open);
        }
        mode(file,"rw-------");
        for(String mode:List.of("rwxr-----","rwxrwx---","rwxr-xr-x")) {
            mode(area,mode);
            expect("denied",this::open);
        }
        mode(area,"rwx------");
        Path link=Files.createLink(temp.resolve("hard"),file);
        expect("denied",this::open);
        Files.delete(link);
        Files.move(file,link);
        Files.createSymbolicLink(file,link);
        expect("denied",this::open);
        Files.delete(file);
        Files.move(link,file);
        Path alias=Files.createSymbolicLink(temp.resolve("alias"),area);
        file=alias.resolve("grant.json");
        expect("denied",this::open);
    }
    @Test void forbidProjectControlledGrantsAndAliases() throws Exception {
        Path outside=file;
        file=root.resolve("grant.json");
        save();
        expect("denied",this::open);
        file=root.resolve("control/grant.json");
        Files.createDirectory(file.getParent());
        mode(file.getParent(),"rwx------");
        save();
        expect("denied",this::open);
        file=outside;
        root=Files.createSymbolicLink(temp.resolve("link"),root);
        save();
        expect("denied",this::open);
        root=Path.of("private-project");
        save();
        expect("denied",this::open);
        root=area.resolve("../private-project");
        save();
        expect("denied",this::open);
    }
    @Test void exactScopeAndModel() throws Exception {
        for(String bad:List.of("indexed-java-cache","indexed-java-cache-partial","*","index","indexed-java ")) {
            policy.put("scope",bad);
            save();
            expect("denied",this::open);
        }
        policy.put("scope",SCOPE);
        policy.put("kind","jaxrs.endpoint");
        save();
        expect("denied",this::open);
        try(var endpoints=EncoderGrant.open(root,file,"jaxrs.endpoint",SCOPE,cancel::get,1000)) {
            endpoints.check();
        }
        policy.put("encoder","Qwen");
        save();
        expect("denied",this::open);
    }
    @Test void replaceWithIdenticalGrant() throws Exception {
        try(var grant=open()) {
            Path replacement=temp.resolve("replacement");
            Files.copy(file,replacement);
            mode(replacement,"rw-------");
            Files.move(replacement,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            expect("revoked",grant::check);
            try(var next=open()) {
                assertThat(next.identity()).isNotEqualTo(grant.identity());
                next.check();
            }
        }
    }
    @Test void restoredBytesAreStillRevoked() throws Exception {
        try(var grant=open()) {
            byte[] bytes=Files.readAllBytes(file);
            Files.writeString(file,"invalid");
            Files.write(file,bytes);
            expect("revoked",grant::check);
        }
        try(var grant=open()) {
            mode(file,"rw-r-----");
            mode(file,"rw-------");
            expect("revoked",grant::check);
        }
        try(var grant=open()) {
            Files.delete(file);
            expect("revoked",grant::check);
        }
    }
    @Test void detectRootAndGrantDirectoryReplacement() throws Exception {
        try(var grant=open()) {
            Files.move(root,temp.resolve("prior"));
            Files.createDirectory(root);
            mode(root,"rwx------");
            expect("revoked",grant::check);
        }
        try(var grant=open()) {
            Files.move(area,temp.resolve("retired"));
            Files.createDirectory(area);
            mode(area,"rwx------");
            save();
            expect("revoked",grant::check);
        }
    }
    @Test void cancelBeforeOrDuringWork() {
        try(var grant=open()) {
            cancel.set(true);
            expect("cancelled",grant::check);
        }
        expect("cancelled",this::open);
        cancel.set(false);
        try(var grant=open()) {
            Thread.currentThread().interrupt();
            try {expect("cancelled",grant::check);}
            finally {Thread.interrupted();}
        }
    }
    @Test void finiteDeadlines() {
        for(long invalid:List.of(-1L,0L,7200001L,Long.MAX_VALUE))
            expect("denied",()->EncoderGrant.open(root,file,KIND,SCOPE,cancel::get,invalid));
        expect("timeout",()->{
            try(var grant=EncoderGrant.open(root,file,KIND,SCOPE,cancel::get,1)) {
                long until=System.nanoTime()+5000000;
                while(System.nanoTime()<until) Thread.onSpinWait();
                grant.check();
            }
        });
    }

    @Test void detectPreviouslyDirtySharedPageEvenWithoutAnEvent() throws Exception {
        var contents=Files.readString(file);
        int offset=contents.indexOf("qwen");
        assertThat(offset).isPositive();
        try(var channel=java.nio.channels.FileChannel.open(file,StandardOpenOption.READ,StandardOpenOption.WRITE)) {
            var buffer=channel.map(java.nio.channels.FileChannel.MapMode.READ_WRITE,0,channel.size());
            buffer.put(offset,(byte)'q');
            try(var grant=open()) {
                grant.check();
                buffer.put(offset,(byte)'x');
                assertThat(Files.readString(file)).contains("xwen");
                expect("revoked",grant::check);
            }
        }
    }
    @Test void policyAndRequesterCannotInventKindsTogether() throws Exception {
        for(String unknown:List.of("java.class","jaxrs.resource","java.method.other","java.method ","JAVA.METHOD","")) {
            policy.put("kind",unknown);
            save();
            expect("denied",()->EncoderGrant.open(root,file,unknown,SCOPE,cancel::get,10000));
        }
        policy.put("kind","jaxrs.endpoint");
        save();
        try(var grant=EncoderGrant.open(root,file,"jaxrs.endpoint",SCOPE,cancel::get,10000)) {
            grant.check();
            assertThat(grant.expires()).isEqualTo(expires);
        }
        policy.put("scope","other");
        save();
        expect("denied",()->EncoderGrant.open(root,file,"jaxrs.endpoint","other",cancel::get,10000));
    }
    @Test void neitherOwnerDirectoryMayContainMountedInputs() {
        Path pin=area.resolve("models");
        assertThat(EncoderGrant.separate(root,file,pin)).isFalse();
        assertThat(EncoderGrant.separate(root,pin.resolve("policy"),pin)).isFalse();
        assertThat(EncoderGrant.separate(root,file,root.resolve("lib"))).isFalse();
        assertThat(EncoderGrant.separate(pin.resolve("nested"),file,pin)).isFalse();
        assertThat(EncoderGrant.separate(root,file,temp.resolve("models"))).isTrue();
        assertThat(EncoderGrant.separate(root,file,temp.resolve("private-area-2"))).isTrue();
    }

    @Test void cachePermissionIsExplicitAndScopedToMethods() throws Exception {
        expect("denied",()->EncoderGrant.cache(root,file,cancel::get,10000));
        for(boolean partial:List.of(false,true)) {
            String scope="indexed-java-cache"+(partial?"-partial":"");
            policy.put("scope",scope);
            save();
            expect("denied",this::open);
            try(var grant=EncoderGrant.cache(root,file,cancel::get,10000)) {
                grant.check();
                assertThat(grant.partial()).isEqualTo(partial);
                policy.put("scope",SCOPE);
                save();
                expect("revoked",grant::check);
            }
            policy.put("scope",scope);
            policy.put("kind","jaxrs.endpoint");
            save();
            expect("denied",()->EncoderGrant.cache(root,file,cancel::get,10000));
            policy.put("kind",KIND);
        }
        policy.put("scope","cache");
        save();
        expect("denied",()->EncoderGrant.cache(root,file,cancel::get,10000));
    }
}
