package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Feature 509: copies a synthetic {@code 509/<name>} resource project into a temp directory. */
final class SqlScriptFixtures {

    static final String ORDER = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER";
    static final String LINE = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER_LINE";
    static final String STOCK = "db.table:catalog=@missing;schema=@missing;table=u:ACME_STOCK";
    static final String DELTA = "db.table:catalog=@missing;schema=@missing;table=u:ACME_STOCK_DELTA";
    static final String AUDIT_LOG = "db.table:catalog=@missing;schema=u:ACME;table=u:AUDIT_LOG";
    static final String LEGACY = "db.table:catalog=@missing;schema=@missing;table=u:ACME_LEGACY";
    static final String INVOICE = "db.table:catalog=@missing;schema=@missing;table=u:ACME_INVOICE";
    static final String PUBLIC_INVOICE = "db.table:catalog=@missing;schema=u:PUBLIC;table=u:ACME_INVOICE";
    static final String SHIPMENT = "db.table:catalog=@missing;schema=@missing;table=u:ACME_SHIPMENT";

    private SqlScriptFixtures() {
    }

    static Path copy(String name, Path target) {
        try {
            Path source = Path.of(SqlScriptFixtures.class.getResource("/509/" + name).toURI());
            try (Stream<Path> walk = Files.walk(source)) {
                for (Path path : walk.toList()) {
                    Path dest = target.resolve(source.relativize(path).toString());
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(dest);
                    } else {
                        Files.copy(path, dest);
                    }
                }
            }
            return target;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } catch (URISyntaxException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static Artifact script(List<Artifact> artifacts, String path) {
        return artifacts.stream()
                .filter(a -> a.id().equals("sql.script:" + path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no script for " + path + " in "
                        + artifacts.stream().map(Artifact::id).toList()));
    }

    static List<String> scriptIds(List<Artifact> artifacts) {
        return artifacts.stream().filter(a -> a.kind().equals("sql.script")).map(Artifact::id).toList();
    }
}
