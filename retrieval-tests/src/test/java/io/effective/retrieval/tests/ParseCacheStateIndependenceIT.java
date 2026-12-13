package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484 (TQ-009, FR-003/SC-002): the parse cache changes cost, never output. One fixture is
 * indexed twice through the full distribution, once with a cache that admits everything and once
 * with a cache that keeps a single unit, and the graph and the manifest diagnostics must be equal.
 *
 * <p>Arm A, {@code parseCacheHeapShare: 0.9}: every unit is admitted, so every extractor after
 * java-source is served the resident instance java-source parsed. Arm B, {@code parseCacheMaxEntries:
 * 1}: one unit is kept and every other request re-parses from disk. If any extractor mutated a shared
 * unit, or depended on identity, or a large file's comment-less unit differed from a re-parse, the
 * arms would diverge. The JUL receipt is captured to prove the arms really took different cache
 * paths, so the equality is not two identical runs compared to each other.
 *
 * <p>The fixture has a commented file of at least 64 KiB, a file that fails to parse, and at least
 * one file for every Java extractor that calls {@code ParseService.forRun} (found with
 * {@code git grep -l "ParseService.forRun" -- '*}{@code /src/main/*.java'} at the merge-base):
 * <ul>
 *   <li>java-source: {@code JavaSourceRetrievalPlugin}, {@code JavaCallLinkExtractor},
 *       {@code JavaSymbolSolverCallResolver} (classes and calls);</li>
 *   <li>annotation-entrypoint: {@code AnnotationEntrypointRetrievalPlugin};</li>
 *   <li>jaxrs: {@code JaxrsApplicationArtifactExtractor}, {@code JaxrsEndpointArtifactExtractor};</li>
 *   <li>jpa-hibernate: {@code JpaEntityExtractor};</li>
 *   <li>mybatis: {@code MyBatisAnnotationInputs};</li>
 *   <li>scheduling: {@code SchedulingRetrievalPlugin} (needled);</li>
 *   <li>spring-beans: {@code SpringBeansRetrievalPlugin}, {@code SpringBeanArtifactExtractor},
 *       {@code SpringInjectionLinkExtractor}, {@code SpringHttpInvokesLinkExtractor};</li>
 *   <li>spring-data-jpa: {@code SpringDataRepositoryExtractor};</li>
 *   <li>tests-junit: {@code JUnitTestArtifactExtractor}.</li>
 * </ul>
 *
 * <p>{@code @Sequential}: the test raises a JVM-global logger to FINE to read the receipts.
 */
@Sequential
class ParseCacheStateIndependenceIT {

    private static final Logger PARSE_LOG = Logger.getLogger("io.effective.retrieval.javaparse.ParseService");
    private static final Pattern RECEIPT_FIELD = Pattern.compile("(\\w+)=(\\d+)");
    private static final String PARSE_CACHE = "java.parse.parse-cache";

    @Test
    void anAdmitEverythingCacheAndASingleUnitCacheProduceTheSameIndex(@TempDir Path admitAll,
            @TempDir Path singleUnit) throws IOException {
        long javaSourceBytes = seed(admitAll, "parseCacheHeapShare: 0.9");
        seed(singleUnit, "parseCacheMaxEntries: 1");

        // One call site for both arms: io.parse_failure carries JavaParser's problem text, which
        // embeds the parsing thread's stack, and so the caller's line number.
        List<Run> runs = new ArrayList<>();
        for (Path root : List.of(admitAll, singleUnit)) {
            runs.add(index(root));
        }
        Run a = runs.get(0);
        Run b = runs.get(1);

        // Diff gate r1 (Opus): this IT runs the real coordinator, so arm A's budget reads this JVM's
        // heap. These preconditions come first so that a crowded fork fails with its cause named
        // instead of as a misleading arm difference below. They stay assertions, not assumptions: a
        // skip would let the independence check go unverified without anyone noticing.
        Diagnostic info = a.manifest().diagnostics().stream()
                .filter(d -> PARSE_CACHE.equals(d.code())).findFirst().orElseThrow();
        assertThat(info.details()).containsEntry("heapShare", 0.9);
        assertThat(((Number) info.details().get("budgetCeilingSourceBytes")).longValue())
                .as("arm A's budget ceiling holds the whole fixture (%d Java source bytes)", javaSourceBytes)
                .isGreaterThanOrEqualTo(javaSourceBytes);
        long maxHeap = ((Number) info.details().get("maxHeapBytes")).longValue();
        assertThat(a.max("occupiedHeapBytes"))
                .as("the test JVM's heap is at most half occupied when arm A's cache is created (FR-005c)")
                .isLessThanOrEqualTo(maxHeap / 2);
        assertThat(a.min("budgetSourceBytes")).as("arm A's effective budget, after occupancy, holds it too")
                .isGreaterThanOrEqualTo(javaSourceBytes);
        assertThat(a.sum("pressureReleases")).as("no full collection released arm A's cache").isZero();

        // The arms must really differ, or the equality below proves nothing.
        assertThat(a.sum("notAdmitted")).as("arm A admits every successful unit").isZero();
        assertThat(a.sum("hits")).as("arm A serves later extractors from the cache").isPositive();
        assertThat(b.sum("admittedUnits")).as("arm B keeps at most one unit per run state")
                .isLessThanOrEqualTo(b.receipts().size());
        assertThat(b.sum("notAdmitted")).as("arm B re-parses instead").isPositive();
        assertThat(b.sum("failures")).as("the broken file reached the backend").isPositive();

        assertThat(b.artifacts()).as("artifacts, canonical bytes, generation and root masked")
                .containsExactlyElementsOf(a.artifacts());
        assertThat(b.links()).as("links, canonical bytes, generation and root masked")
                .containsExactlyElementsOf(a.links());
        assertThat(b.diagnostics()).as("manifest diagnostics with the parse-cache INFO masked")
                .containsExactlyElementsOf(a.diagnostics());
        assertThat(a.artifacts()).as("the fixture produced a graph").isNotEmpty();
    }

