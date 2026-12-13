package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 514 (SC-001, US1–US3): real {@code com.acme} sources indexed through the shipped plugin set and the
 * CLI {@code index} verb, then resolved through both served surfaces. The CLI's JSON equals the MCP tool's
 * served payload for every form, and the stored nested-type qualified name is the dotted one the rule assumes.
 */
class ResolveQualifiedTypeNameEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEDGER = "java.class:com.acme.ledger.InvoiceService";
    private static final String BILLING = "java.class:com.acme.billing.InvoiceService";
    private static final String LINE = "java.class:com.acme.ledger.Invoice.Line";

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("src/main/java/com/acme/ledger/InvoiceService.java", """
                package com.acme.ledger;

                public class InvoiceService {
                    public long total() {
                        return 0L;
                    }
                }
                """);
        write("src/main/java/com/acme/ledger/Invoice.java", """
                package com.acme.ledger;

                public class Invoice {
                    public static class Line {
                        long amount;
                    }
                }
                """);
        write("src/main/java/com/acme/ledger/Journal.java", """
                package com.acme.ledger;

                public class Journal {
                    public Object draft() {
                        class Draft {
                        }
                        return new Draft();
                    }
                }
                """);
        write("src/main/java/com/acme/payments/InvoiceService.java", """
                package com.acme.payments;

                public class InvoiceService {
                }
                """);
        write("src/main/java/com/acme/billing/InvoiceService.java", """
                package com.acme.billing;

                public class InvoiceService {
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
    }

    private static void write(String relative, String body) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    private static String cli(String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"resolve", "--format", "json", "--name", name},
                new RetrievalCliFacade(service), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static String mcp(String name) {
        return ResponseJson.toJson(new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(Map.of("name", name)));
    }

    /** Both surfaces, asserted byte-equal, then parsed. */
    private static JsonNode resolve(String name) throws Exception {
        String cli = cli(name);
        assertThat(cli).as("CLI JSON equals the MCP payload for " + name).isEqualTo(mcp(name));
        return JSON.readTree(cli);
    }

    @Test
    void aWrongPackageFqnIsAbsentOnBothSurfacesWithTheRealClassesAsNearMisses() throws Exception {
        JsonNode reply = resolve("com.acme.receivables.InvoiceService");
        assertThat(reply.has("unique")).isFalse();
        assertThat(reply.has("candidates")).isFalse();
        assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
        assertThat(reply.path("diagnostics").findValuesAsText("code")).contains("resolve.no_match");
        assertThat(reply.path("nearMisses").findValuesAsText("artifactId"))
                .contains(LEDGER, BILLING, "java.class:com.acme.payments.InvoiceService");
    }

    @Test
    void theExactFqnPicksOneOfThreeSameNamedClasses() throws Exception {
        assertThat(resolve("com.acme.billing.InvoiceService").path("unique").path("artifactId").asText())
                .isEqualTo(BILLING);
        assertThat(resolve("ledger.InvoiceService").path("unique").path("artifactId").asText()).isEqualTo(LEDGER);
        assertThat(resolve("InvoiceService").path("candidates").findValuesAsText("artifactId"))
                .containsExactlyInAnyOrder(LEDGER, BILLING, "java.class:com.acme.payments.InvoiceService");
    }

    @Test
    void theNestedTypeIsStoredDottedAndItsShorthandResolves() throws Exception {
        JsonNode reply = resolve("Invoice.Line");
        assertThat(reply.path("unique").path("artifactId").asText()).isEqualTo(LINE);
        assertThat(reply.path("unique").path("qualifiedName").asText()).isEqualTo("com.acme.ledger.Invoice.Line");
        assertThat(resolve("com.acme.ledger.Invoice.Line").path("unique").path("artifactId").asText())
                .isEqualTo(LINE);
        assertThat(resolve("Receipt.Line").path("noExactMatch").booleanValue()).isTrue();
    }

    @Test
    void theMemberFormChecksItsOwnerOnBothSurfaces() throws Exception {
        assertThat(resolve("com.acme.billing.InvoiceService#total").path("noExactMatch").booleanValue()).isTrue();
        assertThat(resolve("com.acme.ledger.InvoiceService#total").path("unique").path("kind").asText())
                .isEqualTo("java.method");
    }

    /**
     * Opus diff review r1, Important 3, fixed by feature 519: a local class is stored under the class whose
     * method declares it ({@code com.acme.ledger.Journal.Draft}), so the source spelling {@code Journal.Draft}
     * resolves and the pre-519 spelling {@code com.acme.ledger.Draft}, which no Java name ever was, does not.
     * The enclosing class is not named after its package: the rule is case-insensitive, so a class called
     * {@code Ledger} would match the package segment.
     */
    @Test
    void aLocalClassResolvesByItsEnclosingClassAndNotByThePre519Spelling() throws Exception {
        JsonNode bySimpleName = resolve("Draft");
        assertThat(bySimpleName.path("unique").path("qualifiedName").asText())
                .isEqualTo("com.acme.ledger.Journal.Draft");
        String id = bySimpleName.path("unique").path("artifactId").asText();
        assertThat(id).isEqualTo("java.class:com.acme.ledger.Journal.Draft");
        assertThat(resolve("Journal.Draft").path("unique").path("artifactId").asText()).isEqualTo(id);
        assertThat(resolve("com.acme.ledger.Journal.Draft").path("unique").path("artifactId").asText()).isEqualTo(id);
        JsonNode old = resolve("com.acme.ledger.Draft");
        assertThat(old.path("noExactMatch").booleanValue()).isTrue();
        assertThat(old.path("nearMisses").findValuesAsText("artifactId")).contains(id);
    }
}
