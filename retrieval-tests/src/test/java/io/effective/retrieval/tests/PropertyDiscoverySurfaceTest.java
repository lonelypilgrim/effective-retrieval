package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Sequential
class PropertyDiscoverySurfaceTest {
    private static final String TOKEN = "zyxtestmaskedvalue";
    private static final String DENIED = "zyxtestunselected";
    private static final String CONTROL = "zyxtestpublicvalue";
    private static final String ID = "config.property:rocket.port";
    @TempDir Path root;

    private void write(String file, String content) throws Exception {
        Files.createDirectories(root.resolve(file).getParent());
        Files.writeString(root.resolve(file),content);
    }

    private static boolean clean(String value) {
        String text = value.toLowerCase(Locale.ROOT);
        return !text.contains(TOKEN) && !text.contains(DENIED);
    }

    private static void requireClean(String value) {
        assertThat(clean(value)).as("synthetic protected or excluded material escaped").isTrue();
    }

    private static String cli(RetrievalCliFacade cli, String cmd, String query) throws Exception {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();
        try (var out = new PrintStream(stdout,true,StandardCharsets.UTF_8);
             var err = new PrintStream(stderr,true,StandardCharsets.UTF_8)) {
            int status = JavaRetrievalCli.execute(new String[]{cmd,query,"--format","json"},cli,out,err);
            requireClean(stdout.toString(StandardCharsets.UTF_8));
            requireClean(stderr.toString(StandardCharsets.UTF_8));
            assertThat(status).isZero();
        }
        return stdout.toString(StandardCharsets.UTF_8);
    }

    private void inspectLucene() throws Exception {
        var lucene = IndexingCoordinator.workspacePath(root).resolve("lucene/artifacts");
        boolean sawStored = false;
        boolean sawTerm = false;
        try (var directory = FSDirectory.open(lucene); var reader = DirectoryReader.open(directory)) {
            var fields = reader.storedFields();
            for (int i=0; i<reader.maxDoc(); i++) {
                var doc = fields.document(i);
                requireClean(doc.toString());
                sawStored |= String.valueOf(doc.get("searchableText")).contains(CONTROL);
                for (var field : doc.getFields()) {
                    if (field.stringValue()!=null) requireClean(field.stringValue());
                    if (field.binaryValue()!=null) {
                        var value = field.binaryValue();
                        requireClean(new String(value.bytes,value.offset,value.length,StandardCharsets.ISO_8859_1));
                    }
                }
            }
            for (var leaf : reader.leaves()) {
                for (var field : leaf.reader().getFieldInfos()) {
                    var terms = leaf.reader().terms(field.name);
                    if (terms == null) continue;
                    var iterator = terms.iterator();
                    for (var term = iterator.next(); term != null; term = iterator.next()) {
                        String value = term.utf8ToString();
                        requireClean(value);
                        sawTerm |= value.contains(CONTROL);
                    }
                }
            }
        }
        assertThat(sawTerm).isTrue();
        assertThat(sawStored).isTrue();
    }

    private void check(String expected, int line) throws Exception {
        var service = RetrievalRuntimeFactory.localDefault().create(root);
        try (var cli = new RetrievalCliFacade(service)) {
            var status = service.indexProject(root);
            requireClean(String.valueOf(status));
            var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
            graph.artifacts().forEach(a -> requireClean(a.toString()));
            graph.linksUnboundedScan().forEach(l -> requireClean(l.toString()));
            var property = graph.artifact(ID).orElseThrow();
            assertThat(property.sourceLocation()).isEqualTo(expected);
            assertThat(property.evidence().getFirst().lineStart()).isEqualTo(line);
            assertThat(property.fields().get("value")).isEqualTo(CONTROL);
            assertThat(graph.artifact("config.property:forbidden")).isEmpty();
            assertThat(graph.artifact("config.property:access.token").orElseThrow().fields())
                    .containsEntry("value","[REDACTED]");
            var facade = new McpRetrievalFacade(service);
            var search = new SearchArtifactsTool(facade);
            var result = search.handle(Map.of("query","rocket.port","detailLevel","full"));
            requireClean(result.toString());
            assertThat(result.data().stream().limit(10).anyMatch(row -> row.toString().contains(ID))).isTrue();
            var get = new GetArtifactTool(facade);
            String details = ResponseJson.toJson(GetArtifactTool.toPayload(get.handle(Map.of("artifactId",ID))));
            requireClean(details);
            assertThat(details).contains(expected, CONTROL);
            String secret = "config.property:access.token";
            var protectedDetail = ResponseJson.toJson(GetArtifactTool.toPayload(get.handle(Map.of("artifactId",secret))));
            requireClean(protectedDetail);
            assertThat(protectedDetail).contains("[REDACTED]");
            assertThat(cli(cli,"search","rocket.port")).contains(ID);
            assertThat(cli(cli,"get",secret)).contains("[REDACTED]");
            assertThat(cli(cli,"get",ID)).contains(expected,CONTROL);
            inspectLucene();
        } finally {
            service.release();
        }
    }

    @Test
    void protectedAndExcludedDataDoNotEnterTermsStoredValuesOrClients() throws Exception {
        assertThat(clean(TOKEN.toUpperCase(Locale.ROOT))).isFalse();
        assertThat(clean("prefix "+DENIED)).isFalse();
        assertThat(clean(CONTROL)).isTrue();
        String file = "conf/flight.properties";
        write("conf/nested/raw.properties","forbidden="+DENIED);
        write(file,"access.token=\\\n " + TOKEN + "\nrocket.port="+CONTROL);
        check(file,3);
        write(file,"# moved\nrocket.port="+CONTROL+"\naccess.token "+TOKEN);
        check(file,2);
        write(file,"rocket.port=" + CONTROL + "\n\\\n# note\\\naccess.token=" + TOKEN
                + "\n\\\n! comment\\\npassword=" + TOKEN + "\ndb password=" + TOKEN
                + "\n" + (char) 0x0b + "#password=\\\n" + TOKEN
                + "\n" + (char) 0x0b + "!password=\\\n" + TOKEN);
        check(file,1);
    }

    @Test
    void explicitRestrictionsAndCustomRedactionControlEverySurface() throws Exception {
        String file = "allowed/main.properties";
        write("retrieval-profile.yml","exclude: ['allowed/rejected.properties']\npluginSettings:\n"
                +"  properties:\n    roots: [allowed]\n    include: ['allowed/*.properties']\n"
                +"    exclude: ['allowed/also.properties']\n    redactKeyPatterns: [token, version]\n");
        for (String path : new String[]{"allowed/rejected.properties","allowed/also.properties",
                "root.properties","conf/more.properties","src/main/resources/app.properties"}) {
            write(path,"forbidden="+DENIED);
        }
        write(file,"access.token="+TOKEN+"\njava.version=1.8.0_"+TOKEN+"\nrocket.port="+CONTROL
                +"\ncustom token="+TOKEN);
        check(file,3);
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(graph.artifacts()).noneMatch(a -> a.kind().equals("migration.risk"));
        assertThat(graph.linksUnboundedScan()).noneMatch(l -> l.type().equals("has_risk"));
    }
}
