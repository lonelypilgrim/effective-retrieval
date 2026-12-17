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
class ReferenceTreeTest {
    @TempDir Path temp;
    AgentProject project;
    Path root,src,path;
    @BeforeEach void setUp() throws Exception {
        root=temp.toRealPath();
        src=Files.createDirectory(root.resolve("src"));
        path=Files.writeString(src.resolve("A.java"),"first\r\nsecond\rlast\n");
        for(Path dir:List.of(root,src)) Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("rwx------"));
        protect(path);
        project=new AgentProject(root,p->{throw new AssertionError("preview accessed publication");},
                Map.of(),List.of("open_source"),name->name.endsWith(".java"),s->false);
    }
    Path protect(Path p) throws Exception {
        return Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));
    }
    ReferenceTree view(String name) throws Exception {
        return ReferenceTree.checked(project,name,t->t);
    }
    @Test void selectedBytesAndPins() throws Exception {
        var a=view("src/A.java");
        assertThat(a.generation()).isEmpty();
        assertThat(a.sources()).containsOnlyKeys("src/A.java");
        assertThat(a.sources().get("src/A.java")).isEqualTo("first\nsecond\nlast\n");
        assertThat(a.pin()).matches("sha256:[0-9a-f]{64}");
        assertThat(view("src/A.java").pin()).isEqualTo(a.pin());
        assertThrows(UnsupportedOperationException.class,()->a.sources().put("other",""));
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
        var old=Files.getLastModifiedTime(path);
        Files.writeString(path,"first\r\nsecond\rlast!");
        Files.setLastModifiedTime(path,old);
        var b=view("src/A.java");
        assertThat(b.pin()).isNotEqualTo(a.pin());
        assertThat(b.sources().get("src/A.java")).isEqualTo("first\nsecond\nlast!");
        Files.delete(path);
        protect(Files.writeString(path,"first\r\nsecond\rlast\n"));
        Files.setLastModifiedTime(path,old);
        var replaced=view("src/A.java");
        assertThat(replaced.pin()).isNotIn(a.pin(),b.pin());
        assertThat(replaced.sources()).isEqualTo(a.sources());
    }

    @Test void alterationDuringUseWithholdsComputedResult() throws Exception {
        var before=Files.readString(path);
        var old=Files.getLastModifiedTime(path);
        assertThrows(IOException.class,()->ReferenceTree.checked(project,"src/A.java",tree->{
            assertThat(tree.sources()).containsKey("src/A.java");
            Files.writeString(path,"replace");
            Files.writeString(path,before);
            Files.setLastModifiedTime(path,old);
            return "withheld";
        }));
        assertThat(Files.readString(path)).isEqualTo(before);
        assertThat(Files.getLastModifiedTime(path)).isEqualTo(old);
        assertThrows(IOException.class,()->ReferenceTree.checked(project,"src/A.java",tree->{
            Files.delete(path);
            return "withheld";
        }));
        assertThat(path).doesNotExist();
        assertThrows(IOException.class,()->view("src/A.java"));
    }

    @Test void refusesUnsupportedAndExcludedInputs() throws Exception {
        protect(Files.writeString(src.resolve("Shown.java"),"x\t😀"));
        protect(Files.writeString(src.resolve("Other.txt"),"x"));
        protect(Files.writeString(src.resolve(".hidden.java"),"x"));
        protect(Files.writeString(src.resolve("B:ad.java"),"x"));
        for(String name:List.of("out","build",".hidden","target","node_modules")) {
            var sub=Files.createDirectory(root.resolve(name));
            Files.setPosixFilePermissions(sub,PosixFilePermissions.fromString("rwx------"));
            protect(Files.writeString(sub.resolve("A.java"),"x"));
            assertThrows(IOException.class,()->view(name+"/A.java"));
        }
        for(String invalid:List.of("src/Other.txt","src/.hidden.java","src/B:ad.java","src/../src/A.java",
                "src//A.java","/src/A.java","./src/A.java","src\\A.java","src/A.java/","src","A.java",""))
            assertThrows(IOException.class,()->view(invalid),invalid);
        assertThat(view("src/Shown.java").sources()).containsEntry("src/Shown.java","x\t😀");
        for(String invalid:List.of("","\u0000","x\u0001","x\u007f","x\u202e","x\u2066","x\u200f","x\u2028")) {
            Files.writeString(path,invalid);
            assertThrows(IOException.class,()->view("src/A.java"));
        }
        Files.write(path,new byte[]{(byte)0xff});
        assertThrows(IOException.class,()->view("src/A.java"));
        Files.writeString(path,"x".repeat(2<<20));
        assertThat(view("src/A.java").sources().get("src/A.java").length()).isEqualTo(2<<20);
        Files.writeString(path,"y",StandardOpenOption.APPEND);
        assertThrows(IOException.class,()->view("src/A.java"));
        assertThat(view("src/Shown.java").sources()).hasSize(1);
    }

    @Test void refusesUnsafeComponentsAndBrokenOwnership() throws Exception {
        var outside=protect(Files.writeString(root.resolve("other.java"),"foreign"));
        var link=Files.createSymbolicLink(src.resolve("link.java"),outside);
        assertThrows(IOException.class,()->view("src/link.java"));
        Files.delete(link);
        Files.createLink(link,outside);
        assertThrows(IOException.class,()->view("src/link.java"));
        assertThrows(IOException.class,()->view("other.java"));
        Files.delete(link);
        assertThat(view("other.java").sources()).containsEntry("other.java","foreign");
        Files.createSymbolicLink(root.resolve("alias"),src);
        assertThrows(IOException.class,()->view("alias/A.java"));
        Files.setPosixFilePermissions(src,PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(IOException.class,()->view("src/A.java"));
        assertThat(view("other.java").sources()).containsEntry("other.java","foreign");
        Files.setPosixFilePermissions(src,PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-rw----"));
        assertThrows(IOException.class,()->view("src/A.java"));
        protect(path);
        Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwxr-xrwx"));
        assertThrows(IOException.class,()->view("src/A.java"));
        assertThrows(IOException.class,()->view("other.java"));
    }

    @Test void selectedStringsArePinnedAndReleasedWithTheGuard() throws Exception {
        try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard)) {
            register(selected,guard,"src/A.java");
            assertThat(selected.used()).isZero();
            String expected=selected.apply("src/A.java");
            assertThat(expected).isEqualTo("first\nsecond\nlast\n");
            assertThat(selected.used()).isEqualTo(Files.size(path));
            assertThat(selected.apply("src/A.java")).isSameAs(expected);
            assertThat(selected.used()).isEqualTo(Files.size(path));
            selected.finish();
            assertThat(selected.used()).isZero();
            assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java"));
        }
    }
    void register(SelectedSources selected,LinuxSourceGuard guard,String key) throws Exception {
        try(var directory=guard.root(root);var folder=guard.child(directory,"src",true);
            var file=guard.child(folder,Path.of(key).getFileName().toString(),false)) {
            var hash=io.effective.retrieval.core.runtime.index.FileFactCache.contentHash(Files.readAllBytes(root.resolve(key)));
            selected.record(key,file.stamp(),hash);
        }
    }
    @Test void failedSelectionPoisonsCaughtReadsAndForbidsRetry() throws Exception {
        for(String reason:List.of("digest","grow","replace","missing","unsafe","unrecorded")) {
            Files.writeString(path,"class A {}");
            protect(path);
            try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard)) {
                register(selected,guard,"src/A.java");
                String key="src/A.java";
                switch(reason) {
                    case "digest" -> Files.writeString(path,"class B {}");
                    case "grow" -> Files.writeString(path,"x".repeat((2<<20)+1),StandardOpenOption.APPEND);
                    case "replace" -> {
                        Files.move(path,path.resolveSibling("old"));
                        protect(Files.writeString(path,"class A {}"));
                    }
                    case "missing" -> Files.delete(path);
                    case "unsafe" -> Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-rw----"));
                    case "unrecorded" -> key="src/../src/A.java";
                }
                String selectedKey=key;
                assertThrows(IllegalArgumentException.class,()->selected.apply(selectedKey));
                assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java"));
                assertThrows(IOException.class,selected::finish);
            }
        }
    }
    @Test void noSharedAuthorityWhileActiveOrAfterClose() throws Exception {
        try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard);
            var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            register(selected,guard,"src/A.java");
            var first=selected.apply("src/A.java");
            assertThat(first).startsWith("first");
            var denied=pool.submit(()->assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java")));
            assertThat(denied.get(5,java.util.concurrent.TimeUnit.SECONDS)).isNotNull();
            assertThrows(IOException.class,selected::finish);
            selected.close();
            var after=pool.submit(()->assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java")));
            assertThat(after.get(5,java.util.concurrent.TimeUnit.SECONDS)).isNotNull();
            assertThat(selected.used()).isZero();
        }
    }
    @Test void distinctSelectionsHaveTheirOwnBoundedBudget() throws Exception {
        String large="x".repeat(2<<20);
        try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard)) {
            for(int i=0;i<17;i++) {
                String name="src/Input"+i+".java";
                protect(Files.writeString(root.resolve(name),large));
                register(selected,guard,name);
                if(i==16) {
                    assertThrows(IllegalArgumentException.class,()->selected.apply(name));
                    assertThrows(IOException.class,selected::finish);
                } else {
                    var value=selected.apply(name);
                    assertThat(value.length()).isEqualTo(2<<20);
                    assertThat(selected.apply(name)).isSameAs(value);
                    assertThat(selected.used()).isEqualTo((i+1)*(2<<20));
                }
            }
        }
    }

    @Test void exactRawDigestIsRequiredEvenForTheSameStamp() throws Exception {
        String normalized="first\nsecond\nlast\n";
        try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard);
            var directory=guard.root(root);var folder=guard.child(directory,"src",true);
            var file=guard.child(folder,"A.java",false)) {
            var stamp=file.stamp();
            var wrong=io.effective.retrieval.core.runtime.index.FileFactCache.contentHash(normalized.getBytes(UTF_8));
            selected.record("src/A.java",stamp,wrong);
            assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java"));
            assertThat(file.stamp()).isEqualTo(stamp);
            assertThat(selected.used()).isEqualTo(stamp.size());
            assertThrows(IOException.class,selected::finish);
        }
    }
    @Test void selectionAfterClosureNeverRetainsOrReopensBytes() throws Exception {
        try(var guard=new LinuxSourceGuard();var selected=new SelectedSources(project,guard)) {
            register(selected,guard,"src/A.java");
            selected.finish();
            Files.delete(path);
            assertThrows(IllegalArgumentException.class,()->selected.apply("src/A.java"));
            assertThat(selected.used()).isZero();
            assertThrows(IOException.class,selected::finish);
        }
    }
}
