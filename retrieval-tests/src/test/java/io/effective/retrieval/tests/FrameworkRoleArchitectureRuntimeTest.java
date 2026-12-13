package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.tests.chain.ChainFixtureLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 116 (TQ-005, SC-001..SC-004) — proves the GENERIC framework-pattern role/entrypoint
 * classification on a NON-OpenMRS corpus end-to-end through the REAL coordinator + ServiceLoader plugin
 * set. The fixture is a synthetic annotated app using only published framework annotations/base types
 * (Spring MVC/stereotypes, JAX-RS, Servlet) — no project-specific strings. Asserts EXACT roles per type,
 * a multi-anchor entrypoint inventory, a materially reduced {@code role.unknown} share over top-level
 * types, and MCP↔CLI/service parity. A second test reuses the chain fixture to prove security anchors
 * are non-empty when {@code security.rule} facts exist.
 */
class FrameworkRoleArchitectureRuntimeTest {

    @TempDir
    Path projectRoot;

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void writeAnnotatedFixture() throws Exception {
        // @RestController (distinctive simple name → role.controller, entrypoint).
        write("src/main/java/com/example/web/OrderController.java",
                "package com.example.web;\n"
                        + "import org.springframework.web.bind.annotation.RestController;\n"
                        + "import org.springframework.web.bind.annotation.GetMapping;\n"
                        + "@RestController public class OrderController {\n"
                        + "  @GetMapping(\"/o\") public String list() { return \"\"; }\n}\n");
        // @RequestMapping only (distinctive mapping → role.controller, entrypoint).
        write("src/main/java/com/example/web/AccountController.java",
                "package com.example.web;\n"
                        + "import org.springframework.web.bind.annotation.RequestMapping;\n"
                        + "@RequestMapping(\"/acct\") public class AccountController {}\n");
        // JAX-RS @Path with javax import (ambiguous name + import → role.entry, entrypoint).
        write("src/main/java/com/example/web/ReportResource.java",
                "package com.example.web;\n"
                        + "import javax.ws.rs.Path;\n"
                        + "@Path(\"/reports\") public class ReportResource {}\n");
        // HttpServlet base type (→ role.entry, entrypoint).
        write("src/main/java/com/example/web/LegacyServlet.java",
                "package com.example.web;\n"
                        + "import javax.servlet.http.HttpServlet;\n"
                        + "public class LegacyServlet extends HttpServlet {}\n");
        // Filter interface (→ role.entry, entrypoint).
        write("src/main/java/com/example/web/AuditFilter.java",
                "package com.example.web;\n"
                        + "import javax.servlet.Filter;\n"
                        + "public class AuditFilter implements Filter {}\n");
        // @Service via explicit import (ambiguous name + import → role.service, NOT entrypoint).
        write("src/main/java/com/example/svc/OrderService.java",
                "package com.example.svc;\n"
                        + "import org.springframework.stereotype.Service;\n"
                        + "@Service public class OrderService {}\n");
        // @Repository via explicit import (→ role.repository, NOT entrypoint).
        write("src/main/java/com/example/dao/OrderRepository.java",
                "package com.example.dao;\n"
                        + "import org.springframework.stereotype.Repository;\n"
                        + "@Repository public class OrderRepository {}\n");
        // Plain POJO whose NAME looks like a service but has NO annotation → role.unknown.
        write("src/main/java/com/example/svc/BillingService.java",
                "package com.example.svc;\n"
                        + "public class BillingService { public void run() {} }\n");
    }

    @Test
    void annotatedTypesGetFrameworkRolesAndPopulateEntrypoints() throws Exception {
        writeAnnotatedFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        ArchitectureOverview overview = service.getArchitecture();

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);

        // SC-002: entrypoints > 1 — the two controllers + JAX-RS resource + servlet + filter.
        // (Each is a java.class entrypoint; spring-beans also scans @RestController/@Service/@Repository
        // into spring.bean artifacts, which add controller-role bean entrypoints too.)
        List<String> entrypointIds = overview.entrypoints().anchors().stream()
                .map(ArchitectureAnchor::id).toList();
        assertThat(overview.entrypoints().anchors().size()).isGreaterThan(1);
        assertThat(entrypointIds).contains(
                "java.class:com.example.web.OrderController",
                "java.class:com.example.web.AccountController",
                "java.class:com.example.web.ReportResource",
                "java.class:com.example.web.LegacyServlet",
                "java.class:com.example.web.AuditFilter");