    private record Run(IndexingManifest manifest, List<String> artifacts, List<String> links,
            List<String> diagnostics, List<String> receipts) {

        /** The smallest value of {@code field} over the receipts (each receipt carries it once). */
        long min(String field) {
            long least = Long.MAX_VALUE;
            for (String receipt : receipts) {
                Matcher m = RECEIPT_FIELD.matcher(receipt);
                while (m.find()) {
                    if (m.group(1).equals(field)) {
                        least = Math.min(least, Long.parseLong(m.group(2)));
                    }
                }
            }
            assertThat(least).as("field %s present in a receipt", field).isNotEqualTo(Long.MAX_VALUE);
            return least;
        }

        /** The largest value of {@code field} over the receipts. */
        long max(String field) {
            long most = Long.MIN_VALUE;
            for (String receipt : receipts) {
                Matcher m = RECEIPT_FIELD.matcher(receipt);
                while (m.find()) {
                    if (m.group(1).equals(field)) {
                        most = Math.max(most, Long.parseLong(m.group(2)));
                    }
                }
            }
            assertThat(most).as("field %s present in a receipt", field).isNotEqualTo(Long.MIN_VALUE);
            return most;
        }

        long sum(String field) {
            long total = 0;
            for (String receipt : receipts) {
                Matcher m = RECEIPT_FIELD.matcher(receipt);
                while (m.find()) {
                    if (m.group(1).equals(field)) {
                        total += Long.parseLong(m.group(2));
                    }
                }
            }
            return total;
        }
    }

