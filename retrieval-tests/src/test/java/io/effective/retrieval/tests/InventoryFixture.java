package io.effective.retrieval.tests;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 512 — the brief's service / DAO / DAO-implementation / mapper shape, as a synthetic {@code com.acme}
 * fixture. {@code InventoryService} calls {@code InventoryDao}; {@code JdbcInventoryDao} implements it; a MyBatis
 * mapper whose namespace is the DAO's name holds one statement that reads the {@code inventory} table.
 */
final class InventoryFixture {

    static final String SERVICE_PATH = "src/main/java/com/acme/inventory/InventoryService.java";
    static final String DAO_PATH = "src/main/java/com/acme/inventory/InventoryDao.java";
    static final String IMPL_PATH = "src/main/java/com/acme/inventory/JdbcInventoryDao.java";
    static final String MAPPER_PATH = "src/main/resources/com/acme/inventory/Inventory.xml";

    static final String SERVICE = "java.class:com.acme.inventory.InventoryService";
    static final String SERVICE_METHOD = "java.method:com.acme.inventory.InventoryService#reserve(String)";
    static final String DAO = "java.interface:com.acme.inventory.InventoryDao";
    static final String IMPL = "java.class:com.acme.inventory.JdbcInventoryDao";
    static final String STATEMENT = "mybatis.statement:com.acme.inventory.InventoryDao.reserve";

    private InventoryFixture() {
    }

    static void write(Path root) throws Exception {
        write(root, DAO_PATH, """
                package com.acme.inventory;

                public interface InventoryDao {
                    int reserve(String sku);
                }
                """);
        write(root, IMPL_PATH, """
                package com.acme.inventory;

                public class JdbcInventoryDao implements InventoryDao {
                    @Override
                    public int reserve(String sku) {
                        return 1;
                    }
                }
                """);
        write(root, SERVICE_PATH, """
                package com.acme.inventory;

                public class InventoryService {
                    private final InventoryDao dao;

                    public InventoryService(InventoryDao dao) {
                        this.dao = dao;
                    }

                    public int reserve(String sku) {
                        return dao.reserve(sku);
                    }
                }
                """);
        write(root, MAPPER_PATH, """
                <mapper namespace="com.acme.inventory.InventoryDao">
                  <select id="reserve">
                    SELECT qty FROM inventory WHERE sku = #{sku}
                  </select>
                </mapper>
                """);
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