        // SC-001 / SC-004: EXACT role per top-level type, by framework pattern only.
        assertThat(roleOf(service, "java.class:com.example.web.OrderController")).isEqualTo("role.controller");
        assertThat(roleOf(service, "java.class:com.example.web.AccountController")).isEqualTo("role.controller");
        assertThat(roleOf(service, "java.class:com.example.web.ReportResource")).isEqualTo("role.entry");
        assertThat(roleOf(service, "java.class:com.example.web.LegacyServlet")).isEqualTo("role.entry");
        assertThat(roleOf(service, "java.class:com.example.web.AuditFilter")).isEqualTo("role.entry");
        assertThat(roleOf(service, "java.class:com.example.svc.OrderService")).isEqualTo("role.service");
        assertThat(roleOf(service, "java.class:com.example.dao.OrderRepository")).isEqualTo("role.repository");
        // Negative: name-only POJO stays unknown (no name heuristic).
        assertThat(roleOf(service, "java.class:com.example.svc.BillingService")).isEqualTo("role.unknown");

        // SC-001: role.unknown over the EIGHT top-level types is strictly below the type count.
        int topLevelTypes = 8;
        int unknownTypes = 0;
        for (String fqn : List.of(
                "java.class:com.example.web.OrderController",
                "java.class:com.example.web.AccountController",
                "java.class:com.example.web.ReportResource",
                "java.class:com.example.web.LegacyServlet",
                "java.class:com.example.web.AuditFilter",
                "java.class:com.example.svc.OrderService",
                "java.class:com.example.dao.OrderRepository",
                "java.class:com.example.svc.BillingService")) {
            if ("role.unknown".equals(roleOf(service, fqn))) {
                unknownTypes++;
            }
        }
        assertThat(unknownTypes).isLessThan(topLevelTypes);
        assertThat(unknownTypes).isEqualTo(1); // only the plain POJO

        // The role histogram carries the classified roles (controller/service/repository/entry present).
        List<String> roleNames = overview.roles().entries().stream().map(KindCount::kind).toList();
        assertThat(roleNames).contains("role.controller", "role.service", "role.repository", "role.entry");

        // NOTE: FR-012 role-reason auditability is verified at the classifier layer (unit tests); the
        // persisted graph snapshot retains only the architecturalRole field on read-back, so the reason
        // is not asserted here.

        // RC-006: MCP↔CLI/service parity — the MCP payload built from the SAME overview agrees.
        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);
        assertThat(payload.get("status")).isEqualTo("ok");
        @SuppressWarnings("unchecked")
        Map<String, Object> entrypoints = (Map<String, Object>) payload.get("entrypoints");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> anchors = (List<Map<String, Object>>) entrypoints.get("anchors");
        assertThat(anchors.size()).isEqualTo(overview.entrypoints().anchors().size());
    }

    @Test
    void securityAnchorsAreNonEmptyOnTheChainFixtureWithSecurityRules(@TempDir Path chainRoot) {
        // SC-003: the chain fixture has applicationContext-security.xml with an <intercept-url> →
        // a security.rule artifact → a non-empty security section. (Non-OpenMRS, generic fixture.)
        ChainFixtureLoader.Loaded loaded = ChainFixtureLoader.loadInto(chainRoot);
        ArchitectureOverview overview = loaded.service().getArchitecture();

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.security().anchors()).isNotEmpty();
        assertThat(overview.security().anchors().get(0).id())
                .isEqualTo(loaded.constants().securityRuleWorkspace());
        assertThat(overview.security().anchors().get(0).kind()).isEqualTo("security.rule");
    }

    @Test
    void rolesAreDeterministicAcrossAReindex() throws Exception {
        writeAnnotatedFixture();
        index();
        RetrievalService first = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        first.loadStoredIndex(projectRoot);
        String role1 = roleOf(first, "java.class:com.example.web.OrderController");

        index();
        RetrievalService second = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        second.loadStoredIndex(projectRoot);
        String role2 = roleOf(second, "java.class:com.example.web.OrderController");

        assertThat(role2).isEqualTo(role1).isEqualTo("role.controller");
        assertThat(roleOf(second, "java.class:com.example.svc.BillingService")).isEqualTo("role.unknown");
    }

    private static String roleOf(RetrievalService service, String artifactId) {
        return service.getArtifact(artifactId)
                .map(a -> String.valueOf(a.fields().getOrDefault("architecturalRole", "role.unknown")))
                .orElse("<absent>");
    }

}