    private static Run index(Path root) {
        List<String> receipts = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getMessage().startsWith("java-parse parse-cache receipt:")) {
                    receipts.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        capture.setLevel(Level.ALL);
        Level saved = PARSE_LOG.getLevel();
        PARSE_LOG.addHandler(capture);
        PARSE_LOG.setLevel(Level.FINE);
        IndexingManifest manifest;
        try {
            List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                    .map(ServiceLoader.Provider::get).toList();
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            search.load(IndexingCoordinator.workspacePath(root));
            manifest = new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(),
                    plugins).index(root);
        } finally {
            PARSE_LOG.removeHandler(capture);
            PARSE_LOG.setLevel(saved);
        }
        assertThat(receipts).as("every bound run state writes a receipt (logger %s level %s, fine %s, "
                        + "same instance %s)", PARSE_LOG.getName(), PARSE_LOG.getLevel(),
                        PARSE_LOG.isLoggable(Level.FINE),
                        java.util.logging.LogManager.getLogManager().getLogger(PARSE_LOG.getName()) == PARSE_LOG)
                .isNotEmpty();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        String rootText = root.toAbsolutePath().normalize().toString();
        List<String> artifacts = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .map(x -> mask(GraphSnapshotStore.canonicalArtifactBytes(withoutGeneration(x)), rootText))
                .sorted().toList();
        List<String> links = StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .map(x -> mask(GraphSnapshotStore.canonicalLinkBytes(withoutGeneration(x)), rootText))
                .sorted().toList();
        List<String> diagnostics = manifest.diagnostics().stream()
                .filter(d -> !PARSE_CACHE.equals(d.code()))
                .map(d -> String.join("|", d.code(), String.valueOf(d.severity()), d.message(),
                        String.valueOf(d.sourceLocation()), String.valueOf(d.affectedArtifactIds()),
                        String.valueOf(new java.util.TreeMap<>(d.details()))).replace(rootText, "<root>"))
                .sorted().toList();
        return new Run(manifest, artifacts, links, diagnostics, receipts);
    }

    static Artifact withoutGeneration(Artifact a) {
        return new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(), a.summary(),
                a.searchableText(), a.sourceLocation(), a.fields(), a.producer(), "<gen>", a.evidence());
    }

    static Link withoutGeneration(Link l) {
        return new Link(l.id(), l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), l.fields(),
                l.producer(), "<gen>", l.evidence());
    }

    static String mask(byte[] canonical, String rootText) {
        return new String(canonical, StandardCharsets.UTF_8).replace(rootText, "<root>");
    }

    /** Writes the fixture under {@code root} and returns its total Java source bytes. */
    static long seed(Path root, String cacheSetting) throws IOException {
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>pcsi</artifactId><version>1</version></project>
                """);
        write(root, "retrieval-profile.yml", """
                pluginSettings:
                  java-parse:
                    %s
                """.formatted(cacheSetting));
        String main = "src/main/java/app/";
        write(root, main + "OrderService.java", """
                package app;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;
                import org.springframework.web.client.RestTemplate;

                /** Coordinates orders. */
                @Service
                public class OrderService {
                    @Autowired
                    private OrderRepository repository;

                    private final RestTemplate rest = new RestTemplate();

                    /** Places an order and notifies billing. */
                    public void place(String id) {
                        repository.findById(id);
                        rest.getForObject("http://billing/charge/" + id, String.class);
                        new Audit().record(id);
                    }
                }
                """);
        write(root, main + "Audit.java", """
                package app;

                public class Audit {
                    // records an event
                    public void record(String id) {
                    }
                }
                """);
        write(root, main + "OrderEntity.java", """
                package app;

                import javax.persistence.Entity;
                import javax.persistence.Id;
                import javax.persistence.Table;

                @Entity
                @Table(name = "ORDERS")
                public class OrderEntity {
                    @Id
                    private String id;
                }
                """);
        write(root, main + "OrderRepository.java", """
                package app;

                import org.springframework.data.jpa.repository.JpaRepository;

                public interface OrderRepository extends JpaRepository<OrderEntity, String> {
                }
                """);
        write(root, main + "OrderMapper.java", """
                package app;

                import org.apache.ibatis.annotations.Mapper;
                import org.apache.ibatis.annotations.Select;

                @Mapper
                public interface OrderMapper {
                    @Select("SELECT id FROM ORDERS WHERE id = #{id}")
                    String find(String id);
                }
                """);
        write(root, main + "OrderResource.java", """
                package app;

                import javax.ws.rs.GET;
                import javax.ws.rs.Path;

                @Path("/orders")
                public class OrderResource {
                    @GET
                    public String list() {
                        return "[]";
                    }
                }
                """);
        write(root, main + "RestApp.java", """
                package app;

                import javax.ws.rs.ApplicationPath;
                import javax.ws.rs.core.Application;

                @ApplicationPath("/api")
                public class RestApp extends Application {
                }
                """);
        write(root, main + "Jobs.java", """
                package app;

                import org.springframework.scheduling.annotation.Scheduled;

                public class Jobs {
                    @Scheduled(cron = "0 0 3 * * *")
                    public void nightly() {
                        new Audit().record("nightly");
                    }
                }
                """);
        write(root, main + "Listener.java", """
                package app;

                import org.springframework.context.event.EventListener;

                public class Listener {
                    @EventListener
                    public void on(Object event) {
                    }
                }
                """);
        write(root, main + "Broken.java", "package app;\npublic class Broken { void m( }\n");
        StringBuilder large = new StringBuilder("""
                package app;

                /** A generated table, large enough to be parsed without comment attribution. */
                public class LargeTable {
                    /** Returns the first entry. */
                    public int first() {
                        return new Audit().hashCode();
                    }
                """);
        for (int i = 0; large.length() < 70_000; i++) {
            large.append("    /** Entry ").append(i).append(". */\n    public static final int E").append(i)
                    .append(" = ").append(i).append(";\n");
        }
        large.append("}\n");
        write(root, main + "LargeTable.java", large.toString());
        write(root, "src/test/java/app/OrderServiceTest.java", """
                package app;

                import org.junit.jupiter.api.Test;

                class OrderServiceTest {
                    @Test
                    void places() {
                        new OrderService().place("1");
                    }
                }
                """);
        assertThat(Files.size(root.resolve(main + "LargeTable.java"))).isGreaterThanOrEqualTo(65_536);
        try (Stream<Path> files = Files.walk(root)) {
            long total = 0;
            for (Path p : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                total += Files.size(p);
            }
            return total;
        }
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
