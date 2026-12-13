package fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Synthetic fixture for feature 030 envelope-shape validation.
 *
 * <p>The fixture is intentionally generated from synthetic source text only. It
 * contains no real-project identifiers, snippets, counts, or source-derived item lists.
 *
 * <p>CONTRACT INVARIANT: this builder is shape-driven. It writes only generated
 * synthetic source files, never copied real-project code, raw graph snapshots, raw
 * manifests, source-derived item lists, or source snippets. It writes enough
 * synthetic Java classes to exercise truncation/cursor-oriented assertions for
 * {@code search_artifacts}, while keeping deterministic counts for exact
 * assertions. The first implementation targets {@code search_artifacts} for both
 * truncation and cursor behavior because it has schema-required truncation
 * metadata and optional continuation handles in the 030 conformance matrix.
 */
public final class EnvelopeShapeFixtures {
    public static final int GENERATED_JAVA_CLASS_COUNT = 64;
    public static final String TRUNCATION_TOOL = "search_artifacts";
    public static final String CURSOR_TOOL = "search_artifacts";

    public record SyntheticProject(
            Path projectRoot,
            List<String> expectedArtifactKinds,
            List<String> expectedLinkTypes,
            String truncationTool,
            String cursorTool,
            int generatedJavaClassCount
    ) {
        public SyntheticProject {
            expectedArtifactKinds = List.copyOf(expectedArtifactKinds);
            expectedLinkTypes = List.copyOf(expectedLinkTypes);
        }
    }

    /** Six v1.7.0 contract families. Order matters: matches the matrix column order. */
    public enum ContractFamily {
        RC,  // Response Confidence
        RH,  // Refinement Hints
        SDC, // Search Diagnostic Codes
        DS,  // Diagnostic Summaries
        TM,  // Truncation Metadata
        CH   // Cursor Handle
    }

    /** Cell-level expectation per the matrix legend. */
    public enum Expectation {
        M_SCHEMA,
        M_WHEN_APPLICABLE,
        OPTIONAL,
        NOT_APPLICABLE
    }

    public static final class EnvelopeConformanceMatrix {
        public static final List<String> TOOLS = List.of(
                "search_artifacts", "get_artifact", "trace_path", "impact", "explain_related",
                "index_project", "index_status", "diagnostics",
                "list_plugins", "list_plugin_tools", "get_plugin_docs", "quality_report");

        public static final Map<String, Map<ContractFamily, Expectation>> CELLS = buildCells();

        private static Map<String, Map<ContractFamily, Expectation>> buildCells() {
            Map<String, Map<ContractFamily, Expectation>> cells = new LinkedHashMap<>();
            put(cells, "search_artifacts",     Expectation.M_SCHEMA,           Expectation.M_SCHEMA,           Expectation.M_WHEN_APPLICABLE, Expectation.M_WHEN_APPLICABLE, Expectation.M_SCHEMA,           Expectation.OPTIONAL);
            put(cells, "get_artifact",         Expectation.M_SCHEMA,           Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.M_SCHEMA,           Expectation.NOT_APPLICABLE);
            put(cells, "trace_path",           Expectation.OPTIONAL,           Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.M_SCHEMA,           Expectation.OPTIONAL);
            put(cells, "impact",               Expectation.M_SCHEMA,           Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.OPTIONAL,           Expectation.OPTIONAL);
            put(cells, "explain_related",      Expectation.M_SCHEMA,           Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.OPTIONAL,           Expectation.OPTIONAL);
            put(cells, "index_project",        Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE);
            put(cells, "index_status",         Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE);
            put(cells, "diagnostics",          Expectation.NOT_APPLICABLE,     Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE,    Expectation.M_WHEN_APPLICABLE, Expectation.OPTIONAL,           Expectation.NOT_APPLICABLE);
            put(cells, "list_plugins",         Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE);
            put(cells, "list_plugin_tools",    Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE);
            put(cells, "get_plugin_docs",      Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE);
            put(cells, "quality_report",       Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,    Expectation.NOT_APPLICABLE,     Expectation.NOT_APPLICABLE);
            return Collections.unmodifiableMap(cells);
        }

        private static void put(Map<String, Map<ContractFamily, Expectation>> cells, String tool,
                                Expectation rc, Expectation rh, Expectation sdc,
                                Expectation ds, Expectation tm, Expectation ch) {
            Map<ContractFamily, Expectation> row = new LinkedHashMap<>();
            row.put(ContractFamily.RC, Objects.requireNonNull(rc, "rc"));
            row.put(ContractFamily.RH, Objects.requireNonNull(rh, "rh"));
            row.put(ContractFamily.SDC, Objects.requireNonNull(sdc, "sdc"));
            row.put(ContractFamily.DS, Objects.requireNonNull(ds, "ds"));
            row.put(ContractFamily.TM, Objects.requireNonNull(tm, "tm"));
            row.put(ContractFamily.CH, Objects.requireNonNull(ch, "ch"));
            cells.put(tool, Collections.unmodifiableMap(row));
        }

