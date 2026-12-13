package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.store.FSDirectory;

/**
 * Feature 347 (T014) — the fixture corpus and the three observations that make emission identity
 * falsifiable across this feature's change.
 *
 * <p><b>Why a fixture and not a corpus.</b> The corpus-scale oracle (the FR-001a reference graph)
 * answers "did the graph change"; it costs minutes and cannot run in the suite. These three
 * observations run in seconds and are what a build can gate on: the stored search-index identity
 * text per artifact, the snapshot content, and the ranked result ids for a fixed query set. Feature
 * 347 moves WHERE identity text is built and WHEN run state is released — never WHAT is emitted —
 * so all three must be unchanged.
 *
 * <p><b>One correction the spec's wording needed, recorded here because it is load-bearing.</b>
 * SC-006a says "snapshot bytes are byte-identical". They are not, and cannot be, even between two
 * consecutive identical runs: the snapshot carries {@code artifactGenerationId} /
 * {@code graphGenerationId} values that are fresh UUIDs per run. The oracle is therefore the
 * snapshot content with those two identifiers normalised — everything else, byte for byte.
 */
final class IdentityGoldenFixture {

    /** The two per-run identifiers that make raw snapshot bytes unstable by design. */
    private static final Pattern GENERATION_ID =
            Pattern.compile("generation-[0-9a-f-]{36}");

    /**
     * A fixed query set exercising the paths identity text feeds: an identifier, a package-ish
     * phrase, an annotation-derived token, and a field value that only reaches the index through the
     * flatten.
     */
    static final List<String> QUERIES =
            List.of("OrderService", "placeOrder", "Repository", "com.acme.order", "checkout");

    private IdentityGoldenFixture() {
    }

    /**
     * Writes a corpus whose artifacts exercise every emission path this feature touches: a plain
     * class, a nested type, an annotated Spring stereotype, a JPA entity, a scheduled method,
     * Javadoc and block comments (the comment-attribution band's subject), and a test class.
     */
    static void write(Path root) throws IOException {
        // Feature 492 (T051, R10 unrelated subject): these goldens pin feature 347's stored identity, not the
        // references_type link (on by default since 492), so the setting is pinned off.
        write(root, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: off\n");
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.acme</groupId>
                <artifactId>order</artifactId><version>1</version></project>
                """);
        write(root, "src/main/java/com/acme/order/OrderService.java", """
                package com.acme.order;

                import org.springframework.stereotype.Service;

                /**
                 * Places orders. This Javadoc exists so the comment-attribution band has a subject
                 * whose ranges must not move.
                 */
                @Service
                public class OrderService {

                    /* a block comment between members */
                    private final OrderRepository repository;

                    public OrderService(OrderRepository repository) {
                        this.repository = repository;
                    }

                    /** Places one order and returns its identifier. */
                    public String placeOrder(String sku, int quantity) {
                        return repository.save(sku, quantity);
                    }

                    /** A nested type, so nested-name emission is covered. */
                    public static final class Receipt {
                        public String checkout() {
                            return "checkout";
                        }
                    }
                }
                """);
        write(root, "src/main/java/com/acme/order/OrderRepository.java", """
                package com.acme.order;

                import org.springframework.stereotype.Repository;

                @Repository
                public class OrderRepository {
                    public String save(String sku, int quantity) {
                        return sku + ":" + quantity;
                    }
                }
                """);
        write(root, "src/main/java/com/acme/order/Order.java", """
                package com.acme.order;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;

                @Entity
                public class Order {
                    @Id
                    private Long id;
                    private String sku;

                    public Long getId() {
                        return id;
                    }
                }
                """);
        write(root, "src/main/java/com/acme/order/NightlyJob.java", """
                package com.acme.order;

                import org.springframework.scheduling.annotation.Scheduled;

                public class NightlyJob {
                    @Scheduled(cron = "0 0 3 * * *")
                    public void sweep() {
                    }
                }
                """);
        write(root, "src/test/java/com/acme/order/OrderServiceTest.java", """
                package com.acme.order;

                import org.junit.jupiter.api.Test;

                class OrderServiceTest {
                    @Test
                    void placesAnOrder() {
                    }
                }
                """);
        write(root, "src/main/resources/application.properties", "order.checkout.timeout=30\n");
    }

    /** Indexes the fixture in place. */
    static void index(Path root) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(root);
    }

    /**
     * Stored {@code searchableText} per artifact id, read back out of the search index — the direct
     * observation of FR-020/FR-022/FR-023, not a proxy for them.
     */
    static TreeMap<String, String> storedIdentityText(Path root) throws IOException {
        TreeMap<String, String> byId = new TreeMap<>();
        Path lucene = IndexingCoordinator.workspacePath(root).resolve("lucene").resolve("artifacts");
        try (FSDirectory directory = FSDirectory.open(lucene);
                DirectoryReader reader = DirectoryReader.open(directory)) {
            StoredFields stored = reader.storedFields();
            for (int doc = 0; doc < reader.maxDoc(); doc++) {
                Document document = stored.document(doc);
                String id = document.get("id");
                if (id != null) {
                    byId.put(id, String.valueOf(document.get("searchableText")));
                }
            }
        }
        return byId;
    }

    /** Snapshot content with the per-run generation identifiers normalised (see the class comment). */
    static String normalisedSnapshot(Path root) throws IOException {
        Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
        byte[] raw = Files.readAllBytes(snapshot);
        String text = looksGzipped(raw) ? gunzip(raw) : new String(raw, StandardCharsets.UTF_8);
        return GENERATION_ID.matcher(text).replaceAll("generation-NORMALISED");
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Ranked result ids per query, in rank order — the observable consequence of identity text. */
    static List<String> rankedIds(Path root) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(root));
        List<String> lines = new ArrayList<>();
        for (String query : QUERIES) {
            List<String> ids = search.search(query, null, null, null).stream()
                    .map(io.effective.retrieval.core.api.model.RankedResult::artifactId)
                    .toList();
            lines.add(query + " => " + String.join(", ", ids));
        }
        return lines;
    }

    private static boolean looksGzipped(byte[] raw) {
        return raw.length > 1 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b;
    }

    private static String gunzip(byte[] raw) throws IOException {
        try (var in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
