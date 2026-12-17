package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class FileVerificationTest {
    @TempDir Path dir;
    private Path root,source;
    private AgentReferences refs;
    private AgentLookup lookup;
    private final AtomicLong time=new AtomicLong();
    private final Map<String,Object> request=Map.of("query","src/A.java","references",true,
            "verification","file","mode","file");
    @BeforeEach void setup() throws Exception {
        root=Files.createDirectory(dir.toRealPath().resolve("root"));
        source=Files.writeString(Files.createDirectory(root.resolve("src")).resolve("A.java"),"one\ntwo\nthree\n");
        var project=new AgentProject(root,p->{throw new AssertionError("unexpected index access");},
                Map.of(),List.of("er_lookup","open_source","cite_source"),n->n.endsWith(".java"),n->false);
        lookup=new AgentLookup(project,q->{throw new AssertionError();},(q,c)->{throw new AssertionError();});
        refs=new AgentReferences(lookup,(id,text,line)->0,true,true,time::get);
    }
    private String issue() {
        var result=refs.lookup(request);
        assertThat(result).containsEntry("verification","file").containsEntry("status","matches");
        var row=ResponseJson.mapper().valueToTree(result).at("/rows/0");
        assertThat(row.at("/sourceRole").asText()).isEqualTo("preview");
        assertThat(row.at("/sourceLine").asInt()).isOne();
        assertThat(row.at("/path").asText()).isEqualTo("src/A.java");
        String token=row.at("/sourceRef").asText();
        assertThat(token).matches("[a-f0-9]{32}");
        return token;
    }
    private void refused(Map<String,Object> result,String code) {
        assertThat(result).containsOnlyKeys("error","status","next");
        assertThat(result).containsEntry("error",code).containsEntry("status","error");
        assertThat(result.toString()).doesNotContain("src/A.java","secret");
    }
    private String missing() {
        return AgentCapabilities.probe(root).strict()?"stale_reference":"references_unavailable";
    }
    private void stale(String token) {
        refused(refs.open(Map.of("ref",token)),"stale_reference");
        assertThat(refs.size()).isZero();
    }
    @Test void checkedFileModeSurvivesUnrelatedChangesAndRemainsAPreview() throws Exception {
        String ref=issue();
        Files.writeString(source.resolveSibling("New.java"),"secret");
        var result=refs.open(Map.of("ref",ref,"line",2,"before",0,"after",0));
        assertThat(result).containsEntry("status","source").containsEntry("verification","file");
        assertThat(result).containsEntry("sourceRole","preview").containsEntry("lines",List.of("two"));
        assertThat(result).containsEntry("dispatch","unknown").containsEntry("execution","unknown");
        assertThat(result).containsEntry("static",true).containsEntry("untrusted",true);
        assertThat(result).doesNotContainKeys("generation","id","snippet");
        assertThat(result.toString()).doesNotContain("secret");
        refused(refs.cite(Map.of("ref",ref,"role","declaration")),"stale_reference");
        refused(refs.open(Map.of("ref",ref,"verification","strict")),"invalid_request");
        refused(refs.open(Map.of("ref",ref,"statementQuery","call")),"invalid_request");
        assertThat(refs.size()).isOne();
        assertThat(refs.open(Map.of("ref",ref))).containsEntry("line",1);
        assertThat(root.resolve(".effective-retrieval")).doesNotExist();
    }

    @Test void selectionCannotChangeExistingModeOrOpenWithoutAConsumer() {
        for (Object value:List.of(false,1,"auto","portable","FILE","")) {
            var args=new HashMap<>(request);
            args.put("verification",value);
            refused(refs.lookup(args),"invalid_request");
        }
        var args=new HashMap<>(request);
        args.remove("references");
        refused(refs.lookup(args),"invalid_request");
        args.put("references",false);
        refused(refs.lookup(args),"invalid_request");
        for (String mode:List.of("literal","description","semantic")) {
            args.put("mode",mode);
            args.put("references",true);
            refused(refs.lookup(args),"invalid_request");
        }
        var citeOnly=new AgentReferences(lookup,null,false,true,time::get);
        refused(citeOnly.lookup(request),"references_unavailable");
        assertThat(citeOnly.size()).isZero();
        assertThat(refs.size()).isZero();
        refused(lookup.lookup(request),"invalid_request");
    }

    @Test void strictIsStillRequiredIfNoFileOption() throws Exception {
        var permissions=Files.getPosixFilePermissions(root);
        try {
            Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwxrwx---"));
            var implicit=new HashMap<>(request);
            implicit.remove("verification");
            refused(refs.lookup(implicit),"references_unavailable");
            implicit.put("verification","strict");
            refused(refs.lookup(implicit),"references_unavailable");
            assertThat(refs.size()).isZero();
            String token=issue();
            assertThat(refs.open(Map.of("ref",token))).containsEntry("verification","file");
            refs.clear();
            refused(refs.open(Map.of("ref",token)),"references_unavailable");
        } finally { Files.setPosixFilePermissions(root,permissions); }
    }

    @Test void expiresWithoutRenewal() {
        String token=issue();
        long limit=TimeUnit.MINUTES.toNanos(10);
        time.set(limit-1);
        assertThat(refs.open(Map.of("ref",token))).containsEntry("status","source");
        assertThat(refs.size()).isOne();
        time.set(limit);
        stale(token);
        String other=issue();
        assertThat(other).isNotEqualTo(token);
        refs.clear();
        assertThat(refs.size()).isZero();
        refused(refs.open(Map.of("ref",other)),missing());
    }

    @Test void fifoAppliesOnlyToSuccessfulResponses() {
        String oldest=issue(),second=issue();
        Set<String> ids=new HashSet<>(List.of(oldest,second));
        for(int i=2;i<256;i++) assertThat(ids.add(issue())).isTrue();
        assertThat(refs.size()).isEqualTo(256);
        var invalid=new HashMap<>(request);
        invalid.put("maxBytes",12);
        refused(refs.lookup(invalid),"invalid_request");
        assertThat(refs.open(Map.of("ref",oldest))).containsEntry("status","source");
        String last=issue();
        assertThat(refs.size()).isEqualTo(256);
        refused(refs.open(Map.of("ref",oldest)),missing());
        assertThat(refs.open(Map.of("ref",second))).containsEntry("status","source");
        assertThat(refs.open(Map.of("ref",last))).containsEntry("status","source");
    }

    @Test void sameLengthAndModificationTimeCannotHideNewContent() throws Exception {
        String token=issue();
        var stamp=Files.getLastModifiedTime(source);
        var length=Files.size(source);
        Files.writeString(source,"one\ntwo\nother\n");
        Files.setLastModifiedTime(source,stamp);
        assertThat(Files.size(source)).isEqualTo(length);
        assertThat(Files.getLastModifiedTime(source)).isEqualTo(stamp);
        stale(token);
        var fresh=issue();
        assertThat(refs.open(Map.of("ref",fresh)).toString()).contains("other");
    }

    @Test void replacementWithIdenticalBytesRevokesOldGrant() throws Exception {
        String token=issue();
        var old=Files.move(source,root.resolve("old"));
        Files.copy(old,source,StandardCopyOption.COPY_ATTRIBUTES);
        assertThat(Files.isSameFile(old,source)).isFalse();
        assertThat(Files.mismatch(old,source)).isEqualTo(-1);
        stale(token);
        assertThat(issue()).isNotEqualTo(token);
    }

    @Test void parentSymlinkCannotPreserveAuthority() throws Exception {
        String token=issue();
        var old=Files.move(source.getParent(),root.resolve("old"));
        Files.createSymbolicLink(source.getParent(),old);
        assertThat(Files.isSameFile(old.resolve("A.java"),source)).isTrue();
        stale(token);
        refused(refs.lookup(request),"selection_unavailable");
    }

    @Test void rootAliasIsNeverRebound() throws Exception {
        String token=issue();
        var old=Files.move(root,root.resolveSibling("old"));
        Files.createSymbolicLink(root,old);
        assertThat(Files.readString(source)).startsWith("one");
        stale(token);
        assertThat(lookup.project().valid()).isFalse();
        assertThatThrownBy(()->new AgentProject(root,null,Map.of(),List.of(),n->true,n->false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void newHardLinkOrSymlinkCannotSupplySource() throws Exception {
        String token=issue();
        Path linked=Files.createLink(dir.resolve("outside"),source);
        stale(token);
        refused(refs.lookup(request),"selection_unavailable");
        Files.delete(source);
        Files.createSymbolicLink(source,linked);
        refused(refs.lookup(request),"selection_unavailable");
        assertThat(refs.size()).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"","secret\u0000","secret\u2028","secret\u202e"})
    void hiddenControlsAndEmptySourcesAreNeverRendered(String value) throws Exception {
        String token=issue();
        Files.writeString(source,value);
        stale(token);
        refused(refs.lookup(request),"tree_incomplete");
        assertThat(refs.size()).isZero();
    }

    @Test void invalidEncodingAndOversizeFilesNeverIssue() throws Exception {
        Files.write(source,new byte[]{(byte)0xc3,0x28});
        refused(refs.lookup(request),"tree_incomplete");
        Files.write(source,new byte[(2<<20)+1]);
        refused(refs.lookup(request),"tree_incomplete");
        assertThat(refs.size()).isZero();
        Files.writeString(source,"x".repeat(4097));
        String token=issue();
        refused(refs.open(Map.of("ref",token)),"response_limit");
        assertThat(refs.size()).isOne();
    }
}
