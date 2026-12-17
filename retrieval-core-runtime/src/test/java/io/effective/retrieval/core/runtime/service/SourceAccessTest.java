package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class SourceAccessTest {
    @TempDir Path temp;
    Path root,dir,path;
    SourceAccess.File file;
    @BeforeEach void init() throws Exception {
        root=temp.toRealPath();
        dir=Files.createDirectory(root.resolve("dir"));
        path=Files.writeString(dir.resolve("A.java"),"abc");
        file=SourceAccess.file(path);
    }

    @ParameterizedTest
    @ValueSource(strings={"", ".", "..","a.", "a ", " ", "a:b","x:y.java","C:drive","\\\\host",
            "a/b","a\\b","\n","a\u0000b","a\ufffdb","\u007f"})
    void ambiguousNamesAreRejected(String input) {
        assertThat(SourceAccess.component(input)).isFalse();
        assertThat(SourceAccess.component("X.java")).isTrue();
        assertThat(SourceAccess.component("caf\u00e9.java")).isTrue();
        assertThat(SourceAccess.component("cafe\u0301.java")).isTrue();
        assertThat(SourceAccess.component("A b.java")).isTrue();
    }

    @Test void exactScopeHasIndependentBound() throws Exception {
        var names=Collections.nCopies(49999,Path.of("other"));
        var entries=new ArrayList<>(names);
        entries.add(Path.of("Requested"));
        var budget=new SourceAccess.Budget();
        budget.exact(entries,"Requested");
        assertThatThrownBy(()->budget.exact(List.of(Path.of("child")),"child")).isInstanceOf(IOException.class);
        entries.add(0,Path.of("extra"));
        assertThatThrownBy(()->new SourceAccess.Budget().exact(entries,"Requested")).isInstanceOf(IOException.class);
        assertThatThrownBy(()->new SourceAccess.Budget().exact(entries,"otherx")).isInstanceOf(IOException.class);
        var unicode=List.of(Path.of("Case"),Path.of("cafe\u0301"));
        assertThatThrownBy(()->new SourceAccess.Budget().exact(unicode,"case")).isInstanceOf(IOException.class);
        assertThatThrownBy(()->new SourceAccess.Budget().exact(List.of(Path.of("X")),"Y")).isInstanceOf(IOException.class);
        new SourceAccess.Budget().exact(unicode,"Case");
    }

    @Test void missingIdentitiesAreNeverEvidence() {
        assertThatThrownBy(()->SourceAccess.file(Path.of("file"))).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.key(null)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.key("")).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.key(" ")).isInstanceOf(IOException.class);
        assertThatCode(()->SourceAccess.key(3L)).doesNotThrowAnyException();
    }

    @Test void missingViewsCannotGrantCapability() throws Exception {
        var zip=root.resolve("pack.zip");
        try(var fs=FileSystems.newFileSystem(zip,Map.of("create","true"))) {
            var virtual=fs.getPath("/");
            var source=Files.writeString(fs.getPath("/A.java"),"virtual");
            assertThat(AgentCapabilities.probe(virtual).ordinary()).isFalse();
            assertThatThrownBy(()->SourceAccess.file(source)).isInstanceOf(IOException.class);
            assertThatThrownBy(()->new AgentProject(virtual,null,Map.of(),List.of(),n->true,n->false))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(Files.readString(source)).isEqualTo("virtual");
        }
    }

    @Test void channelReadsExactlyTheObservedLengthAndClosesIdempotently() throws Exception {
        assertThat(file.size()).isEqualTo(3);
        assertThatThrownBy(()->file.open(2)).isInstanceOf(IOException.class);
        var stream=file.open(3);
        assertThat(stream.read()).isEqualTo('a');
        assertThat(stream.readNBytes(3)).containsExactly((byte)'b',(byte)'c');
        assertThat(stream.read()).isEqualTo(-1);
        assertThat(stream.read(new byte[3])).isEqualTo(-1);
        stream.close();
        assertThatCode(stream::close).doesNotThrowAnyException();
        assertThat(Files.readString(path)).isEqualTo("abc");
    }

    @Test void growthIsCappedEvenIfItHappensInsideTheRead() throws Exception {
        var stream=file.open(3);
        Files.writeString(path,"def",StandardOpenOption.APPEND);
        assertThat(stream.readAllBytes()).containsExactly("abc".getBytes());
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(20)).isInstanceOf(IOException.class);
        assertThat(SourceAccess.file(path).size()).isEqualTo(6);
    }

    @Test void replacementBetweenListingAndOpenCannotSupplyBytes() throws Exception {
        Files.move(path,dir.resolve("old"));
        Files.writeString(path,"xyz");
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        assertThat(SourceAccess.file(path)).isNotEqualTo(file);
        try (var fresh=SourceAccess.file(path).open(3)) {
            assertThat(fresh.readAllBytes()).containsExactly("xyz".getBytes());
        }
    }

    @Test void replacementWhileChannelIsOpenInvalidatesResult() throws Exception {
        var stream=file.open(3);
        Files.move(path,dir.resolve("old"));
        Files.writeString(path,"xyz");
        assertThat(stream.readAllBytes()).containsExactly("abc".getBytes());
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThat(Files.readString(path)).isEqualTo("xyz");
        assertThat(Files.readString(dir.resolve("old"))).isEqualTo("abc");
    }

    @Test void evenTheSameLeafInANewParentInvalidatesObservation() throws Exception {
        var stream=file.open(3);
        var old=Files.move(dir,root.resolve("old"));
        Files.createDirectory(dir);
        Files.move(old.resolve("A.java"),path);
        assertThat(Files.readString(path)).isEqualTo("abc");
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
    }

    @Test void parentAliasCannotRedirectARead() throws Exception {
        var stream=file.open(3);
        var old=Files.move(dir,root.resolve("old"));
        Files.createSymbolicLink(dir,old);
        assertThat(Files.readString(path)).isEqualTo("abc");
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.file(path)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->IncomingEvidence.digest(path)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
    }

    @Test void changingPermissionsInvalidatesReadsEvenWithIdenticalContent() throws Exception {
        var stream=file.open(3);
        var before=Files.getPosixFilePermissions(path);
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("r--------"));
        assertThat(Files.getPosixFilePermissions(path)).isNotEqualTo(before);
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        assertThat(Files.readString(path)).isEqualTo("abc");
    }

    @Test void addingSecondNameInvalidatesLeaseAndAllEvidenceRoutes() throws Exception {
        var stream=file.open(3);
        var linked=Files.createLink(root.resolve("second"),path);
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.file(linked)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->IncomingEvidence.digest(path)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->IncomingEvidence.parser(linked,1024)).isInstanceOf(IOException.class);
        assertThat(Files.isSameFile(linked,path)).isTrue();
    }

    @Test void closingParserRequiresUnchangedEvidence() throws Exception {
        try (var gz=new GZIPOutputStream(Files.newOutputStream(path))) {
            gz.write("[1,2,3]".getBytes());
        }
        var p=IncomingEvidence.parser(path,1024);
        assertThat(p.nextToken().name()).isEqualTo("START_ARRAY");
        Files.move(path,root.resolve("before.gz"));
        Files.writeString(path,"ignored");
        assertThatThrownBy(p::close).isInstanceOf(IOException.class);
        assertThat(Files.readString(path)).isEqualTo("ignored");
    }

    @Test void digestReadsRegularFileOnly() throws Exception {
        assertThat(IncomingEvidence.digest(path))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        var alias=Files.createSymbolicLink(dir.resolve("alias"),path);
        assertThatThrownBy(()->IncomingEvidence.digest(alias)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->IncomingEvidence.digest(dir)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->IncomingEvidence.digest(dir.resolve("missing"))).isInstanceOf(IOException.class);
        assertThatThrownBy(()->SourceAccess.file(alias)).isInstanceOf(IOException.class);
    }

    @Test void truncatedSourceCannotReturnItsPrefixAsComplete() throws Exception {
        var stream=file.open(3);
        Files.writeString(path,"a");
        assertThat(stream.read()).isEqualTo('a');
        assertThatThrownBy(stream::read).isInstanceOf(IOException.class);
        assertThatThrownBy(stream::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        assertThat(SourceAccess.file(path).size()).isOne();
    }

    @Test void emptyFilesAndZeroLengthRequestsRespectInputStreamBounds() throws Exception {
        Files.writeString(path,"");
        var zero=SourceAccess.file(path);
        assertThat(zero.size()).isZero();
        try(var stream=zero.open(0)) {
            assertThat(stream.read(new byte[1],1,0)).isZero();
            assertThat(stream.read()).isEqualTo(-1);
            assertThat(stream.readNBytes(2)).isEmpty();
            assertThat(stream.transferTo(OutputStream.nullOutputStream())).isZero();
            assertThatThrownBy(()->stream.read(new byte[1],1,2)).isInstanceOf(IndexOutOfBoundsException.class);
        }
        assertThatThrownBy(()->zero.open(-1)).isInstanceOf(IOException.class);
    }

    @Test void observedDirectoryTimestampChangeInvalidatesAnOpenChannel() throws Exception {
        var before=Files.getLastModifiedTime(dir);
        var in=file.open(3);
        Files.createFile(dir.resolve("New.java"));
        // Two creations can share the same filesystem timestamp.
        Files.setLastModifiedTime(dir,FileTime.fromMillis(before.toMillis()-5000));
        assertThat(Files.getLastModifiedTime(dir)).isNotEqualTo(before);
        assertThat(in.readNBytes(2)).containsExactly("ab".getBytes());
        assertThatThrownBy(in::close).isInstanceOf(IOException.class);
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        assertThat(SourceAccess.file(path)).isNotEqualTo(file);
        assertThatCode(in::close).doesNotThrowAnyException();
    }

    @Test void changingParentPermissionsInvalidatesObservation() throws Exception {
        var in=file.open(3);
        var before=Files.getPosixFilePermissions(dir);
        try {
            Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("r-x------"));
            assertThat(Files.getPosixFilePermissions(dir)).isNotEqualTo(before);
            assertThat(in.read()).isEqualTo('a');
            assertThatThrownBy(in::close).isInstanceOf(IOException.class);
            assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        } finally {
            Files.setPosixFilePermissions(dir,before);
        }
    }

    @Test void directoryMutationInsideAVisitInvalidatesTheEntireListing() throws Exception {
        List<String> seen=new ArrayList<>();
        assertThatThrownBy(()->SourceAccess.walk(root,".",false,(name,item,explicit)->{
            seen.add(name);
            Files.move(item.path(),root.resolve("renamed"));
        })).isInstanceOf(IOException.class);
        assertThat(seen).containsExactly("dir/A.java");
        assertThat(path).doesNotExist();
        assertThat(root.resolve("renamed")).hasContent("abc");
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
    }

    @Test void preflightAndDiscoveryTreatExcludedLinksDifferently() throws Exception {
        Files.createSymbolicLink(root.resolve(".private"),dir);
        Files.createSymbolicLink(root.resolve("build"),dir);
        List<String> seen=new ArrayList<>();
        SourceAccess.walk(root,null,false,(name,item,explicit)->{
            assertThat(explicit).isFalse();
            assertThat(item.path()).isEqualTo(path);
            seen.add(name);
        });
        assertThat(seen).containsExactly("dir/A.java");
        assertThatThrownBy(()->SourceAccess.walk(root,null,true,(n,f,e)->{})).isInstanceOf(IOException.class);
        for(String scope:List.of(".private","build","build/A.java",".private/A.java")) {
            assertThatThrownBy(()->SourceAccess.walk(root,scope,false,(n,f,e)->fail("excluded entry")))
                    .isInstanceOf(IOException.class);
        }
    }

    @Test void exactNamesCannotBeInterpretedAsNestedPaths() throws Exception {
        List<String> seen=new ArrayList<>();
        SourceAccess.walk(root,"dir/A.java",false,(name,item,explicit)-> {
            assertThat(explicit).isTrue();
            assertThat(item).isEqualTo(file);
            seen.add(name);
        });
        assertThat(seen).containsExactly("dir/A.java");
        for(String scope:List.of("dir/A.java/X","dir/","dir//A.java","dir/../dir","/dir/A.java",
                "../dir/A.java","//host/share","C:\\dir\\A.java","dir/A.java:stream","dir/.".repeat(33))) {
            assertThatThrownBy(()->SourceAccess.walk(root,scope,false,(n,f,e)->fail("escaped scope")))
                    .as(scope).isInstanceOf(IOException.class);
        }
    }

    @Test void sourceReadRejectsLeafSymlinkAfterDiscovery() throws Exception {
        Files.move(path,root.resolve("other"));
        Files.createSymbolicLink(path,root.resolve("other"));
        assertThatThrownBy(()->file.open(3)).isInstanceOf(IOException.class);
        var skipped=new ArrayList<String>();
        SourceAccess.walk(root,"dir",false,(name,item,explicit)->{
            assertThat(item).isNull();
            assertThat(explicit).isFalse();
            skipped.add(name);
        });
        assertThat(skipped).containsExactly("dir/A.java");
        assertThatThrownBy(()->SourceAccess.walk(root,"dir/A.java",false,(n,f,e)->fail("unsafe entry")))
                .isInstanceOf(IOException.class);
    }
}
