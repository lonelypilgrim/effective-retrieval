package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class AgentCapabilitiesTest {
    @TempDir Path folder;
    private static final String MODEL = "search_code_by_behavior";
    private static final List<String> ALL = List.of("er_lookup","find_callers","find_usages","open_source",
            "cite_source","er_project","navigate_java","find_change_tests","trace_service_candidates");
    private static final List<String> BASIC = ALL;
    private static final AgentCapabilities STRICT = new AgentCapabilities(true,true);
    private static final AgentCapabilities TEXT = new AgentCapabilities(true,false);
    private static final AgentCapabilities NONE = new AgentCapabilities(false,false);

    @Test void suggestOnlySelectedGraphOperations() {
        for (var cap : List.of(STRICT,TEXT,NONE)) {
            assertThat(cap.report(List.of("er_lookup","er_project"),false)).containsEntry("graphVerification","excluded");
            assertThat(cap.report(List.of("find_usages"),true)).containsEntry("graphVerification","excluded");
        }
        for(var tool : List.of("find_callers","navigate_java","find_change_tests","trace_service_candidates")) {
            var selection=List.of(tool);
            assertThat(STRICT.report(selection,false)).containsEntry("graphVerification","strict");
            assertThat(TEXT.report(selection,false)).containsEntry("graphVerification","sites");
            assertThat(NONE.report(selection,false)).containsEntry("graphVerification","unavailable");
        }
    }

    @Test void implicitMenuIsOrderedAndBounded() {
        assertThat(STRICT.defaults(false)).containsExactlyElementsOf(ALL);
        var expanded=new ArrayList<>(ALL);
        expanded.add(MODEL);
        assertThat(STRICT.defaults(true)).containsExactlyElementsOf(expanded);
    }

    @Test void textAndDiagnosticsRemainIndependentOfHome() {
        for (var cap : List.of(TEXT,NONE)) {
            assertThat(cap.defaults(false)).isEqualTo(cap.defaults(true));
            assertThat(cap.defaults(true)).doesNotContain(MODEL);
        }
        assertThat(TEXT.defaults(true)).containsExactlyElementsOf(BASIC);
        assertThat(NONE.defaults(true)).containsExactly("er_project");
    }

    @Test void availabilityNeverAuthorizesGrantOrIndex() {
        var names = new ArrayList<>(ALL);
        names.add(MODEL);
        var info = STRICT.report(names,true);
        assertThat(info).containsEntry("reason","ready").containsEntry("verification","strict");
        assertThat(info).containsEntry("next","use_enabled_tools");
        assertThat(info).containsEntry("references","eligible").containsEntry("semantic","conditional");
        Map<?,?> operations = (Map<?,?>)info.get("operations");
        assertThat(operations).hasSize(10);
        for (var name : ALL) assertThat(operations.get(name)).isEqualTo("eligible");
        assertThat(operations.get(MODEL)).isEqualTo("conditional");
        assertThat(info.toString()).doesNotContain("qwen","grant","home","/", "credential");
    }

    @Test void conditionalRequiresBothRoutes() {
        for (var cap : List.of(STRICT,TEXT,NONE)) {
            var missing = cap.report(List.of("er_project"),false);
            assertThat(missing).containsEntry("references","excluded").containsEntry("semantic","excluded");
            assertThat(missing.get("operations")).isEqualTo(Map.of("er_project","eligible"));
            var lookup = cap.report(List.of("er_lookup"),false);
            assertThat(lookup).containsEntry("references","excluded");
            assertThat(lookup).containsEntry("semantic","excluded");
            var cite = cap.report(List.of("er_lookup","cite_source"),false);
            assertThat(cite).containsEntry("semantic","excluded");
            assertThat(cite.get("references")).isEqualTo(cap.ordinary() ? "eligible" : "unsupported");
            var without = cap.report(List.of("open_source","er_lookup"),false);
            assertThat(without).containsEntry("semantic","unconfigured");
            assertThat(cap.report(List.of(MODEL,"open_source"),true)).containsEntry("semantic","excluded");
        }
    }

    @Test void explicitUnsupportedToolsAreReportedWithoutSuggestingExcludedOnes() {
        var all = new ArrayList<>(ALL);
        all.add(MODEL);
        all.add("resolve_symbol");
        var info = TEXT.report(all,true);
        assertThat(info).containsEntry("next","use_er_lookup").containsEntry("reason","strict_unavailable");
        assertThat(info).containsEntry("verification","file");
        assertThat(info).containsEntry("semantic","unsupported").containsEntry("references","eligible");
        var operations = (Map<?,?>)info.get("operations");
        assertThat(operations).hasSize(10);
        for (var name : all) {
            if (!name.equals("resolve_symbol"))
                assertThat(operations.get(name)).isEqualTo(BASIC.contains(name) ? "eligible" : "unsupported");
        }
        var restricted = TEXT.report(List.of("er_project","find_callers"),false);
        assertThat(restricted).containsEntry("next","check_environment");
        assertThat(restricted.toString()).doesNotContain("er_lookup");
        assertThat(restricted.get("operations")).isEqualTo(Map.of("er_project","eligible","find_callers","eligible"));
    }

    @Test void ordinaryFilesystemFailureGivesNoSearchAdvice() {
        var info = NONE.report(ALL,false);
        assertThat(info).containsEntry("reason","filesystem_unavailable");
        assertThat(info).containsEntry("next","restart_with_supported_root");
        assertThat(info).containsEntry("verification","unavailable");
        var operations = (Map<?,?>)info.get("operations");
        for (var name : ALL)
            assertThat(operations.get(name)).isEqualTo(name.equals("er_project") ? "eligible" : "unsupported");
    }

    @Test void probeIsReadOnlyAndLimitedToRoot() throws Exception {
        Path root = folder.toRealPath();
        assertThat(AgentCapabilities.probe(root.resolve("missing"))).isEqualTo(NONE);
        assertThat(root).isEmptyDirectory();
        var file = Files.createFile(root.resolve("Marker"));
        assertThat(AgentCapabilities.probe(file)).isEqualTo(NONE);
        assertThat(AgentCapabilities.probe(root.resolve("."))).isEqualTo(NONE);
        if (root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            assertThat(AgentCapabilities.probe(root).ordinary()).isTrue();
            var link = Files.createSymbolicLink(root.resolve("link"),root);
            assertThat(AgentCapabilities.probe(link)).isEqualTo(NONE);
            assertThat(AgentCapabilities.probe(root).ordinary()).isTrue();
            assertThat(Files.readSymbolicLink(link)).isEqualTo(root);
        }
        assertThat(file).isEmptyFile();
    }

    private AgentLookup scans(Path root) {
        var project=new AgentProject(root,p->{throw new AssertionError();},Map.of(),BASIC,
                n->true,n->false);
        return new AgentLookup(project,r->{throw new AssertionError();},(q,c)->{throw new AssertionError();});
    }

    private void assertRefused(AgentLookup scans, String code) {
        var plain=scans.lookup(Map.of("query","X.java","mode","file"));
        var usages=scans.usages(Map.of("name","X"));
        for (var answer : List.of(plain,usages)) {
            assertThat(answer).containsEntry("status","error");
            assertThat(answer).containsEntry("error",code);
            assertThat(answer).doesNotContainKeys("rows","verified","ref");
        }
    }

    @Test void replacementInvalidatesBothScansBeforeFilesystemChecks() throws Exception {
        var root=Files.createDirectory(folder.toRealPath().resolve("project"));
        var lookup=scans(root);
        Files.move(root,root.resolveSibling("saved"));
        assertRefused(lookup,"project_unavailable");
        Files.createDirectory(root);
        assertRefused(lookup,"project_unavailable");
    }

    @Test void unreadableRootCannotImplyEmptyResults() throws Exception {
        var root=folder.toRealPath();
        Assumptions.assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var lookup=scans(root);
        var permissions=Files.getPosixFilePermissions(root);
        try {
            Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("-wx------"));
            Assumptions.assumeFalse(Files.isReadable(root));
            assertThat(lookup.project().valid()).isTrue();
            assertRefused(lookup,"platform_unavailable");
        } finally { Files.setPosixFilePermissions(root,permissions); }
    }

    @Test void directoryListingWithoutSearchCannotAdvertiseScans() throws Exception {
        var root=folder.toRealPath();
        Assumptions.assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        var lookup=scans(root);
        var permissions=Files.getPosixFilePermissions(root);
        try {
            Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            Assumptions.assumeFalse(Files.isExecutable(root));
            assertThat(Files.isReadable(root)).isTrue();
            assertThat(lookup.project().valid()).isTrue();
            assertThat(AgentCapabilities.probe(root)).isEqualTo(NONE);
            assertRefused(lookup,"platform_unavailable");
        } finally { Files.setPosixFilePermissions(root,permissions); }
    }

    @Test void diagnosticsFollowChangingRootPermissions() throws Exception {
        Assumptions.assumeTrue(LinuxSourceGuard.supported());
        Path root=folder.toRealPath();
        var session=new AgentProject(root,p->{throw new AssertionError();},Map.of(),BASIC,
                n->true,n->false);
        assertThat(session.project(Map.of()).get("capabilities")).isEqualTo(STRICT.report(BASIC,false));
        var before=Files.getPosixFilePermissions(root);
        var writable=EnumSet.copyOf(before);
        writable.add(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE);
        try {
            Files.setPosixFilePermissions(root,writable);
            assertThat(session.project(Map.of()).get("capabilities")).isEqualTo(TEXT.report(BASIC,false));
            assertThat(session.project(Map.of("unknown",true))).containsOnlyKeys("error");
        } finally {Files.setPosixFilePermissions(root,before);}
        assertThat(session.project(Map.of()).get("capabilities")).isEqualTo(STRICT.report(BASIC,false));
        assertThat(root).isEmptyDirectory();
    }
}
