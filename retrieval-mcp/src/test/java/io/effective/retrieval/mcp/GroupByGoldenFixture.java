package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Feature 407 (T021a) — a dedicated indexed project whose one query serves a page of at least eight
 * FILE objects, so the grouped page carries {@code filesDefaults} (the files' common
 * {@code module}/{@code moduleSource}) beside {@code artifactDefaults}.
 *
 * <p>Deliberately NOT an edit of {@link SchemaConformanceFixture}: that project's three Java files
 * back the 398/401 goldens, and nine more files would move every one of them. Built the same way
 * (index through the real gateway, await, bind).
 */
public final class GroupByGoldenFixture {

    /** Nine order-domain types, one per file; each matches {@link #QUERY} by name and by its methods. */
    static final List<String> TYPES = List.of("OrderService", "OrderRepository", "OrderValidator",
            "OrderMapper", "OrderController", "OrderEvents", "OrderPricing", "OrderShipping", "OrderAudit");

    static final String QUERY = "order";

    private static GroupByGoldenFixture shared;

    private final McpToolGateway gateway;

    private GroupByGoldenFixture(McpToolGateway gateway) {
        this.gateway = gateway;
    }

    public static synchronized GroupByGoldenFixture shared() throws Exception {
        if (shared == null) {
            shared = boundTo(Files.createTempDirectory("groupby-golden").resolve("fixture"));
        }
        return shared;
    }

    /** Serialized for the same reason {@link SchemaConformanceFixture#invoke} is. */
    public synchronized Object invoke(String tool, Map<String, Object> request) {
        return gateway.invoke(tool, request);
    }

    @SuppressWarnings("unchecked")
    static GroupByGoldenFixture boundTo(Path root) throws Exception {
        writeProject(root);
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, RetrievalRuntimeFactory.localDefault());
        gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString()));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", root.toString()));
            return "SUCCEEDED".equals(status.get("state"));
        }, Duration.ofSeconds(30));
        facade.switchProject(root);
        return new GroupByGoldenFixture(gateway);
    }

    private static void writeProject(Path root) throws Exception {
        // A parent with ONE child module, so every row carries the same module and the file headers
        // share a hoistable module/moduleSource pair (a root-only project serves rows with no module).
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <groupId>example</groupId>
                  <artifactId>orders-parent</artifactId>
                  <version>1.0</version>
                  <modules>
                    <module>orders</module>
                  </modules>
                </project>
                """);
        write(root.resolve("orders/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>example</groupId>
                    <artifactId>orders-parent</artifactId>
                    <version>1.0</version>
                  </parent>
                  <artifactId>orders</artifactId>
                  <packaging>jar</packaging>
                </project>
                """);
        for (String type : TYPES) {
            String stem = type.substring("Order".length());
            write(root.resolve("orders/src/main/java/example/orders/" + type + ".java"), """
                    package example.orders;

                    public class %1$s {
                        public String order%2$s(String orderId) {
                            return "order-" + orderId;
                        }

                        public int orderCount%2$s() {
                            return 1;
                        }
                    }
                    """.formatted(type, stem));
        }
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
