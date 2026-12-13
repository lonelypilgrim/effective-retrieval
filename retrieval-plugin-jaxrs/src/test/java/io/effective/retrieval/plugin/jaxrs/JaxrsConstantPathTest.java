package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #5: {@code @Path} and {@code @ApplicationPath} values written as constants fold to
 * the template a literal would give (FR-006), each site from its own expression and scope (FR-003); an
 * unfoldable value keeps 350's served shape and its diagnostic names the operand (FR-005).
 */
class JaxrsConstantPathTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private ExtractionContext context() {
        return new ExtractionContext(new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "g"), query -> null);
    }

    private ExtractionContext lastContext;

    private Map<String, Artifact> endpoints() {
        lastContext = context();
        return byId(new JaxrsEndpointArtifactExtractor().extract(projectRoot, lastContext));
    }

    private static Map<String, Artifact> byId(List<Artifact> artifacts) {
        Map<String, Artifact> byId = new java.util.TreeMap<>();
        artifacts.forEach(artifact -> byId.put(artifact.id(), artifact));
        return byId;
    }

    @SuppressWarnings("unchecked")
    private static List<String> urls(Artifact endpoint) {
        return (List<String>) endpoint.fields().get("urlPatterns");
    }

    private List<Diagnostic> unresolved() {
        return lastContext.diagnostics().stream().filter(d -> d.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED)).toList();
    }

    private static final String RESOURCE = """
            package com.acme.api;
            public interface JaxrsResource {
                String PREFIX = "/1.0/kb";
                String ACCOUNTS = "accounts";
                String ACCOUNTS_PATH = PREFIX + "/" + ACCOUNTS;
                String PLUGINS_PATH = PREFIX + "/plugins";
            }
            """;

    @Test
    void crossFileConstantsComposeExactlyAsLiteralsWould() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/AccountResource.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(JaxrsResource.ACCOUNTS_PATH)
                class AccountResource {
                    static final String ID = "/{accountId:" + "\\\\w+" + "}";
                    @GET @Path(ID) String get() { return null; }
                }
                """);
        write("com/acme/api/LiteralResource.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/1.0/kb/accounts")
                class LiteralResource { @GET @Path("/{accountId:\\\\w+}") String get() { return null; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        Artifact folded = endpoints.get("jaxrs.endpoint:com.acme.api.AccountResource#get()");
        Artifact literal = endpoints.get("jaxrs.endpoint:com.acme.api.LiteralResource#get()");
        assertThat(urls(folded)).containsExactly("/1.0/kb/accounts/{accountId:\\w+}").isEqualTo(urls(literal));
        assertThat(folded.fields().get("classLevelPath")).isEqualTo("/1.0/kb/accounts");
        assertThat(folded.evidence().getFirst().confidence()).isEqualTo(literal.evidence().getFirst().confidence());
        assertThat(folded.name()).isEqualTo(literal.name());
        assertThat(unresolved()).isEmpty();
        assertThat(lastContext.projectInputDependenceRecorded()).as("folded from another file").isTrue();
    }

    /**
     * TQ-007's other two binding forms: a class-level value that only a single-static-import supplies, and a
     * method-level value the resource inherits from a project supertype (Killbill's shape).
     */
    @Test
    void aStaticallyImportedAndAnInheritedProjectConstantFoldAsLiteralsWould() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/ResourceBase.java", """
                package com.acme.api;
                abstract class ResourceBase implements JaxrsResource { }
                """);
        write("com/acme/api/Imported.java", """
                package com.acme.api;
                import static com.acme.api.JaxrsResource.ACCOUNTS_PATH;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(ACCOUNTS_PATH)
                class Imported { @GET String list() { return null; } }
                """);
        write("com/acme/api/Inheriting.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/r")
                class Inheriting extends ResourceBase { @GET @Path(PLUGINS_PATH) String list() { return null; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.Imported#list()")))
                .containsExactly("/1.0/kb/accounts");
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.Inheriting#list()")))
                .containsExactly("/r/1.0/kb/plugins");
        assertThat(unresolved()).isEmpty();
        assertThat(lastContext.projectInputDependenceRecorded()).isTrue();
    }

    @Test
    void eachSiteFoldsItsOwnValueEvenWhenTheyShareANamingConvention() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/A.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(JaxrsResource.PLUGINS_PATH + "/a") class A { @GET String list() { return null; } }
                """);
        write("com/acme/api/B.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(JaxrsResource.PLUGINS_PATH + "/b") class B { @GET String list() { return null; } }
                """);
        // The same text in two scopes names two constants: a value is never reused by how it is written.
        write("com/acme/api/C.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/c") class C { static final String SUB = "/one"; @GET @Path(SUB) String list() { return null; } }
                """);
        write("com/acme/api/D.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/d") class D { static final String SUB = "/two"; @GET @Path(SUB) String list() { return null; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.A#list()"))).containsExactly("/1.0/kb/plugins/a");
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.B#list()"))).containsExactly("/1.0/kb/plugins/b");
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.C#list()"))).containsExactly("/c/one");
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.D#list()"))).containsExactly("/d/two");
    }

    @Test
    void anUnfoldableValueKeepsTheEmptyTemplateAndNamesTheOperandReasonAndLine() throws IOException {
        write("com/acme/api/R.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                import jakarta.ws.rs.core.MediaType;
                @Path("/r")
                class R {
                    @GET
                    @Path("/x/" + MediaType.APPLICATION_JSON)
                    String get() { return null; }
                }
                """);
        Artifact endpoint = endpoints().get("jaxrs.endpoint:com.acme.api.R#get()");
        assertThat(urls(endpoint)).isEmpty();
        assertThat(unresolved()).singleElement().satisfies(d -> {
            assertThat(d.details()).containsEntry("expression", "\"/x/\" + MediaType.APPLICATION_JSON")
                    .containsEntry("operand", "MediaType.APPLICATION_JSON")
                    .containsEntry("reason", "external")
                    .containsEntry("line", 7);
            assertThat(d.sourceLocation()).isEqualTo("src/main/java/com/acme/api/R.java");
        });
        assertThat(lastContext.projectInputDependenceRecorded()).as("a library constant is not cross-file").isFalse();
    }

    @Test
    void aMixedArrayIsRefusedWholeNeverAPartialList() throws IOException {
        write("com/acme/api/M.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path({"/a", Missing.PATH}) class M { @GET String list() { return null; } }
                """);
        Artifact endpoint = endpoints().get("jaxrs.endpoint:com.acme.api.M#list()");
        assertThat(urls(endpoint)).isEmpty();
        assertThat(unresolved()).singleElement().satisfies(d -> assertThat(d.details())
                .containsEntry("operand", "Missing.PATH").containsEntry("reason", "unbound"));
        assertThat(lastContext.projectInputDependenceRecorded()).as("an unbound name is a dependence").isTrue();
    }

    @Test
    void anInheritedPathFoldsInTheDeclaringInterfacesScope() throws IOException {
        write("com/acme/api/Impl.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                interface Api { String P = "/iface"; @GET @Path(P) String m(); }
                @Path("/r")
                class Impl implements Api {
                    static final String P = "/impl";
                    public String m() { return null; }
                }
                """);
        assertThat(urls(endpoints().get("jaxrs.endpoint:com.acme.api.Impl#m()"))).containsExactly("/r/iface");
    }

    @Test
    void twoInterfacesWritingDifferentConstantsOfEqualValueAreNotADispute() throws IOException {
        write("com/acme/api/Impl.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                interface One { String X = "/same"; @GET @Path(X) String m(); }
                interface Two { String Y = "/same"; @GET @Path(Y) String m(); }
                @Path("/r")
                class Impl implements One, Two { public String m() { return null; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoints.get("jaxrs.endpoint:com.acme.api.Impl#m()"))).containsExactly("/r/same");
        assertThat(lastContext.diagnostics()).noneMatch(d -> d.code().equals(JaxrsDiagnostics.METHOD_AMBIGUOUS_INHERITANCE));
    }

    @Test
    void aBlankFoldedValueBehavesAsTheBlankLiteralDoes() throws IOException {
        write("com/acme/api/Blank.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(Blank.EMPTY) class Blank { static final String EMPTY = ""; @GET String list() { return null; } }
                """);
        write("com/acme/api/BlankLiteral.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("") class BlankLiteral { @GET String list() { return null; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        // Pre-existing (feature 350, unchanged here): a blank class template yields a blank endpoint
        // name, which the artifact model refuses, so the literal's file mints nothing. The folded value
        // must reproduce that exactly, not "improve" on it.
        assertThat(endpoints).doesNotContainKey("jaxrs.endpoint:com.acme.api.BlankLiteral#list()")
                .doesNotContainKey("jaxrs.endpoint:com.acme.api.Blank#list()");
        ExtractionContext context = context();
        var folder = io.effective.retrieval.javaparse.constant.JavaConstantTable.folder(projectRoot, context);
        Path file = projectRoot.resolve("src/main/java/com/acme/api/Blank.java");
        var folded = com.github.javaparser.StaticJavaParser.parseAnnotation("@Path(Blank.EMPTY)");
        var literal = com.github.javaparser.StaticJavaParser.parseAnnotation("@Path(\"\")");
        var blank = com.github.javaparser.StaticJavaParser.parse(Files.readString(file)).getType(0);
        assertThat(JaxrsAnnotations.valueOf(folded, expression -> folder.fold(expression, blank, file)))
                .isEqualTo(JaxrsAnnotations.valueOf(literal))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("")));
        assertThat(context.projectInputDependenceRecorded()).as("same-file only").isFalse();
    }

    @Test
    void aConstantApplicationPathMintsTheApplication() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/App.java", """
                package com.acme.api;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath(JaxrsResource.PREFIX) class App extends BaseApplication {}
                """);
        write("com/acme/api/BaseApplication.java", """
                package com.acme.api;
                abstract class BaseApplication {}
                """);
        write("com/acme/api/Unbound.java", """
                package com.acme.api;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath(Nowhere.ROOT) class Unbound extends BaseApplication {}
                """);
        ExtractionContext context = context();
        Map<String, Artifact> applications = byId(new JaxrsApplicationArtifactExtractor().extract(projectRoot, context));
        assertThat(applications).containsOnlyKeys("jaxrs.application:com.acme.api.App");
        assertThat(applications.get("jaxrs.application:com.acme.api.App").fields())
                .containsEntry("applicationPath", "/1.0/kb");
        assertThat(context.diagnostics()).filteredOn(d -> d.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED))
                .singleElement().satisfies(d -> assertThat(d.details())
                        .containsEntry("applicationType", "com.acme.api.Unbound")
                        .containsEntry("operand", "Nowhere.ROOT").containsEntry("reason", "unbound"));
    }

    /**
     * javac reads an annotation on a class declaration outside the class body (JLS 6.3): the class's own
     * constant is not in scope there (javac rejects {@code @ApplicationPath(ROOT)}), and a library supertype
     * cannot shadow a name there, so {@code JaxrsResource.PREFIX} folds although {@code Application} is a
     * library type.
     */
    @Test
    void aClassLevelValueIsReadOutsideTheClassBodyAsJavacReadsIt() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/App.java", """
                package com.acme.api;
                import jakarta.ws.rs.ApplicationPath; import jakarta.ws.rs.core.Application;
                @ApplicationPath(ROOT) class App extends Application { static final String ROOT = "/kb"; }
                """);
        write("com/acme/api/Qualified.java", """
                package com.acme.api;
                import jakarta.ws.rs.ApplicationPath; import jakarta.ws.rs.core.Application;
                @ApplicationPath(JaxrsResource.PREFIX) class Qualified extends Application {}
                """);
        ExtractionContext context = context();
        Map<String, Artifact> applications = byId(new JaxrsApplicationArtifactExtractor().extract(projectRoot, context));
        assertThat(applications).containsOnlyKeys("jaxrs.application:com.acme.api.Qualified");
        assertThat(applications.get("jaxrs.application:com.acme.api.Qualified").fields())
                .containsEntry("applicationPath", "/1.0/kb");
        assertThat(context.diagnostics()).filteredOn(d -> d.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED))
                .extracting(d -> d.details().get("applicationType") + " " + d.details().get("operand") + " "
                        + d.details().get("reason"))
                .containsExactly("com.acme.api.App ROOT unbound");
    }

    /**
     * Inside the body of a class with a library supertype, source alone cannot prove a name (JLS 6.4.1, 6.5.2):
     * the library type might declare a member type {@code String} shadowing {@code java.lang.String}, so even
     * the class's own constant refuses, and the reason says external rather than guessing.
     */
    @Test
    void insideTheBodyOfALibrarySubtypeEvenAnOwnConstantRefusesAsExternal() throws IOException {
        write("com/acme/api/JaxrsResource.java", RESOURCE);
        write("com/acme/api/Res.java", """
                package com.acme.api;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path; import jakarta.ws.rs.core.Application;
                @Path(JaxrsResource.PREFIX)
                public class Res extends Application {
                    static final String SUB = "/sub";
                    @GET @Path(SUB) public String get() { return ""; }
                }
                """);
        Artifact endpoint = endpoints().get("jaxrs.endpoint:com.acme.api.Res#get()");
        assertThat(urls(endpoint)).isEmpty();
        assertThat(unresolved()).singleElement().satisfies(d -> assertThat(d.details())
                .containsEntry("operand", "SUB").containsEntry("reason", "external").containsEntry("line", 6));
    }
}
