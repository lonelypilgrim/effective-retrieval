package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class QwenWorkerTest {
    @TempDir Path temp;
    Path input,stage,output;
    static final String SHA="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    QwenWorker.Asset asset=new QwenWorker.Asset("input","copy",3,SHA);
    @BeforeEach void paths() throws Exception {
        temp=temp.toRealPath();
        input=Files.writeString(temp.resolve("input"),"abc");
        stage=Files.createDirectory(temp.resolve("staged"));
        output=stage.resolve("copy");
    }
    void copy() throws Exception {
        asset.stage(temp,stage,()->{});
    }
    @Test void approvedCopyImmutableAndIndependentFromOriginal() throws Exception {
        copy();
        assertThat(Files.readString(output)).isEqualTo("abc");
        assertThat(Files.isSameFile(input,output)).isFalse();
        assertThat(Files.getPosixFilePermissions(output)).isEqualTo(PosixFilePermissions.fromString("r--------"));
        Files.writeString(input,"def");
        assertThat(Files.readString(output)).isEqualTo("abc");
        assertThat(Files.isExecutable(output)).isFalse();
    }
    @Test void onlyLauncherExecutable() throws Exception {
        asset=new QwenWorker.Asset("input","llama-server",3,SHA);
        copy();
        var file=stage.resolve("llama-server");
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("r-x------"));
        assertThat(Files.isExecutable(file)).isTrue();
    }
    @Test void detectsCorruptContentOfSameSize() throws Exception {
        Files.writeString(input,"bad");
        var failure=assertThrows(Failure.class,this::copy);
        assertThat(failure.getMessage()).isEqualTo("pin_mismatch");
        assertThat(Files.isExecutable(output)).isFalse();
    }
    @Test void rejectUnexpectedSizes() throws Exception {
        for(String value:List.of("ab","abcd","")) {
            Files.writeString(input,value);
            assertThat(assertThrows(Failure.class,this::copy).getMessage()).isEqualTo("pin_mismatch");
            assertThat(output).doesNotExist();
        }
    }
    @Test void rejectDirectoriesAndMissingInput() throws Exception {
        Files.delete(input);
        assertThrows(IOException.class,this::copy);
        Files.createDirectory(input);
        assertThrows(IOException.class,this::copy);
        assertThat(output).doesNotExist();
    }
    @Test void rejectLeafSymlinkEvenIfDigestMatches() throws Exception {
        Files.move(input,temp.resolve("real"));
        Files.createSymbolicLink(input,temp.resolve("real"));
        assertThrows(IOException.class,this::copy);
        assertThat(output).doesNotExist();
    }
    @Test void rejectParentSymlinkEvenIfDigestMatches() throws Exception {
        Files.createSymbolicLink(temp.resolve("redirect"),temp);
        asset=new QwenWorker.Asset("redirect/input","copy",3,SHA);
        assertThrows(IOException.class,this::copy);
        assertThat(output).doesNotExist();
    }
    @Test void neverOverwriteAnotherPath() throws Exception {
        Files.createSymbolicLink(output,input);
        assertThrows(IOException.class,this::copy);
        assertThat(Files.readString(input)).isEqualTo("abc");
        assertThat(Files.isSymbolicLink(output)).isTrue();
    }
    @Test void checkRevocationDuringCopy() throws Exception {
        Files.write(input,new byte[12<<20]);
        asset=new QwenWorker.Asset("input","copy",12<<20,SHA);
        AtomicInteger calls=new AtomicInteger();
        var failure=assertThrows(Failure.class,()->asset.stage(temp,stage,()->{
            if(calls.incrementAndGet()==2) throw new Failure("revoked");
        }));
        assertThat(failure.getMessage()).isEqualTo("revoked");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(Files.size(output)).isLessThan(12<<20);
        assertThat(Files.isExecutable(output)).isFalse();
    }
    @Test void scratchCleanupDoesNotTraverseSymlinks() throws Exception {
        var link=Files.createSymbolicLink(stage.resolve("directory"),temp);
        Files.createFile(Files.createDirectory(stage.resolve("nested")).resolve("one"));
        QwenWorker.erase(stage);
        assertThat(stage).doesNotExist();
        assertThat(link).doesNotExist();
        assertThat(input).hasContent("abc");
    }
    @Test void pinCoverageAndNames() {
        var assets=QwenWorker.ASSETS;
        assertThat(assets).hasSize(10);
        assertThat(assets.stream().map(QwenWorker.Asset::name)).containsExactlyInAnyOrder(
                "weights.gguf","llama-server","libllama-server-impl.so","libllama.so.1","libmtmd.so.1",
                "libllama-common.so.1","libggml.so.1","libggml-base.so.1","libggml-cpu.so.1","libggml-cuda.so.1");
        assertThat(assets.stream().map(QwenWorker.Asset::digest)).doesNotHaveDuplicates();
        for(var pin:assets) {
            assertThat(pin.digest()).matches("[a-f0-9]{64}");
            assertThat(pin.size()).isPositive();
            assertThat(pin.name()).doesNotContain("/");
            assertThat(pin.source()).doesNotContain("..").doesNotStartWith("/");
        }
        assertThat(assets.stream().filter(a->a.name().equals("weights.gguf")).findFirst().orElseThrow().size())
                .isEqualTo(639150592);
    }
    @Test void launchPolicyCannotInheritEnvironmentOrUseTcp() {
        Path ipc=temp.resolve("ipc");
        var args=QwenWorker.command(stage,ipc);
        assertThat(args).startsWith("/usr/bin/prlimit","--as=17179869184","--core=0","--","/usr/bin/bwrap");
        assertThat(args).containsSequence("--unshare-all","--die-with-parent","--new-session","--clearenv");
        assertThat(args).containsSequence("--ro-bind","/usr","/usr");
        assertThat(args).containsSequence("--tmpfs","/tmp");
        assertThat(args).containsSequence("--ro-bind",stage.toString(),"/binmodel");
        assertThat(args).containsSequence("--bind",ipc.toString(),"/ipc");
        assertThat(Collections.frequency(args,"--bind")).isOne();
        assertThat(Collections.frequency(args,"--ro-bind")).isEqualTo(2);
        assertThat(args).doesNotContain("--share-net","--port","/home","/etc",temp.toString());
        assertThat(args).containsSequence("--","/binmodel/llama-server","-m","/binmodel/weights.gguf");
        assertThat(args).containsSequence("--offline","--device","none","-ngl","0");
        assertThat(args).containsSequence("-np","1","-c","8192","-b","8192","-ub","8192");
        assertThat(args).endsWith("--embedding","--pooling","last","--no-webui","--host","/ipc/embed.sock","--alias","local");
    }
    @Test void missingInstallationLeavesNoScratch() throws Exception {
        var parent=Files.createDirectory(temp.resolve("jobs"));
        var failure=assertThrows(Failure.class,()->QwenWorker.start(temp,parent,()->{}));
        assertThat(failure.getMessage()).isEqualTo("unavailable");
        assertThat(parent).isEmptyDirectory();
        assertThat(input).hasContent("abc");
    }
    @Test void cancellationLeavesNoScratch() throws Exception {
        var parent=Files.createDirectory(temp.resolve("jobs"));
        var failure=assertThrows(Failure.class,()->QwenWorker.start(temp,parent,()->{throw new Failure("cancelled");}));
        assertThat(failure.getMessage()).isEqualTo("cancelled");
        assertThat(parent).isEmptyDirectory();
    }

    @Test void pinnedFilesCannotReferToAChangedSource() throws Exception {
        Files.write(input,new byte[16<<20]);
        asset=new QwenWorker.Asset("input","copy",16<<20,SHA);
        var changed=new AtomicInteger();
        var failure=assertThrows(Failure.class,()->asset.stage(temp,stage,()->{
            if(changed.incrementAndGet()==2) {
                try {Files.writeString(input,"truncated");}
                catch(IOException e) {throw new AssertionError(e);}
            }
        }));
        assertThat(changed.get()).isEqualTo(2);
        assertThat(failure.getMessage()).isEqualTo("pin_mismatch");
        assertThat(Files.size(output)).isLessThan(16<<20);
        assertThat(Files.isExecutable(output)).isFalse();
    }

    @Test void postCopyVerificationReadsStagedBytes() throws Exception {
        var calls=new AtomicInteger();
        var failure=assertThrows(Failure.class,()->asset.stage(temp,stage,()->{
            if(calls.incrementAndGet()==1) {
                try {Files.move(input,temp.resolve("initial")); Files.writeString(input,"bad");}
                catch(IOException e) {throw new AssertionError(e);}
            }
            if(calls.get()==2) throw new Failure("revoked");
        }));
        assertThat(failure.getMessage()).isEqualTo("revoked");
        assertThat(Files.readString(input)).isEqualTo("bad");
        assertThat(Files.readString(output)).isEqualTo("abc");
        assertThat(Files.isExecutable(output)).isFalse();
    }
    @Test void badFirstAssetRemovesPartialRuntimeAndIpc() throws Exception {
        var parent=Files.createDirectory(temp.resolve("jobs"));
        var launcher=QwenWorker.ASSETS.getFirst();
        var path=temp.resolve(launcher.source());
        Files.createDirectories(path.getParent());
        Files.write(path,new byte[(int)launcher.size()]);
        var failure=assertThrows(Failure.class,()->QwenWorker.start(temp,parent,()->{}));
        assertThat(failure.getMessage()).isEqualTo("pin_mismatch");
        assertThat(parent).isEmptyDirectory();
        assertThat(Files.size(path)).isEqualTo(launcher.size());
        assertThat(Files.isExecutable(path)).isFalse();
    }

    @Nested @EnabledIfSystemProperty(named="er.qualify.pinned.qwen",matches="true")
    class NativeQualification {
        Path jobs,home,root,lease;
        EncoderGrant auth;
        @BeforeEach void permitGeneratedOnly() throws Exception {
            jobs=Files.createDirectory(temp.resolve("jobs"));
            home=Path.of(System.getProperty("user.home"));
            root=Files.createDirectory(temp.resolve("project"));
            lease=Files.createDirectory(temp.resolve("lease")).resolve("grant");
            Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
            Files.setPosixFilePermissions(lease.getParent(),PosixFilePermissions.fromString("rwx------"));
            var json=io.effective.retrieval.core.runtime.output.ResponseJson.toJsonRaw(Map.of(
                    "project",root.toString(),"encoder","qwen","scope","indexed-java","kind","java.method",
                    "expires",System.currentTimeMillis()/1000+240));
            Files.writeString(lease,json);
            Files.setPosixFilePermissions(lease,PosixFilePermissions.fromString("rw-------"));
            auth=EncoderGrant.open(root,lease,"java.method","indexed-java",()->false,180000);
        }
        @AfterEach void reap() throws Exception {
            auth.close();
            assertThat(jobs).isEmptyDirectory();
        }
        @Test void installedWorkerRejectsRealOverflowAndHonorsRevocation() throws Exception {
            try(var worker=QwenWorker.start(home,jobs,auth::check)) {
                var protocol=worker.protocol();
                protocol.context();
                assertThat(protocol.count("void foo(){}")).isEqualTo(5);
                String tooLong=" value".repeat(9000);
                assertThat(protocol.count(tooLong)).isGreaterThan(8192);
                var failure=assertThrows(Failure.class,()->protocol.encode(List.of("ok",tooLong),List.of()));
                assertThat(failure.getMessage()).isEqualTo("input_limit");
                Files.delete(lease);
                failure=assertThrows(Failure.class,()->protocol.count("stop"));
                assertThat(failure.getMessage()).isEqualTo("revoked");
            }
        }
        @Test void serviceBatchesRealInputsAndRestoresOrder() {
            var documents=new ArrayList<String>();
            for(int i=0;i<18;i++) documents.add("int foo"+i+"(){return "+i+";}");
            var questions=List.of("how many bars","which function returns zero?");
            var results=LocalEmbeddings.infer(documents,questions,auth::check);
            assertThat(results).hasSize(20);
            try(var worker=QwenWorker.start(home,jobs,auth::check)) {
                var protocol=worker.protocol();
                protocol.context();
                for(int i=0;i<documents.size();i++) {
                    assertThat(results.get(i).tokens()).isEqualTo(protocol.count(documents.get(i)));
                }
                for(int i=0;i<questions.size();i++) {
                    assertThat(results.get(documents.size()+i).tokens())
                            .isEqualTo(protocol.count(QwenProtocol.PREFIX+questions.get(i)));
                }
                var reversed=protocol.encode(documents.reversed(),questions);
                assertThat(reversed).hasSize(20);
                for(int i=0;i<documents.size();i++) {
                    float[] expected=results.get(i).values();
                    float[] actual=reversed.get(documents.size()-1-i).values();
                    double dot=0;
                    for(int k=0;k<1024;k++) dot+=expected[k]*actual[k];
                    assertThat(dot).isGreaterThan(.999);
                }
                worker.alive();
            }
        }
    }
}