        private EnvelopeConformanceMatrix() {
        }
    }

    public static SyntheticProject writeSyntheticProject(Path projectRoot) throws IOException {
        write(projectRoot.resolve("pom.xml"), pom());
        write(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialRoute.java"), trialRoute());
        write(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialService.java"), trialService());
        write(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialRepository.java"), trialRepository());
        write(projectRoot.resolve("src/main/java/org/synthetic/trial/InjectedShape.java"), injectedShape());
        write(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialEntity.java"), trialEntity());
        write(projectRoot.resolve("src/main/resources/applicationContext.xml"), springXml());
        write(projectRoot.resolve("src/main/resources/mappers/TrialMapper.xml"), mybatisMapper());
        write(projectRoot.resolve("db/schema.sql"), sqlSchema());
        for (int i = 0; i < GENERATED_JAVA_CLASS_COUNT; i++) {
            write(projectRoot.resolve("src/main/java/org/synthetic/trial/generated/GeneratedShape%02d.java".formatted(i)),
                    generatedClass(i));
        }
        return new SyntheticProject(projectRoot,
                List.of("java.class", "java.method", "spring.bean", "jpa.entity", "mybatis.statement", "db.table"),
                List.of("calls", "configured_as", "injects", "maps_to", "reads", "writes"),
                TRUNCATION_TOOL, CURSOR_TOOL, GENERATED_JAVA_CLASS_COUNT);
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static String pom() {
        return """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>org.synthetic</groupId>
                  <artifactId>envelope-shape-fixture</artifactId>
                  <version>1.0.0</version>
                </project>
                """;
    }

    private static String trialRoute() {
        return """
                package org.synthetic.trial;

                import org.springframework.beans.factory.annotation.Autowired;

                public class TrialRoute {
                    private final TrialService trialService = new TrialService();
                    @Autowired
                    private TrialService injectedTrialService;

                    public TrialEntity find(long id) {
                        return trialService.find(id);
                    }
                }
                """;
    }

    private static String trialService() {
        return """
                package org.synthetic.trial;

                public class TrialService {
                    private final TrialRepository repository = new TrialRepository();

                    public TrialEntity find(long id) {
                        return repository.find(id);
                    }
                }
                """;
    }

    private static String trialRepository() {
        return """
                package org.synthetic.trial;

                public class TrialRepository {
                    public TrialEntity find(long id) {
                        TrialEntity entity = new TrialEntity();
                        entity.id = id;
                        return entity;
                    }
                }
                """;
    }

    private static String injectedShape() {
        return """
                package org.synthetic.trial;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service
                class InjectedShapeRoute {
                    @Autowired
                    private InjectedShapeService service;
                }

                @Service
                class InjectedShapeService {
                }
                """;
    }

    private static String trialEntity() {
        return """
                package org.synthetic.trial;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;

                @Entity
                @Table(schema = "SYNTHETIC_SCHEMA", name = "TRIAL_RECORD")
                public class TrialEntity {
                    @Id
                    public long id;
                }
                """;
    }

    private static String springXml() {
        return """
                <beans>
                  <bean id="trialRepository" class="org.synthetic.trial.TrialRepository"/>
                  <bean id="trialService" class="org.synthetic.trial.TrialService"/>
                  <bean id="trialRoute" class="org.synthetic.trial.TrialRoute"/>
                </beans>
                """;
    }

    private static String mybatisMapper() {
        return """
                <mapper namespace="TrialMapper">
                  <select id="selectTrial">
                    SELECT * FROM SYNTHETIC_SCHEMA.TRIAL_RECORD WHERE ID = #{id}
                  </select>
                  <update id="updateTrial">
                    UPDATE SYNTHETIC_SCHEMA.TRIAL_RECORD SET ID = #{id}
                  </update>
                </mapper>
                """;
    }

    private static String sqlSchema() {
        return """
                CREATE TABLE SYNTHETIC_SCHEMA.TRIAL_RECORD (
                  ID BIGINT PRIMARY KEY
                );
                """;
    }

    private static String generatedClass(int index) {
        return """
                package org.synthetic.trial.generated;

                public class GeneratedShape%02d {
                    public String label() {
                        return "shape-%02d";
                    }
                }
                """.formatted(index, index);
    }

    private EnvelopeShapeFixtures() {
    }
}
