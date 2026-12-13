package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #7: Spring MVC mapping paths written as constants fold to the URL a literal would
 * give (FR-006). Every element of a path array must fold (FR-002); a class-level or method-level path that
 * does not fold leaves the endpoint with no URL rather than a guessed one, and one
 * {@code spring.mapping_path_unresolved} diagnostic names the operand (FR-005). An absent path is not an
 * unresolved one. The Feign client side keeps its literal-only reading (FR-013).
 */
class SpringMappingConstantPathTest {

    @TempDir
    Path project;

    private ExtractionContext lastContext;

    private void write(String relativePath, String content) throws IOException {
        Path file = project.resolve("src/main/java").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** The plugin's own endpoint extractor, wired exactly as the indexer runs it. */
    private Map<String, Artifact> endpoints() {
        lastContext = new ExtractionContext(SpringAnnotationTestFixtures.profile(project), query -> null);
        Map<String, Artifact> byId = new TreeMap<>();
        new SpringBeansRetrievalPlugin().artifactExtractors().get(2).extract(project, lastContext)
                .forEach(artifact -> byId.put(artifact.id(), artifact));
        return byId;
    }

    private Artifact endpoint(Map<String, Artifact> endpoints, String handler) {
        Artifact endpoint = endpoints.get(SpringEndpointArtifactExtractor.KIND + ":" + handler);
        assertThat(endpoint).as(handler).isNotNull();
        return endpoint;
    }

    @SuppressWarnings("unchecked")
    private static List<String> urls(Artifact endpoint) {
        return (List<String>) endpoint.fields().get("urlPatterns");
    }

    private List<Diagnostic> unresolved() {
        return lastContext.diagnostics().stream()
                .filter(d -> d.code().equals(SpringExtractionDiagnosticCodes.MAPPING_PATH_UNRESOLVED)).toList();
    }

    private static String summary(Diagnostic diagnostic) {
        return diagnostic.details().get("level") + " " + diagnostic.details().get("operand") + " "
                + diagnostic.details().get("reason");
    }

    private void writeApi() throws IOException {
        write("com/acme/api/Api.java", """
                package com.acme.api;
                public interface Api {
                    String ROOT = "/api";
                    String ORDERS = "/orders";
                }
                """);
        write("com/acme/api/Base.java", """
                package com.acme.api;
                public abstract class Base implements Api {}
                """);
    }

    /** OrderController has no supertype, so ORDERS reaches it only through the single-static-import. */
    @Test
    void sameFileCrossFileStaticImportInheritedAndConcatenatedPathsFoldExactly() throws IOException {
        writeApi();
        write("com/acme/web/OrderController.java", """
                package com.acme.web;
                import static com.acme.api.Api.ORDERS;
                import com.acme.api.Api;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping(Api.ROOT)
                public class OrderController {
                    static final String ITEM = "/{id}";
                    @GetMapping(ITEM) public String sameFile() { return ""; }
                    @GetMapping(ORDERS) public String staticImport() { return ""; }
                    @GetMapping(path = ORDERS + ITEM + "/lines") public String concatenated() { return ""; }
                    @PostMapping({ORDERS, "/legacy"}) public String array() { return ""; }
                }
                """);
        write("com/acme/web/InheritedController.java", """
                package com.acme.web;
                import com.acme.api.Base;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class InheritedController extends Base {
                    @GetMapping(ORDERS) public String inherited() { return ""; }
                }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoint(endpoints, "com.acme.web.OrderController#sameFile()"))).containsExactly("/api/{id}");
        assertThat(urls(endpoint(endpoints, "com.acme.web.OrderController#staticImport()")))
                .containsExactly("/api/orders");
        assertThat(urls(endpoint(endpoints, "com.acme.web.OrderController#concatenated()")))
                .containsExactly("/api/orders/{id}/lines");
        assertThat(urls(endpoint(endpoints, "com.acme.web.OrderController#array()")))
                .containsExactly("/api/orders", "/api/legacy");
        assertThat(endpoint(endpoints, "com.acme.web.OrderController#array()").fields())
                .containsEntry("classLevelPath", "/api").containsEntry("httpMethods", List.of("POST"));
        assertThat(urls(endpoint(endpoints, "com.acme.web.InheritedController#inherited()")))
                .containsExactly("/orders");
        assertThat(endpoint(endpoints, "com.acme.web.OrderController#staticImport()").name())
                .isEqualTo("/api/orders");
        assertThat(unresolved()).isEmpty();
        assertThat(lastContext.projectInputDependenceRecorded()).as("Api.ROOT is read from Api.java").isTrue();
    }

    @Test
    void aFoldedPathIsTheEndpointALiteralWouldGive() throws IOException {
        writeApi();
        write("com/acme/web/Folded.java", """
                package com.acme.web;
                import com.acme.api.Api;
                import org.springframework.web.bind.annotation.*;
                @RestController @RequestMapping(Api.ROOT)
                public class Folded { @GetMapping(Api.ORDERS) public String list() { return ""; } }
                """);
        write("com/acme/web/Literal.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.*;
                @RestController @RequestMapping("/api")
                public class Literal { @GetMapping("/orders") public String list() { return ""; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        Artifact folded = endpoint(endpoints, "com.acme.web.Folded#list()");
        Artifact literal = endpoint(endpoints, "com.acme.web.Literal#list()");
        Map<String, Object> foldedFields = new TreeMap<>(folded.fields());
        Map<String, Object> literalFields = new TreeMap<>(literal.fields());
        foldedFields.remove("handlerType");
        literalFields.remove("handlerType");
        assertThat(foldedFields).isEqualTo(literalFields);
        assertThat(folded.name()).isEqualTo(literal.name());
        assertThat(folded.evidence()).singleElement().satisfies(evidence -> assertThat(evidence.sourcePath())
                .isEqualTo("src/main/java/com/acme/web/Folded.java"));
    }

    @Test
    void anUnfoldableClassPrefixWithALiteralMethodPathPublishesNoUrl() throws IOException {
        write("com/acme/web/Prefixed.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                @RequestMapping(Missing.ROOT + "/v1")
                public class Prefixed {
                    @GetMapping("/orders") public String list() { return ""; }
                }
                """);
        Artifact list = endpoint(endpoints(), "com.acme.web.Prefixed#list()");
        assertThat(list.fields()).containsEntry("urlPatterns", List.of()).containsEntry("classLevelPath", "")
                .containsEntry("httpMethods", List.of("GET"));
        assertThat(list.name()).isEqualTo("com.acme.web.Prefixed#list");
        assertThat(unresolved()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/web/Prefixed.java");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(list.id());
            assertThat(diagnostic.details()).containsEntry("artifactId", list.id()).containsEntry("level", "class")
                    .containsEntry("expression", "Missing.ROOT + \"/v1\"").containsEntry("operand", "Missing.ROOT")
                    .containsEntry("reason", "unbound").containsEntry("line", 6);
        });
    }

