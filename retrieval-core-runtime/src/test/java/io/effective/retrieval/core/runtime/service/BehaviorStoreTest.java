package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.effective.retrieval.core.runtime.service.BehaviorSnapshotTest.*;
import static io.effective.retrieval.core.runtime.service.BehaviorStore.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class BehaviorStoreTest {
    @TempDir Path temp;
    Path root,home,dir,marker,active,pending;
    BehaviorSnapshot data=snapshot(item("first"));
    BehaviorSnapshot changed=snapshot(item("second"));
    Path folder(Path path) throws IOException {
        Files.createDirectory(path);
        mode(path,"rwx------");
        return path;
    }
    void mode(Path path,String mode) throws IOException {
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(mode));
    }
    Path write(Path path,String content) throws IOException {
        Files.writeString(path,content);
        mode(path,"rw-------");
        return path;
    }
    @BeforeEach void setup() throws Exception {
        temp=temp.toRealPath();
        root=folder(temp.resolve("private-source"));
        home=folder(temp.resolve("outside"));
        dir=home.resolve("vectors");
        marker=dir.resolve(MARKER);
        active=dir.resolve(ACTIVE);
        pending=dir.resolve(PENDING);
    }
    void init() {BehaviorStore.initialize(root,home);}
    BehaviorSnapshot read() {return locked(root,home,BehaviorStore::load);}
    void store(BehaviorSnapshot snapshot) {
        locked(root,home,s->{s.publish(snapshot,()->{});return true;});
    }
    void purge() {locked(root,home,s->{s.purge();return true;});}
    void error(String code,org.junit.jupiter.api.function.Executable action) {
        var error=assertThrows(Failure.class,action);
        assertThat(error.getMessage()).isEqualTo(code);
        assertThat(error.toString()).doesNotContain(root.toString(),home.toString(),"vectors");
        assertThat(error.getCause()).isNull();
    }
    @Test void initializeAndReplaceExactlyOneSnapshot() throws Exception {
        error("invalid_store",this::read);
        assertThat(dir).doesNotExist();
        init();
        assertThat(dir).isDirectory();
        assertThat(Files.getPosixFilePermissions(dir)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(marker)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(Files.readString(marker)).doesNotContain(root.toString(),home.toString());
        assertThat(read()).isNull();
        store(data);
        assertThat(active).isRegularFile();
        assertThat(Files.getPosixFilePermissions(active)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(pending).doesNotExist();
        assertThat(read().encode()).isEqualTo(data.encode());
        var old=Files.getAttribute(active,"unix:ino");
        store(changed);
        assertThat(Files.getAttribute(active,"unix:ino")).isNotEqualTo(old);
        assertThat(read().encode()).isEqualTo(changed.encode());
        assertThat(pending).doesNotExist();
        error("invalid_store",this::init);
        assertThat(read().encode()).isEqualTo(changed.encode());
    }
    @Test void rejectUnmarkedDirectoryWithoutRemovingAnything() throws Exception {
        folder(dir);
        write(active,"owner data");
        write(pending,"notes");
        error("invalid_store",this::purge);
        error("invalid_store",this::init);
        assertThat(active).hasContent("owner data");
        assertThat(pending).hasContent("notes");
        assertThat(marker).doesNotExist();
        write(marker,"ER");
        error("invalid_store",this::purge);
        assertThat(active).hasContent("owner data");
        assertThat(pending).hasContent("notes");
    }
    @Test void purgePreservesPolicyAndRejectsUnknownEntries() throws Exception {
        init();
        var lease=write(folder(home.resolve("policy")).resolve("grant.json"),"lease");
        store(data);
        var note=write(dir.resolve("operator.notes"),"protected");
        error("invalid_store",this::purge);
        error("invalid_store",this::read);
        assertThat(active).exists();
        assertThat(note).hasContent("protected");
        Files.delete(note);
        purge();
        assertThat(active).doesNotExist();
        assertThat(lease).hasContent("lease");
        assertThat(marker).isRegularFile();
        assertThat(read()).isNull();
        purge();
        assertThat(marker).exists();
    }
    @Test void abandonedPendingNeverServed() throws Exception {
        init();
        store(data);
        write(pending,"incomplete");
        assertThat(read().encode()).isEqualTo(data.encode());
        assertThat(pending).hasContent("incomplete");
        store(changed);
        assertThat(pending).doesNotExist();
        assertThat(read().encode()).isEqualTo(changed.encode());
        write(pending,"old");
        purge();
        assertThat(active).doesNotExist();
        assertThat(pending).doesNotExist();
    }
    @Test void interruptedWriteKeepsOldGeneration() throws Exception {
        init();
        store(data);
        error("cancelled",()->locked(root,home,s->{
            s.publish(changed,()->{
                if(Files.exists(pending)) throw new Failure("cancelled");
            });
            return true;
        }));
        assertThat(read().encode()).isEqualTo(data.encode());
        assertThat(pending).doesNotExist();
        assertThat(marker).exists();
    }
    @Test void corruptReadIsNotARepair() throws Exception {
        init();
        store(data);
        byte[] bytes=Files.readAllBytes(active);
        bytes[60]^=1;
        Files.write(active,bytes);
        error("invalid_cache",this::read);
        assertThat(Files.readAllBytes(active)).isEqualTo(bytes);
        purge();
        assertThat(read()).isNull();
    }
    @Test void independentDescriptorsAlsoLockWithinOneJvm() throws Exception {
        init();
        store(data);
        locked(root,home,s->{
            error("busy",this::read);
            error("busy",this::purge);
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var task=pool.submit(()->{
                    error("busy",this::read);
                    error("busy",()->store(changed));
                });
                task.get(3,TimeUnit.SECONDS);
            }
            assertThat(s.load().encode()).isEqualTo(data.encode());
            return true;
        });
        store(changed);
        assertThat(read().encode()).isEqualTo(changed.encode());
    }
    @Test void externalContentionAndCrashRecovery() throws Exception {
        init();
        store(data);
        Process owner=new ProcessBuilder("/usr/bin/flock","--no-fork",dir.toString(),"/usr/bin/cat").start();
        try {
            owner.getOutputStream().write('x');
            owner.getOutputStream().flush();
            assertThat(owner.getInputStream().read()).isEqualTo('x');
            assertThat(owner.descendants()).isEmpty();
            error("busy",this::read);
            error("busy",this::purge);
            error("busy",()->store(changed));
        } finally {
            // --no-fork replaces flock with cat, so no unawaited child can retain the lock.
            owner.destroyForcibly();
            assertThat(owner.waitFor(5,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(read().encode()).isEqualTo(data.encode());
    }
    @Test void rejectLinkOrHardlinkEvenForPurge() throws Exception {
        init();
        var outside=write(temp.resolve("keep"),"owner");
        for(Path path:List.of(active,pending,marker)) {
            Files.deleteIfExists(path);
            Files.createSymbolicLink(path,outside);
            error("invalid_store",this::purge);
            error("invalid_store",this::read);
            assertThat(Files.isSymbolicLink(path)).isTrue();
            Files.delete(path);
            Files.createLink(path,outside);
            error("invalid_store",this::purge);
            error("invalid_store",()->store(data));
            assertThat(outside).hasContent("owner");
            assertThat(path).exists();
            Files.delete(path);
        }
    }
    @Test void unsafeDirectoriesAndFileModes() throws Exception {
        init();
        store(data);
        for(var directory:List.of(root,home,dir)) {
            mode(directory,"rwxrwx---");
            error("invalid_store",this::purge);
            error("invalid_store",this::read);
            mode(directory,"rwx------");
        }
        for(var file:List.of(marker,active)) {
            mode(file,"rw-r-----");
            error("invalid_store",this::purge);
            error("invalid_store",this::read);
            mode(file,"rw-------");
        }
        assertThat(read().encode()).isEqualTo(data.encode());
    }
    @Test void overlapAndLinkDenial() throws Exception {
        var nested=folder(root.resolve("private"));
        error("invalid_store",()->BehaviorStore.initialize(root,nested));
        error("invalid_store",()->BehaviorStore.initialize(nested,root));
        error("invalid_store",()->BehaviorStore.initialize(root,root));
        error("invalid_store",()->BehaviorStore.initialize(root,Path.of("relative")));
        error("invalid_store",()->BehaviorStore.initialize(root,home.resolve("dir/..")));
        Path link=Files.createSymbolicLink(temp.resolve("alias"),home);
        error("invalid_store",()->BehaviorStore.initialize(root,link));
        assertThat(dir).doesNotExist();
        init();
        Files.move(dir,temp.resolve("moved"));
        Files.createSymbolicLink(dir,temp.resolve("moved"));
        error("invalid_store",this::purge);
        error("invalid_store",this::read);
        assertThat(Files.isSymbolicLink(dir)).isTrue();
    }
    @Test void markerBoundToRootAndCacheDirectory() throws Exception {
        init();
        store(data);
        var other=folder(temp.resolve("other"));
        error("invalid_store",()->locked(other,home,BehaviorStore::load));
        Files.move(root,temp.resolve("old"));
        folder(root);
        error("invalid_store",this::read);
        error("invalid_store",this::purge);
        assertThat(active).exists();
    }
    @Test void copiedMarkerCannotAuthorizeAnotherDirectory() throws Exception {
        init();
        var old=Files.move(dir,temp.resolve("old"));
        folder(dir);
        Files.copy(old.resolve(MARKER),marker);
        write(active,"keep");
        error("invalid_store",this::purge);
        assertThat(active).hasContent("keep");
    }
    @Test void directoryMovedDuringCallbackPreventsDelivery() throws Exception {
        init();
        store(data);
        error("invalid_store",()->locked(root,home,s->{
            var page=s.load();
            Files.move(dir,temp.resolve("old"));
            folder(dir);
            return page;
        }));
        assertThat(dir).isEmptyDirectory();
        assertThat(temp.resolve("old").resolve(ACTIVE)).exists();
    }
    @Test void rejectChangedFileBeforeReturning() throws Exception {
        init();
        store(data);
        error("invalid_store",()->locked(root,home,s->{
            var page=s.load();
            Files.write(active,changed.encode());
            return page;
        }));
        assertThat(read().encode()).isEqualTo(changed.encode());
    }
    @Test void unlockIsExplicitEvenWithAnOpenDescriptor() throws Exception {
        init();
        try(var guard=new LinuxSourceGuard();var fd=guard.root(dir)) {
            assertThat(guard.tryLock(fd)).isTrue();
            error("busy",this::read);
            guard.unlock(fd);
            store(data);
            assertThat(read().encode()).containsExactly(data.encode());
            assertThat(guard.tryLock(fd)).isTrue();
            error("busy",this::purge);
            guard.unlock(fd);
            purge();
            assertThat(read()).isNull();
        }
    }
    @Test void finalValidationRejectsAnActiveSwapUnderTheLock() throws Exception {
        init();
        store(data);
        error("invalid_store",()->locked(root,home,s->{
            assertThat(s.load().encode()).containsExactly(data.encode());
            Files.write(active,changed.encode());
            s.finishRead();
            return true;
        }));
        assertThat(read().encode()).containsExactly(changed.encode());
    }
}
