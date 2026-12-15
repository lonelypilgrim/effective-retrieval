package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupplementalPropertiesTest {
    private static final String WEB = "src/main/webapp/WEB-INF/";
    private static final String MAIN = "src/main/resources";
    private static final String LIMITED = "properties.discovery_limited";
    private static final String DENIED = "syntheticForbidden";
    private final PropertiesRetrievalPlugin plugin = new PropertiesRetrievalPlugin();
    @TempDir Path root;

    private Path write(String path, String text) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private ProjectProfile profile(Map<String,List<String>> roots) {
        return new ProjectProfile("default",root,List.of(),List.of(),Map.of(),List.of(),roots,"test",true);
    }

    private ExtractionContext context(ProjectProfile profile) {
        var context = new ExtractionContext(profile,null,plugin.indexInputFingerprint(profile));
        context.setPluginId("properties");
        return context;
    }

    private ExtractionContext defaults() {
        return context(profile(Map.of()));
    }

    private List<Artifact> run(ExtractionContext context) {
        return plugin.artifactExtractors().getFirst().extract(root,context);
    }

    private List<String> names(ExtractionContext context) {
        return run(context).stream().map(Artifact::name).toList();
    }

    private void limited(ExtractionContext context) {
        assertThat(context.diagnostics()).filteredOn(d -> d.code().equals(LIMITED)).hasSize(1);
        assertThat(context.diagnostics().toString().contains(DENIED)).isFalse();
    }

    @Test
    void directLocationsOnlyPreserveOrdinaryPathAndLine() throws Exception {
        write("app.properties","# local\nroot.setting=yes\n");
        write(MAIN+"/core.properties","core.setting=yes");
        write("conf/a.properties","flat.setting=1");
        write(WEB+"web.properties","web.setting=1");
        for (String other : List.of("conf/deep/q.properties","configs/no.properties","elsewhere/no.properties",
                "conf/.hidden.properties","conf/file.Properties","conf/key.properties.bak","conf/app.xml",
                ".private.properties",WEB+"classes/file.properties","src/test/webapp/WEB-INF/key.properties",
                "src/main/resources-other/app.properties")) write(other,"excluded="+DENIED);
        var c = defaults();
        var found = run(c);
        assertThat(found).extracting(Artifact::name).containsExactly(
                "core.setting","root.setting","flat.setting","web.setting");
        assertThat(found.get(1).sourceLocation()).isEqualTo("app.properties");
        assertThat(found.get(1).evidence().getFirst().lineStart()).isEqualTo(2);
        assertThat(found.get(2).sourceLocation()).isEqualTo("conf/a.properties");
        assertThat(found.getLast().sourceLocation()).isEqualTo(WEB+"web.properties");
        assertThat(run(c)).isEqualTo(found);
        assertThat(c.diagnostics()).isEmpty();
    }

    @Test
    void deriveModulesOnlyFromExactMainSuffixesAndIgnorePrunedAncestors() throws Exception {
        var roots = new ArrayList<String>();
        for (String prefix : List.of("m","services/m","target/m","out/m","build/m",".hidden/m","node_modules/m")) {
            roots.add(prefix+"/"+MAIN);
            write(prefix+"/"+WEB+"a.properties",prefix.startsWith("services") ? "first=yes" : "second=yes");
        }
        write("third/"+WEB+"b.properties","third=yes");
        write("ignored/"+WEB+"c.properties","fourth=no");
        var profile = profile(Map.of("resource.main",roots,"java.source",
                List.of("m/src/main/java","third/src/main/java","ignored/similar-src/main/java"),
                "java.test",List.of("ignored/src/test/java")));
        assertThat(run(context(profile))).extracting(Artifact::sourceLocation)
                .containsExactly("m/"+WEB+"a.properties","services/m/"+WEB+"a.properties","third/"+WEB+"b.properties");
    }

    @Test
    void resolvedOverlapNeverDoubleCountsApplicationFiles() throws Exception {
        write("conf/a.properties","name=one");
        write("conf/sub/a.properties","other=two");
        var p = profile(Map.of("resource.main",List.of("conf")));
        assertThat(names(context(p))).containsExactly("name","other");
    }

    @Test
    void onlyConfirmedAbsenceIsAuthority() throws Exception {
        write("root.properties","outside=1");
        write("resource/a.properties","inside=2");
        var legacy = new ProjectProfile("default",root,List.of(),List.of(),Map.of(),List.of(),
                Map.of("resource.main", List.of("resource")),"test");
        assertThat(names(context(legacy))).containsExactly("inside");
        assertThat(new PropertiesArtifactExtractor().extract(root,null)).isEmpty();
        var noFingerprint = new ExtractionContext(profile(Map.of()), null);
        assertThat(names(noFingerprint)).isEmpty();
        var unprofiled = defaults();
        assertThat(names(unprofiled)).containsExactly("outside");
        assertThat(unprofiled.indexInputFingerprint()).isNotBlank().isNotEqualTo(plugin.indexInputFingerprint(legacy));
    }

    @Test
    void filtersRunExactlyOnceBeforeReadingAndNeverReadDeniedContents() throws Exception {
        for (String name : List.of("kept","global","plugin","secret","notIncluded")) {
            write("conf/"+name+".properties",name.equals("kept") ? "kept=ok" : "="+DENIED);
        }
        var seen = new ArrayList<String>();
        var c = defaults();
        c.setSecretSkip(path -> { seen.add(path); return path.endsWith("secret.properties"); });
        c.setFileSelector(FileSelector.of(List.of("conf/*.properties"),List.of("conf/global.properties")));
        c.setPluginFileSelector(FileSelector.of(List.of("conf/kept.properties","conf/global.properties",
                "conf/plugin.properties"),List.of("conf/plugin.properties")));
        assertThat(names(c)).containsExactly("kept");
        assertThat(c.excludedFileCount()).isEqualTo(1);
        assertThat(c.pluginExcludedFileCount()).isEqualTo(2);
        assertThat(seen).containsExactly("conf/global.properties","conf/kept.properties","conf/notIncluded.properties",
                "conf/plugin.properties","conf/secret.properties");
        assertThat(c.diagnostics()).isEmpty();
    }

    @Test
    void skipLeafAndAncestorSymlinksEvenIfTargetIsInTree(@TempDir Path outside) throws Exception {
        var actual = write("other/inside.properties","inner=ignored");
        var external = Files.writeString(outside.resolve("x.properties"),"forbidden="+DENIED);
        Files.createSymbolicLink(root.resolve("in.properties"),actual);
        Files.createSymbolicLink(root.resolve("out.properties"),external);
        Files.createSymbolicLink(root.resolve("conf"),outside);
        Files.createSymbolicLink(root.resolve("broken.properties"),root.resolve("missing"));
        Files.createSymbolicLink(root.resolve("src"),root.resolve("other"));
        write("other/main/webapp/WEB-INF/key.properties","decoy=true");
        write("good.properties","control=ok");
        assertThat(names(defaults())).containsExactly("control");
    }

    @Test
    void replacingAnAncestorAfterAcceptanceRefusesWithoutFollowingIt(@TempDir Path outside) throws Exception {
        write("conf/test.properties","known=yes");
        Files.writeString(outside.resolve("test.properties"),"external="+DENIED);
        var c = defaults();
        c.setSecretSkip(path -> {
            try {
                Files.move(root.resolve("conf"),root.resolve("moved"));
                Files.createSymbolicLink(root.resolve("conf"),outside);
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
            return false;
        });
        assertThatThrownBy(() -> run(c)).isInstanceOf(IndexingAbort.class).hasMessageNotContaining(DENIED);
        assertThat(Files.isSymbolicLink(root.resolve("conf"))).isTrue();
        assertThat(c.diagnostics().toString().contains(DENIED)).isFalse();
        Files.delete(root.resolve("conf"));
        Files.move(root.resolve("moved"),root.resolve("conf"));
        assertThat(names(defaults())).containsExactly("known");
    }

    @Test
    void disappearanceBeforeResolutionIsNotOrdinarySelectorRejection() throws Exception {
        var missing = write("conf/b.properties","later=yes");
        write("conf/a.properties","first=yes");
        var c = defaults();
        c.setSecretSkip(path -> {
            if (path.endsWith("a.properties")) {
                try { Files.delete(missing); }
                catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
            return false;
        });
        assertThatThrownBy(() -> run(c)).isInstanceOf(IndexingAbort.class);
        assertThat(c.diagnostics()).extracting(d -> d.code()).contains("properties.unsafe_path");
        write("conf/b.properties","later=yes");
        assertThat(names(defaults())).containsExactly("first","later");
    }

    @Test
    void changingInventoryBetweenPlanningAndExtractionRefusesBeforeReads() throws Exception {
        write("conf/same.properties","known=yes");
        var c = defaults();
        c.setSecretSkip(path -> { throw new AssertionError("must reject inventory first"); });
        var added = write("conf/new.properties","new=yes");
        assertThat(defaults().indexInputFingerprint()).isNotEqualTo(c.indexInputFingerprint());
        assertThatThrownBy(() -> run(c)).isInstanceOf(IndexingAbort.class);
        Files.delete(added);
        assertThat(defaults().indexInputFingerprint()).isEqualTo(c.indexInputFingerprint());
        write("conf/same.properties","edited=longer");
        assertThat(defaults().indexInputFingerprint()).isEqualTo(c.indexInputFingerprint());
        assertThat(names(defaults())).containsExactly("edited");
    }

    @Test
    void boundedFileCountIsIndependentOfIncrementalFilter() throws Exception {
        for (int i=128;i>=0;i--) write("conf/k%03d.properties".formatted(i),"name"+i+"=yes");
        var all = defaults();
        var expected = IntStream.range(0,128).mapToObj(i -> "name"+i).toList();
        assertThat(names(all)).isEqualTo(expected);
        limited(all);
        var partial = defaults();
        partial.setFileSelector(FileSelector.of(List.of("conf/k128.properties"),List.of()));
        assertThat(names(partial)).isEmpty();
        limited(partial);
        Files.delete(root.resolve("conf/k000.properties"));
        var after = defaults();
        assertThat(after.indexInputFingerprint()).isNotEqualTo(all.indexInputFingerprint());
        assertThat(names(after)).hasSize(128).contains("name128").doesNotContain("name0");
        assertThat(after.diagnostics()).isEmpty();
    }

    @Test
    void overflowingDirectoryDropsItsWholeContributionButKeepsOtherLocations() throws Exception {
        write("conf/a.properties","inside=yes");
        write("kept.properties","outside=yes");
        for (int i=0;i<4095;i++) write("conf/"+i,"");
        var before = defaults();
        assertThat(names(before)).containsExactly("inside","outside");
        var extra = write("conf/4095","");
        var capped = defaults();
        assertThat(names(capped)).containsExactly("outside");
        limited(capped);
        assertThat(capped.indexInputFingerprint()).isNotEqualTo(before.indexInputFingerprint());
        Files.delete(extra);
        assertThat(names(defaults())).containsExactly("inside","outside");
    }

    @Test
    void sizeLineAndDeclarationCapsArePerFile() throws Exception {
        write("limit.properties","ok=yes\n#"+"x".repeat(262144-8));
        var c = defaults();
        assertThat(names(c)).containsExactly("ok");
        assertThat(c.diagnostics()).isEmpty();
        write("limit.properties","extra=yes\n#"+"x".repeat(262145-11));
        write("conf/allowed.properties","key\n".repeat(512));
        write("conf/overflow.properties","excluded\r".repeat(513));
        write("conf/dense.properties","x\n".repeat(131072));
        write("conf/crlf.properties","win\r\n".repeat(513));
        write("visible.properties","kept=1");
        var limited = defaults();
        assertThat(names(limited)).hasSize(513).containsOnly("key","kept").containsOnlyOnce("kept");
        limited(limited);
        assertThat(limited.indexInputFingerprint()).isNotEqualTo(c.indexInputFingerprint());
    }

    @Test
    void moduleCeilingIsLexicalAndOversizeRootSetDoesNotUseTraversalOrder() throws Exception {
        var list = new ArrayList<String>();
        for (int i=64;i>=0;i--) {
            String module = "app%02d".formatted(i);
            list.add(module+"/"+MAIN);
            write(module+"/"+WEB+"k.properties","name"+i+"=yes");
        }
        var c = context(profile(Map.of("resource.main",list)));
        var expected = IntStream.range(0,64).mapToObj(i -> "name"+i).toList();
        assertThat(names(c)).isEqualTo(expected);
        limited(c);
        var reversed = context(profile(Map.of("resource.main",list.reversed())));
        assertThat(names(reversed)).isEqualTo(expected);
        write("kept.properties","kept=ok");
        for (int i=65;i<2049;i++) list.add("extra"+i+"/"+MAIN);
        var oversized = context(profile(Map.of("resource.main",list)));
        assertThat(names(oversized)).containsExactly("kept");
        limited(oversized);
    }

    @Test
    void unsupportedFilesystemDoesNotFallBackToUnsafeOpens(@TempDir Path archives) throws Exception {
        try (var fs = FileSystems.newFileSystem(archives.resolve("test.zip"),Map.of("create","true"))) {
            root = fs.getPath("/");
            write("outside.properties","notAllowed="+DENIED);
            var c = defaults();
            assertThat(names(c)).isEmpty();
            limited(c);
        }
    }
}