    @Test
    void anUnfoldableMethodPathUnderALiteralPrefixPublishesNoUrl() throws IOException {
        write("com/acme/web/Lib.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.*;
                import org.lib.Paths;
                @RestController
                @RequestMapping("/api")
                public class Lib {
                    @GetMapping(value = Paths.ORDERS) public String list() { return ""; }
                    @DeleteMapping("/orders/{id}") public String delete() { return ""; }
                }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(endpoint(endpoints, "com.acme.web.Lib#list()").fields()).containsEntry("urlPatterns", List.of())
                .containsEntry("classLevelPath", "");
        assertThat(urls(endpoint(endpoints, "com.acme.web.Lib#delete()"))).containsExactly("/api/orders/{id}");
        assertThat(unresolved()).extracting(SpringMappingConstantPathTest::summary)
                .containsExactly("method Paths.ORDERS external");
        assertThat(unresolved().get(0).details()).containsEntry("line", 7);
    }

    /** {@code Missing} could be a type in the on-demand imported library package, so it refuses as external. */
    @Test
    void aMixedArrayPublishesNoUrlNotItsLiteralElements() throws IOException {
        write("com/acme/web/Mixed.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class Mixed {
                    @GetMapping(path = {"/a", Missing.B}) public String both() { return ""; }
                }
                """);
        Artifact both = endpoint(endpoints(), "com.acme.web.Mixed#both()");
        assertThat(urls(both)).isEmpty();
        assertThat(unresolved()).singleElement().satisfies(diagnostic -> assertThat(diagnostic.details())
                .containsEntry("level", "method").containsEntry("expression", "{ \"/a\", Missing.B }")
                .containsEntry("operand", "Missing.B").containsEntry("reason", "external"));
    }

    @Test
    void aPathlessMethodUnderAFoldedPrefixKeepsTheClassPrefixUrl() throws IOException {
        writeApi();
        write("com/acme/web/Index.java", """
                package com.acme.web;
                import com.acme.api.Api;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping(Api.ROOT)
                public class Index {
                    @GetMapping public String index() { return ""; }
                    @PostMapping({}) public String emptyArray() { return ""; }
                    @RequestMapping(method = RequestMethod.PUT) public String put() { return ""; }
                }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoint(endpoints, "com.acme.web.Index#index()"))).containsExactly("/api");
        assertThat(urls(endpoint(endpoints, "com.acme.web.Index#emptyArray()"))).containsExactly("/api");
        assertThat(endpoint(endpoints, "com.acme.web.Index#put()").fields())
                .containsEntry("urlPatterns", List.of("/api")).containsEntry("httpMethods", List.of("PUT"));
        assertThat(unresolved()).isEmpty();
    }

    @Test
    void bothLevelsUnfoldableNameEachOperandOnce() throws IOException {
        write("com/acme/web/Twice.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                @RequestMapping(Missing.ROOT)
                public class Twice {
                    @GetMapping(Missing.LIST) public String list() { return ""; }
                    @GetMapping("/x") public String x() { return ""; }
                }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoint(endpoints, "com.acme.web.Twice#list()"))).isEmpty();
        assertThat(urls(endpoint(endpoints, "com.acme.web.Twice#x()"))).isEmpty();
        assertThat(unresolved()).extracting(d -> d.details().get("artifactId") + " " + summary(d))
                .containsExactlyInAnyOrder(
                        "spring.endpoint:com.acme.web.Twice#list() class Missing.ROOT unbound",
                        "spring.endpoint:com.acme.web.Twice#list() method Missing.LIST unbound",
                        "spring.endpoint:com.acme.web.Twice#x() class Missing.ROOT unbound");
    }

    @Test
    void aLiteralOnlyControllerIsUnchangedAndNeverBuildsTheTable() throws IOException {
        write("com/acme/web/Plain.java", """
                package com.acme.web;
                import org.springframework.web.bind.annotation.*;
                @RestController @RequestMapping("/p")
                public class Plain { @GetMapping({"/a", "/" + "b"}) public String a() { return ""; } }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoint(endpoints, "com.acme.web.Plain#a()"))).containsExactly("/p/a", "/p/b");
        assertThat(JavaConstantTable.built(lastContext)).isFalse();
        assertThat(lastContext.projectInputDependenceRecorded()).isFalse();
        assertThat(unresolved()).isEmpty();
    }

    /**
     * FR-013: the client side reads a mapping literal-only, as before 517. A Feign method whose path is a
     * constant, or a concatenation, still composes the class path alone, so both rendezvous with the
     * {@code /api} endpoint and not with the folded {@code /api/orders} or {@code /api/orders/all} one,
     * exactly as at the merge base.
     */
    @Test
    void aFeignClientWithAConstantPathKeepsItsLiteralOnlyReading() throws IOException {
        writeApi();
        write("com/acme/web/Served.java", """
                package com.acme.web;
                import com.acme.api.Api;
                import org.springframework.web.bind.annotation.*;
                @RestController @RequestMapping("/api")
                public class Served {
                    @GetMapping public String root() { return ""; }
                    @GetMapping(Api.ORDERS) public String orders() { return ""; }
                    @GetMapping("/orders/all") public String all() { return ""; }
                }
                """);
        write("com/acme/feign/OrdersClient.java", """
                package com.acme.feign;
                import com.acme.api.Api;
                import org.springframework.cloud.openfeign.FeignClient;
                import org.springframework.web.bind.annotation.GetMapping;
                @FeignClient(name = "orders", path = "/api")
                public interface OrdersClient {
                    @GetMapping(Api.ORDERS) String orders();
                    @GetMapping("/orders" + "/all") String all();
                }
                """);
        Map<String, Artifact> endpoints = endpoints();
        assertThat(urls(endpoint(endpoints, "com.acme.web.Served#orders()"))).containsExactly("/api/orders");
        AnnotationExpr clientMapping = StaticJavaParser.parseAnnotation("@GetMapping(Api.ORDERS)");
        assertThat(SpringEndpointArtifactExtractor.parseMapping(clientMapping).paths()).isEmpty();

        List<Artifact> artifacts = new ArrayList<>(endpoints.values());
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.feign.OrdersClient", "orders", List.of()));
        artifacts.add(SpringLinkTestFixtures.javaMethod("com.acme.feign.OrdersClient", "all", List.of()));
        List<Link> links = new SpringHttpInvokesLinkExtractor().extract(SpringLinkTestFixtures.context(
                SpringAnnotationTestFixtures.profile(project), artifacts));
        assertThat(links).hasSize(2).allSatisfy(link -> {
            assertThat(link.targetId()).isEqualTo("spring.endpoint:com.acme.web.Served#root()");
            assertThat(link.fields()).containsEntry("clientPath", "/api");
        });
    }
}
