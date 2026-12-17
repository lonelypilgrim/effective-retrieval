package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.attribute.*;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class LinuxSourceGuardTest {
    @TempDir Path temp;
    Path root,file;
    @BeforeEach void setup() throws Exception {
        root=Files.createDirectory(temp.toRealPath().resolve("work"));
        file=Files.writeString(root.resolve("A.java"),"abc");
        Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
    }
    long openFds() throws Exception {
        try (var files=Files.list(Path.of("/proc/self/fd"))) {
            return files.filter(f -> {
                try {
                    String target=Files.readSymbolicLink(f).toString();
                    return target.startsWith(root.toString());
                } catch(IOException e) { return false; }
            }).count();
        }
    }
    @Test void descriptorPinsAndCloses() throws Exception {
        assertThat(LinuxSourceGuard.supported()).isTrue();
        assertThat(openFds()).isZero();
        try(var guard=new LinuxSourceGuard(); var work=guard.root(root)) {
            assertThat(openFds()).isOne();
            assertThat(Files.isSameFile(work.path(),root)).isTrue();
            try(var item=guard.child(work,"A.java",false)) {
                assertThat(openFds()).isEqualTo(2);
                assertThat(Files.isSameFile(item.path(),file)).isTrue();
                assertThat(item.stamp().size()).isEqualTo(3L);
                assertThat(item.stamp()).isEqualTo(item.stamp());
                assertThat(Files.readString(item.path())).isEqualTo("abc");
                guard.unchanged();
                var moved=Files.move(file,root.resolve("old"));
                Files.writeString(file,"other");
                assertThat(Files.isSameFile(item.path(),file)).isFalse();
                assertThat(Files.isSameFile(item.path(),moved)).isTrue();
                assertThat(Files.readString(item.path())).isEqualTo("abc");
                assertThat(Files.readString(file)).isEqualTo("other");
                assertThrows(IOException.class,guard::unchanged);
            }
            assertThat(openFds()).isOne();
            assertThrows(IOException.class,guard::unchanged);
        }
        assertThat(openFds()).isZero();
    }

    @Test void restoreDuringObservationStillFails() throws Exception {
        var last=Files.getLastModifiedTime(file);
        try(var guard=new LinuxSourceGuard();var dir=guard.root(root);var pin=guard.child(dir,"A.java",false)) {
            Files.writeString(file,"def");
            Files.writeString(file,"abc");
            Files.setLastModifiedTime(file,last);
            assertThat(Files.readString(pin.path())).isEqualTo("abc");
            assertThat(Files.size(file)).isEqualTo(3L);
            assertThat(Files.getLastModifiedTime(file)).isEqualTo(last);
            assertThrows(IOException.class,guard::unchanged);
            assertThrows(IOException.class,guard::unchanged);
        }
        try(var guard=new LinuxSourceGuard();var dir=guard.root(root)) {
            guard.unchanged();
            var other=Files.createFile(root.resolve("B.java"));
            Files.delete(other);
            assertThrows(IOException.class,guard::unchanged);
        }
        assertThat(openFds()).isZero();
    }

    @Test void refuseLinksIncludingParentSwaps() throws Exception {
        Path other=Files.createDirectory(temp.resolve("foreign"));
        Files.writeString(other.resolve("Other.java"),"outside");
        var link=Files.createSymbolicLink(root.resolve("soft"),file);
        var dirLink=Files.createSymbolicLink(root.resolve("redirect"),other);
        var alias=Files.createSymbolicLink(temp.resolve("alias"),root);
        try(var guard=new LinuxSourceGuard();var work=guard.root(root)) {
            assertThrows(IOException.class,()->guard.child(work,"soft",false));
            assertThrows(IOException.class,()->guard.child(work,"redirect",true));
            assertThrows(IOException.class,()->guard.child(work,"redirect/Other.java",false));
            assertThrows(IOException.class,()->guard.child(work,"..",true));
            assertThrows(IOException.class,()->guard.child(work,".",true));
            assertThrows(IOException.class,()->guard.child(work,"A.java",true));
            assertThrows(IOException.class,()->guard.root(alias));
            assertThrows(IOException.class,()->guard.root(dirLink));
            assertThrows(IOException.class,()->guard.root(link));
            assertThrows(IOException.class,()->guard.root(root.resolve("redirect/inner")));
            assertThrows(IOException.class,()->guard.root(Path.of("relative")));
            assertThrows(IOException.class,()->guard.root(root.resolve("../work")));
            assertThat(openFds()).isOne();
            Files.createLink(root.resolve("hard"),file);
            assertThrows(IOException.class,()->guard.child(work,"A.java",false));
            assertThrows(IOException.class,()->guard.child(work,"hard",false));
            assertThat(openFds()).isOne();
        }
        assertThat(openFds()).isZero();
    }

    @Test void modeChecksRejectAndReleaseAllRejectedFds() throws Exception {
        try(var guard=new LinuxSourceGuard();var work=guard.root(root)) {
            for (var unsafe:List.of("rw-rw----","rw-----w-","rwxrwxrwx")) {
                Files.setPosixFilePermissions(file,PosixFilePermissions.fromString(unsafe));
                assertThrows(IOException.class,()->guard.child(work,"A.java",false));
                assertThat(openFds()).isOne();
            }
            Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-r--r--"));
            try(var item=guard.child(work,"A.java",false)) {
                assertThat(Files.readString(item.path())).isEqualTo("abc");
            }
            assertThrows(IOException.class,guard::unchanged);
        }
        Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwxrwx---"));
        try(var guard=new LinuxSourceGuard()) {
            assertThrows(IOException.class,()->guard.root(root));
            assertThat(openFds()).isZero();
        }
    }

    @Test void ignoreOnlyPureReadsAndFailOnDirectoryReplacement() throws Exception {
        var child=Files.createDirectory(root.resolve("sub"));
        Files.setPosixFilePermissions(child,PosixFilePermissions.fromString("rwxr-xr-x"));
        try(var guard=new LinuxSourceGuard();var work=guard.root(root);var dir=guard.child(work,"sub",true)) {
            assertThat(openFds()).isEqualTo(2);
            assertThat(Files.isSameFile(dir.path(),child)).isTrue();
            assertThat(Files.readString(file)).isEqualTo("abc");
            guard.unchanged();
            var old=Files.move(child,root.resolve("replaced"));
            Files.createDirectory(child);
            assertThat(Files.isSameFile(dir.path(),child)).isFalse();
            assertThat(Files.isSameFile(dir.path(),old)).isTrue();
            assertThrows(IOException.class,guard::unchanged);
        }
        assertThat(openFds()).isZero();
    }

    @Test void deletedWatchedObjectCannotPassEndOfObservation() throws Exception {
        try(var guard=new LinuxSourceGuard()) {
            try(var work=guard.root(root);var watched=guard.child(work,"A.java",false)) {
                assertThat(Files.readString(watched.path())).isEqualTo("abc");
                guard.unchanged();
            }
            Files.delete(file);
            Files.delete(root);
            assertThrows(IOException.class,guard::unchanged);
            assertThrows(IOException.class,()->guard.root(root));
        }
        assertThat(openFds()).isZero();
    }

    @Test void overflowDuringAReadWithNoSurvivingChangeWithholdsItsAnswer() throws Exception {
        int capacity=Integer.parseInt(Files.readString(Path.of("/proc/sys/fs/inotify/max_queued_events")).trim());
        Assumptions.assumeTrue(capacity>0 && capacity<=65536,"bounded local kernel queue fixture");
        var project=new AgentProject(root,p->{throw new AssertionError();},Map.of(),List.of("open_source"),
                s->s.endsWith(".java"),s->false);
        var original=Files.getLastModifiedTime(file);
        var attrs=Files.getPosixFilePermissions(file);
        Path sibling=Files.writeString(root.resolve("noise.txt"),"a");
        var finished=new java.util.concurrent.atomic.AtomicBoolean();
        assertThrows(IOException.class,()->ReferenceTree.checked(project,"A.java",tree->{
            // chmod and write-close on the same existing non-source entry generate distinct events.
            for(int i=0;i<=capacity/2+1;i++) {
                Files.setPosixFilePermissions(sibling,attrs);
                Files.writeString(sibling,"b");
            }
            Files.writeString(sibling,"a");
            finished.set(true);
            return "withheld";
        }));
        assertThat(finished.get()).isTrue();
        assertThat(Files.readString(file)).isEqualTo("abc");
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(original);
        assertThat(openFds()).isZero();
        assertThat(ReferenceTree.checked(project,"A.java",tree->tree.sources().get("A.java")).toString()).isEqualTo("abc");
    }
}
