package io.effective.retrieval.core.runtime.trace.fixtures;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 169 — synthetic, GENERIC graph fixtures for the two trace capabilities (not OpenMRS-tuned).
 * Each builder returns a {@link Fixture} (artifacts + links) that callers index into a real
 * {@code RetrievalService} (Lucene + graph snapshot + manifest) via {@code TraceServiceTestSupport}.
 *
 * <p>Idiom coverage: entrypoint = Spring+MyBatis AND web.xml AND scheduling; table = MyBatis statements
 * AND JPA entities/repositories. Link directions are minted to match the source-verified extractor
 * facts (e.g. {@code table.read_by} source=table→statement, {@code class.implements_statement}
 * source=type→statement, {@code maps_to} source=entity→table).
 */
public final class TraceFixtures {

    public record Fixture(List<Artifact> artifacts, List<Link> links) {
    }

    private TraceFixtures() {
    }

    // --------------------------------------------------------------------- entrypoint fixtures

    /**
     * Spring MVC {@code /users/{id}} → handler method → service → MyBatis mapper method (in the mapper
     * INTERFACE type) → statement → USERS table. Plus a test that covers the handler method. The forward
     * {@code calls}* walk reaches the mapper {@code java.method} but never the mapper TYPE.
     */
    public static Fixture springMyBatisUsers() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();

        a.add(art("spring.endpoint:UsersController.get", "spring.endpoint", "GET /users/{id}",
                "com.x.UsersController#get", "src/main/java/com/x/UsersController.java", 20,
                Map.of("urlPatterns", List.of("/users/{id}"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:UsersController.get", "java.method", "get", "com.x.UsersController#get",
                "src/main/java/com/x/UsersController.java", 21, Map.of()));
        a.add(art("java.method:UserService.find", "java.method", "find", "com.x.UserService#find",
                "src/main/java/com/x/UserService.java", 12, Map.of()));
        a.add(art("java.interface:UserMapper", "java.interface", "UserMapper", "com.x.UserMapper",
                "src/main/java/com/x/UserMapper.java", 5, Map.of()));
        a.add(art("java.method:UserMapper.selectById", "java.method", "selectById",
                "com.x.UserMapper#selectById", "src/main/java/com/x/UserMapper.java", 7, Map.of()));
        a.add(art("mybatis.statement:UserMapper.selectById", "mybatis.statement", "selectById",
                "com.x.UserMapper.selectById", "src/main/resources/UserMapper.xml", 3, Map.of()));
        a.add(art("db.table:public.users", "db.table", "users", "public.users",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("test.junit.method:UsersControllerTest.getReturnsUser", "test.junit.method",
                "getReturnsUser", "com.x.UsersControllerTest#getReturnsUser",
                "src/test/java/com/x/UsersControllerTest.java", 30, Map.of()));

        l.add(link("spring.endpoint:UsersController.get", "java.method:UsersController.get",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        l.add(link("java.method:UsersController.get", "java.method:UserService.find", "calls",
                Confidence.EXACT, "java-calls"));
        l.add(link("java.method:UserService.find", "java.method:UserMapper.selectById", "calls",
                Confidence.EXACT, "java-calls"));
        // declares is source=TYPE→member (the wrong direction to recover a method's declaring type).
        l.add(link("java.interface:UserMapper", "java.method:UserMapper.selectById", "declares",
                Confidence.EXACT, "java-declares"));
        // class.implements_statement is source=TYPE→statement.
        l.add(link("java.interface:UserMapper", "mybatis.statement:UserMapper.selectById",
                "class.implements_statement", Confidence.EXACT, "mybatis"));
        // reads is source=statement→table.
        l.add(link("mybatis.statement:UserMapper.selectById", "db.table:public.users", "reads",
                Confidence.INFERRED, "mybatis"));
        // table.read_by is source=table→statement (reverse link minted by sql-schema).
        l.add(link("db.table:public.users", "mybatis.statement:UserMapper.selectById", "table.read_by",
                Confidence.INFERRED, "sql-schema"));
        // tests: source=test→subject (covers the handler method).
        l.add(link("test.junit.method:UsersControllerTest.getReturnsUser",
                "java.method:UsersController.get", "tests", Confidence.EXACT, "junit"));

        return new Fixture(a, l);
    }

    /**
     * Multi-endpoint: {@code /users/list} literal + {@code /users/{name}} templated; {@code /orders} with
     * GET and POST split endpoints + an all-verbs {@code /orders/all} endpoint (empty httpMethods).
     */
    public static Fixture springMultiEndpoint() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();

        a.add(art("spring.endpoint:literal", "spring.endpoint", "GET /users/list", "com.x.U#list",
                "src/main/java/com/x/U.java", 10,
                Map.of("urlPatterns", List.of("/users/list"), "httpMethods", List.of("GET"))));
        a.add(art("spring.endpoint:templated", "spring.endpoint", "GET /users/{name}", "com.x.U#byName",
                "src/main/java/com/x/U.java", 14,
                Map.of("urlPatterns", List.of("/users/{name}"), "httpMethods", List.of("GET"))));
        a.add(art("spring.endpoint:ordersGet", "spring.endpoint", "GET /orders", "com.x.O#list",
                "src/main/java/com/x/O.java", 8,
                Map.of("urlPatterns", List.of("/orders"), "httpMethods", List.of("GET"))));
        a.add(art("spring.endpoint:ordersPost", "spring.endpoint", "POST /orders", "com.x.O#create",
                "src/main/java/com/x/O.java", 12,
                Map.of("urlPatterns", List.of("/orders"), "httpMethods", List.of("POST"))));
        a.add(art("spring.endpoint:ordersAll", "spring.endpoint", "ALL /orders/all", "com.x.O#all",
                "src/main/java/com/x/O.java", 16,
                Map.of("urlPatterns", List.of("/orders/all"), "httpMethods", List.of())));
        a.add(art("java.method:U.list", "java.method", "list", "com.x.U#list",
                "src/main/java/com/x/U.java", 11, Map.of()));
        a.add(art("java.method:U.byName", "java.method", "byName", "com.x.U#byName",
                "src/main/java/com/x/U.java", 15, Map.of()));
        a.add(art("java.method:O.list", "java.method", "list", "com.x.O#list",
                "src/main/java/com/x/O.java", 9, Map.of()));
        a.add(art("java.method:O.create", "java.method", "create", "com.x.O#create",
                "src/main/java/com/x/O.java", 13, Map.of()));
        a.add(art("java.method:O.all", "java.method", "all", "com.x.O#all",
                "src/main/java/com/x/O.java", 17, Map.of()));

        l.add(link("spring.endpoint:literal", "java.method:U.list", "spring.endpoint.handled_by",
                Confidence.EXACT, "spring-mvc"));
        l.add(link("spring.endpoint:templated", "java.method:U.byName", "spring.endpoint.handled_by",
                Confidence.EXACT, "spring-mvc"));
        l.add(link("spring.endpoint:ordersGet", "java.method:O.list", "spring.endpoint.handled_by",
                Confidence.EXACT, "spring-mvc"));
        l.add(link("spring.endpoint:ordersPost", "java.method:O.create", "spring.endpoint.handled_by",
                Confidence.EXACT, "spring-mvc"));
        l.add(link("spring.endpoint:ordersAll", "java.method:O.all", "spring.endpoint.handled_by",
                Confidence.EXACT, "spring-mvc"));
        return new Fixture(a, l);
    }

    /** web.xml {@code /legacy/*} → servlet → handler class (class-level downstream). */
    public static Fixture webXmlLegacy() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("web.mapping:legacy", "web.mapping", "/legacy/*", "/legacy/*",
                "src/main/webapp/WEB-INF/web.xml", 30,
                Map.of("urlPatterns", List.of("/legacy/*"))));
        a.add(art("web.servlet:LegacyServlet", "web.servlet", "LegacyServlet", "com.x.LegacyServlet",
                "src/main/webapp/WEB-INF/web.xml", 20, Map.of()));
        a.add(art("java.class:LegacyServlet", "java.class", "LegacyServlet", "com.x.LegacyServlet",
                "src/main/java/com/x/LegacyServlet.java", 6, Map.of()));
        a.add(art("java.method:LegacyServlet.service", "java.method", "service",
                "com.x.LegacyServlet#service", "src/main/java/com/x/LegacyServlet.java", 9, Map.of()));
        l.add(link("web.mapping:legacy", "web.servlet:LegacyServlet", "web.routes_to",
                Confidence.EXACT, "web-xml"));
        l.add(link("web.servlet:LegacyServlet", "java.class:LegacyServlet", "web.handled_by",
                Confidence.EXACT, "web-xml"));
        l.add(link("java.class:LegacyServlet", "java.method:LegacyServlet.service", "calls",
                Confidence.EXACT, "java-calls"));
        return new Fixture(a, l);
    }

    /**
     * Feature 207 (I-1 pin) — web.xml {@code /secured/*} → servlet → handler {@code java.class} that
     * DECLARES a member method which is covered by a test {@code calls} edge (call-evidence). The
     * entrypoint trace's covering-tests for the CLASS handler must now UNION that member-derived
     * call-evidence test ({@code coveredByForClass} member union, intended honesty improvement). If
     * {@code coveredByForClass} reverted to class-only naming, the class carries NO inbound {@code tests}
     * edge here, so the covering-tests segment would be empty — this fixture pins the new behavior.
     */
    public static Fixture webXmlClassHandlerMemberCovered() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("web.mapping:secured", "web.mapping", "/secured/*", "/secured/*",
                "src/main/webapp/WEB-INF/web.xml", 40,
                Map.of("urlPatterns", List.of("/secured/*"))));
        a.add(art("web.servlet:SecuredServlet", "web.servlet", "SecuredServlet", "com.x.SecuredServlet",
                "src/main/webapp/WEB-INF/web.xml", 25, Map.of()));
        a.add(art("java.class:SecuredServlet", "java.class", "SecuredServlet", "com.x.SecuredServlet",
                "src/main/java/com/x/SecuredServlet.java", 6, Map.of()));
        a.add(art("java.method:SecuredServlet.doGet", "java.method", "doGet",
                "com.x.SecuredServlet#doGet", "src/main/java/com/x/SecuredServlet.java", 9, Map.of()));
        a.add(art("test.junit.method:SecuredServletTest.servesReport", "test.junit.method",
                "servesReport", "com.x.SecuredServletTest#servesReport",
                "src/test/java/com/x/SecuredServletTest.java", 18, Map.of()));
        l.add(link("web.mapping:secured", "web.servlet:SecuredServlet", "web.routes_to",
                Confidence.EXACT, "web-xml"));
        l.add(link("web.servlet:SecuredServlet", "java.class:SecuredServlet", "web.handled_by",
                Confidence.EXACT, "web-xml"));
        // The class DECLARES the member (source=class→member): coveredByForClass unions the member's
        // call-evidence tests via this declares edge.
        l.add(link("java.class:SecuredServlet", "java.method:SecuredServlet.doGet", "declares",
                Confidence.EXACT, "java-declares"));
        // A test calls the member directly → call-evidence covering test for the member (and, via the
        // member union, for the class handler).
        l.add(link("test.junit.method:SecuredServletTest.servesReport",
                "java.method:SecuredServlet.doGet", "calls", Confidence.EXACT, "junit"));
        return new Fixture(a, l);
    }

    /**
     * Spring MVC endpoint whose handler method has a DIRECT {@code reads}→{@code db.table} edge (the rare
     * v1 case where the {@code tables} segment is non-empty from a forward entrypoint walk). T-a.
     */
    public static Fixture directReadHandler() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("spring.endpoint:ReportController.run", "spring.endpoint", "GET /report",
                "com.x.ReportController#run", "src/main/java/com/x/ReportController.java", 20,
                Map.of("urlPatterns", List.of("/report"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:ReportController.run", "java.method", "run", "com.x.ReportController#run",
                "src/main/java/com/x/ReportController.java", 21, Map.of()));
        a.add(art("db.table:public.report", "db.table", "report", "public.report",
                "src/main/resources/schema.sql", 1, Map.of()));
        l.add(link("spring.endpoint:ReportController.run", "java.method:ReportController.run",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        // A DIRECT java.method -> db.table reads edge (rare; harvested by harvestDirectTables).
        l.add(link("java.method:ReportController.run", "db.table:public.report", "reads",
                Confidence.INFERRED, "sql-usage"));
        return new Fixture(a, l);
    }

    /** web.xml mapping whose {@code routes_to} link is ABSENT → resolved-but-unhandled (T-f). */
    public static Fixture webXmlUnhandled() {
        List<Artifact> a = new ArrayList<>();
        a.add(art("web.mapping:orphan", "web.mapping", "/orphan/*", "/orphan/*",
                "src/main/webapp/WEB-INF/web.xml", 30, Map.of("urlPatterns", List.of("/orphan/*"))));
        // No web.servlet, no web.routes_to link: the mapping resolves but reaches no handler.
        return new Fixture(a, List.of());
    }

    /**
     * Scheduling job whose {@code scheduling.runs} link is INFERRED and reaches a {@code java.class}
     * (the class-level fallback), so the handler hop is INFERRED + advisory (T-g).
     */
    public static Fixture schedulingClassFallback() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("scheduling.quartz_job:NightlyJob", "scheduling.quartz_job", "NightlyJob",
                "com.x.NightlyJob", "src/main/java/com/x/NightlyJob.java", 10, Map.of()));
        a.add(art("java.class:NightlyJob", "java.class", "NightlyJob", "com.x.NightlyJob",
                "src/main/java/com/x/NightlyJob.java", 8, Map.of()));
        l.add(link("scheduling.quartz_job:NightlyJob", "java.class:NightlyJob", "scheduling.runs",
                Confidence.INFERRED, "scheduling"));
        return new Fixture(a, l);
    }

    /**
     * Spring MVC endpoint whose handler method is literally named {@code get}, traced with
     * {@code method="get"}: the verb interpretation wins (T-k).
     */
    public static Fixture handlerNamedGet() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("spring.endpoint:ItemController.get", "spring.endpoint", "GET /items",
                "com.x.ItemController#get", "src/main/java/com/x/ItemController.java", 20,
                Map.of("urlPatterns", List.of("/items"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:ItemController.get", "java.method", "get", "com.x.ItemController#get",
                "src/main/java/com/x/ItemController.java", 21, Map.of()));
        l.add(link("spring.endpoint:ItemController.get", "java.method:ItemController.get",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        return new Fixture(a, l);
    }

    /**
     * Spring endpoint with TWO {@code spring.endpoint.handled_by} links to distinct methods (an ambiguous
     * extractor emission): {@code firstLink} must deterministically pick the LOWEST targetId (T for
     * firstLink tie-break / FR-018). The two downstream methods BOTH have a direct {@code reads} edge to
     * the SAME table, exercising {@code harvestDirectTables} cross-method de-duplication.
     */
    public static Fixture twoHandlersSharedTable() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("spring.endpoint:DualController.run", "spring.endpoint", "GET /dual",
                "com.x.DualController#run", "src/main/java/com/x/DualController.java", 20,
                Map.of("urlPatterns", List.of("/dual"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:DualController.handlerA", "java.method", "handlerA",
                "com.x.DualController#handlerA", "src/main/java/com/x/DualController.java", 22, Map.of()));
        a.add(art("java.method:DualController.handlerB", "java.method", "handlerB",
                "com.x.DualController#handlerB", "src/main/java/com/x/DualController.java", 30, Map.of()));
        a.add(art("db.table:public.shared", "db.table", "shared", "public.shared",
                "src/main/resources/schema.sql", 1, Map.of()));
        // TWO handled_by links: handlerA (lower id) vs handlerB; firstLink must pick handlerA.
        l.add(link("spring.endpoint:DualController.run", "java.method:DualController.handlerB",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        l.add(link("spring.endpoint:DualController.run", "java.method:DualController.handlerA",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        // handlerA calls handlerB; BOTH read the same table -> harvestDirectTables must de-dup to one row.
        l.add(link("java.method:DualController.handlerA", "java.method:DualController.handlerB", "calls",
                Confidence.EXACT, "java-calls"));
        l.add(link("java.method:DualController.handlerA", "db.table:public.shared", "reads",
                Confidence.INFERRED, "sql-usage"));
        l.add(link("java.method:DualController.handlerB", "db.table:public.shared", "reads",
                Confidence.INFERRED, "sql-usage"));
        return new Fixture(a, l);
    }

    /** A Quartz job entrypoint matched by its QUALIFIED NAME (not its plain name) via nameMatches. */
    public static Fixture quartzJobByQualifiedName() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("scheduling.quartz_job:report", "scheduling.quartz_job", "report",
                "com.acme.jobs.ReportJob", "src/main/java/com/acme/jobs/ReportJob.java", 12, Map.of()));
        a.add(art("java.method:ReportJob.execute", "java.method", "execute", "com.acme.jobs.ReportJob#execute",
                "src/main/java/com/acme/jobs/ReportJob.java", 14, Map.of()));
        l.add(link("scheduling.quartz_job:report", "java.method:ReportJob.execute", "scheduling.runs",
                Confidence.EXACT, "scheduling"));
        return new Fixture(a, l);
    }

    /** Scheduling: a @Scheduled method entrypoint → handler method via scheduling.runs (EXACT → method). */
    public static Fixture schedulingJob() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("scheduling.scheduled_method:CleanupJob.run", "scheduling.scheduled_method",
                "CleanupJob.run", "com.x.CleanupJob#run", "src/main/java/com/x/CleanupJob.java", 14,
                Map.of()));
        a.add(art("java.method:CleanupJob.run", "java.method", "run", "com.x.CleanupJob#run",
                "src/main/java/com/x/CleanupJob.java", 15, Map.of()));
        a.add(art("java.method:CleanupJob.purge", "java.method", "purge", "com.x.CleanupJob#purge",
                "src/main/java/com/x/CleanupJob.java", 22, Map.of()));
        l.add(link("scheduling.scheduled_method:CleanupJob.run", "java.method:CleanupJob.run",
                "scheduling.runs", Confidence.EXACT, "scheduling"));
        l.add(link("java.method:CleanupJob.run", "java.method:CleanupJob.purge", "calls",
                Confidence.EXACT, "java-calls"));
        return new Fixture(a, l);
    }

    // --------------------------------------------------------------------- table fixtures

    /** A table read+written by MyBatis statements AND mapped by a JPA entity with a Spring-Data repo. */
    public static Fixture myBatisJpaCombined() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.orders", "db.table", "orders", "public.orders",
                "src/main/resources/schema.sql", 1, Map.of()));
        // MyBatis idiom.
        a.add(art("mybatis.statement:OrderMapper.selectById", "mybatis.statement", "selectById",
                "com.x.OrderMapper.selectById", "src/main/resources/OrderMapper.xml", 3, Map.of()));
        a.add(art("mybatis.statement:OrderMapper.insert", "mybatis.statement", "insert",
                "com.x.OrderMapper.insert", "src/main/resources/OrderMapper.xml", 8, Map.of()));
        a.add(art("java.interface:OrderMapper", "java.interface", "OrderMapper", "com.x.OrderMapper",
                "src/main/java/com/x/OrderMapper.java", 5, Map.of()));
        // JPA idiom.
        a.add(art("jpa.entity:Order", "jpa.entity", "Order", "com.x.Order",
                "src/main/java/com/x/Order.java", 10, Map.of()));
        a.add(art("springdata.repository:OrderRepository", "springdata.repository", "OrderRepository",
                "com.x.OrderRepository", "src/main/java/com/x/OrderRepository.java", 4, Map.of()));

        l.add(link("db.table:public.orders", "mybatis.statement:OrderMapper.selectById", "table.read_by",
                Confidence.INFERRED, "sql-schema"));
        l.add(link("db.table:public.orders", "mybatis.statement:OrderMapper.insert", "table.written_by",
                Confidence.INFERRED, "sql-schema"));
        l.add(link("java.interface:OrderMapper", "mybatis.statement:OrderMapper.selectById",
                "class.implements_statement", Confidence.EXACT, "mybatis"));
        l.add(link("java.interface:OrderMapper", "mybatis.statement:OrderMapper.insert",
                "class.implements_statement", Confidence.EXACT, "mybatis"));
        l.add(link("jpa.entity:Order", "db.table:public.orders", "maps_to", Confidence.EXACT, "jpa-hibernate"));
        l.add(link("springdata.repository:OrderRepository", "jpa.entity:Order", "repository_for_entity",
                Confidence.EXACT, "spring-data-jpa"));
        return new Fixture(a, l);
    }

    /** MyBatis-only: table USERS read by one statement; JPA section must be honestly empty. */
    public static Fixture myBatisOnly() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.users", "db.table", "users", "public.users",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("mybatis.statement:UserMapper.selectById", "mybatis.statement", "selectById",
                "com.x.UserMapper.selectById", "src/main/resources/UserMapper.xml", 3, Map.of()));
        a.add(art("java.interface:UserMapper", "java.interface", "UserMapper", "com.x.UserMapper",
                "src/main/java/com/x/UserMapper.java", 5, Map.of()));
        l.add(link("db.table:public.users", "mybatis.statement:UserMapper.selectById", "table.read_by",
                Confidence.INFERRED, "sql-schema"));
        l.add(link("java.interface:UserMapper", "mybatis.statement:UserMapper.selectById",
                "class.implements_statement", Confidence.EXACT, "mybatis"));
        return new Fixture(a, l);
    }

    /** JPA-only: table patient mapped by entity Patient + repo; MyBatis section must be honestly empty. */
    public static Fixture jpaOnly() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.patient", "db.table", "patient", "public.patient",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("jpa.entity:Patient", "jpa.entity", "Patient", "com.x.Patient",
                "src/main/java/com/x/Patient.java", 10, Map.of()));
        a.add(art("springdata.repository:PatientRepository", "springdata.repository", "PatientRepository",
                "com.x.PatientRepository", "src/main/java/com/x/PatientRepository.java", 4, Map.of()));
        l.add(link("jpa.entity:Patient", "db.table:public.patient", "maps_to", Confidence.EXACT,
                "jpa-hibernate"));
        l.add(link("springdata.repository:PatientRepository", "jpa.entity:Patient",
                "repository_for_entity", Confidence.EXACT, "spring-data-jpa"));
        return new Fixture(a, l);
    }

    /**
     * JPA depth-bound fixture (T-h, C2 proof): table ← entity (maps_to, depth 1) ← repository
     * (repository_for_entity, depth 2). An UNRELATED reverse neighbor of the entity (a {@code calls} edge)
     * and a node only reachable PAST depth 2 (reverse of the repository) are both present — the fixed
     * depth-2 reverse walk follows ONLY maps_to / repository_for_entity, so neither is included.
     */
    public static Fixture jpaDepthBound() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.orders", "db.table", "orders", "public.orders",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("jpa.entity:Order", "jpa.entity", "Order", "com.x.Order",
                "src/main/java/com/x/Order.java", 10, Map.of()));
        a.add(art("springdata.repository:OrderRepository", "springdata.repository", "OrderRepository",
                "com.x.OrderRepository", "src/main/java/com/x/OrderRepository.java", 4, Map.of()));
        a.add(art("java.class:OrderEventListener", "java.class", "OrderEventListener",
                "com.x.OrderEventListener", "src/main/java/com/x/OrderEventListener.java", 6, Map.of()));
        a.add(art("java.class:OrderRepositoryConfig", "java.class", "OrderRepositoryConfig",
                "com.x.OrderRepositoryConfig", "src/main/java/com/x/OrderRepositoryConfig.java", 3,
                Map.of()));
        l.add(link("jpa.entity:Order", "db.table:public.orders", "maps_to", Confidence.EXACT,
                "jpa-hibernate"));
        l.add(link("springdata.repository:OrderRepository", "jpa.entity:Order", "repository_for_entity",
                Confidence.EXACT, "spring-data-jpa"));
        // depth-1 reverse of entity by a DIFFERENT link type — the walk must not follow it.
        l.add(link("java.class:OrderEventListener", "jpa.entity:Order", "calls", Confidence.EXACT,
                "java-calls"));
        // depth-3 reverse of the repository — past the fixed depth-2 frontier.
        l.add(link("java.class:OrderRepositoryConfig", "springdata.repository:OrderRepository",
                "calls", Confidence.EXACT, "java-calls"));
        return new Fixture(a, l);
    }

    /**
     * MyBatis access-tie fixture (T-j): table READ by two statements and WRITTEN by two statements, with
     * intra-access id ties, so the ordering is exactly (access, statement.artifactId): the two READ rows
     * (id-sorted) precede the two WRITE rows (id-sorted).
     */
    public static Fixture myBatisAccessTie() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.ledger", "db.table", "ledger", "public.ledger",
                "src/main/resources/schema.sql", 1, Map.of()));
        String[] reads = {"mybatis.statement:LedgerMapper.selectB", "mybatis.statement:LedgerMapper.selectA"};
        String[] writes = {"mybatis.statement:LedgerMapper.insertB", "mybatis.statement:LedgerMapper.insertA"};
        for (String id : reads) {
            a.add(art(id, "mybatis.statement", id.substring(id.lastIndexOf('.') + 1),
                    "com.x." + id.substring(id.indexOf(':') + 1), "src/main/resources/LedgerMapper.xml", 3,
                    Map.of()));
            l.add(link("db.table:public.ledger", id, "table.read_by", Confidence.INFERRED, "sql-schema"));
        }
        for (String id : writes) {
            a.add(art(id, "mybatis.statement", id.substring(id.lastIndexOf('.') + 1),
                    "com.x." + id.substring(id.indexOf(':') + 1), "src/main/resources/LedgerMapper.xml", 8,
                    Map.of()));
            l.add(link("db.table:public.ledger", id, "table.written_by", Confidence.INFERRED, "sql-schema"));
        }
        return new Fixture(a, l);
    }

    /**
     * Canonical-id fixture: a legacy table id minted by sql-schema (carrying the reverse links) PLUS a
     * deliberately-minted non-canonical same-named twin (different qualified id) carrying ZERO reverse
     * links (the 149-trap guard).
     */
    public static final String CANONICAL_ACCOUNT_ID = "db.table:catalog=main.public.account";
    public static final String NON_CANONICAL_ACCOUNT_TWIN_ID = "db.table:catalog=other.public.account";
    public static final String ACCOUNT_LEGACY_ID = "db.table:account";

    public static Fixture tableCanonicalId() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        // The canonical instance carries the legacyId the resolver matches AND the reverse link.
        a.add(legacyTable(CANONICAL_ACCOUNT_ID, "account", "main.public.account", ACCOUNT_LEGACY_ID));
        // A non-canonical same-NAMED twin with a DIFFERENT qualified id and NO matching legacyId,
        // carrying ZERO reverse links (149-trap guard): starting the trace here would silently empty.
        a.add(legacyTable(NON_CANONICAL_ACCOUNT_TWIN_ID, "account", "other.public.account",
                "db.table:other_account"));
        a.add(art("mybatis.statement:AccountMapper.selectById", "mybatis.statement", "selectById",
                "com.x.AccountMapper.selectById", "src/main/resources/AccountMapper.xml", 3, Map.of()));
        a.add(art("java.interface:AccountMapper", "java.interface", "AccountMapper", "com.x.AccountMapper",
                "src/main/java/com/x/AccountMapper.java", 5, Map.of()));
        l.add(link(CANONICAL_ACCOUNT_ID, "mybatis.statement:AccountMapper.selectById",
                "table.read_by", Confidence.INFERRED, "sql-schema"));
        l.add(link("java.interface:AccountMapper", "mybatis.statement:AccountMapper.selectById",
                "class.implements_statement", Confidence.EXACT, "mybatis"));
        return new Fixture(a, l);
    }

    /** Two genuinely distinct qualified tables for one legacy name → resolver AMBIGUOUS. */
    public static Fixture tableAmbiguous() {
        List<Artifact> a = new ArrayList<>();
        a.add(legacyTable("db.table:catalog=main.public.ledger", "ledger", "main.public.ledger",
                "db.table:ledger"));
        a.add(legacyTable("db.table:catalog=other.public.ledger", "ledger", "other.public.ledger",
                "db.table:ledger"));
        return new Fixture(a, List.of());
    }

    /** A hot table read by {@code readerCount} statements (paging/cursor boundary). */
    public static Fixture hotTable(int readerCount) {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.events", "db.table", "events", "public.events",
                "src/main/resources/schema.sql", 1, Map.of()));
        for (int i = 0; i < readerCount; i++) {
            String stmtId = String.format("mybatis.statement:EventMapper.select%03d", i);
            a.add(art(stmtId, "mybatis.statement", "select" + i, "com.x.EventMapper.select" + i,
                    "src/main/resources/EventMapper.xml", 3 + i, Map.of()));
            l.add(link("db.table:public.events", stmtId, "table.read_by", Confidence.INFERRED, "sql-schema"));
        }
        return new Fixture(a, l);
    }

    // --------------------------------------------------------------------- builders

    private static Artifact legacyTable(String id, String name, String qualifiedName, String legacyId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("legacyId", legacyId);
        return art(id, "db.table", name, qualifiedName, "src/main/resources/schema.sql", 1, fields);
    }

    /** Feature 447 (GPH-16): table orders <- entity Order <- THREE repositories (lowest id listed). */
    public static Fixture jpaThreeRepositories() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.orders", "db.table", "orders", "public.orders",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("jpa.entity:Order", "jpa.entity", "Order", "com.x.Order", "src/main/java/com/x/Order.java", 3,
                Map.of()));
        l.add(link("jpa.entity:Order", "db.table:public.orders", "maps_to", Confidence.EXACT, "jpa-hibernate"));
        for (String repo : List.of("OrderZRepository", "OrderRepository", "OrderSearchRepository")) {
            a.add(art("springdata.repository:" + repo, "springdata.repository", repo, "com.x." + repo,
                    "src/main/java/com/x/" + repo + ".java", 4, Map.of()));
            l.add(link("springdata.repository:" + repo, "jpa.entity:Order", "repository_for_entity",
                    Confidence.EXACT, "spring-data-jpa"));
        }
        return new Fixture(a, l);
    }

    /** Feature 447: statement UserMapper.selectById implemented by TWO types (interface + impl class). */
    public static Fixture myBatisTwoMapperTypes() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.users", "db.table", "users", "public.users",
                "src/main/resources/schema.sql", 1, Map.of()));
        addStatementWithTypes(a, l, "db.table:public.users", "UserMapper.selectById", "table.read_by",
                "UserMapper", "UserMapperImpl");
        return new Fixture(a, l);
    }

    /** Feature 447: both idioms with omissions on one table (1 mapper type, 2 repositories omitted). */
    public static Fixture secondaryAssociationsCombined() {
        Fixture jpa = jpaThreeRepositories();
        List<Artifact> a = new ArrayList<>(jpa.artifacts());
        List<Link> l = new ArrayList<>(jpa.links());
        addStatementWithTypes(a, l, "db.table:public.orders", "OrderMapper.selectById", "table.read_by",
                "OrderMapper", "OrderMapperImpl");
        return new Fixture(a, l);
    }

    /** Feature 447: ONE statement that both reads and writes the table, implemented by two types. */
    public static Fixture readAndWriteStatementTwoTypes() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.ledger", "db.table", "ledger", "public.ledger",
                "src/main/resources/schema.sql", 1, Map.of()));
        addStatementWithTypes(a, l, "db.table:public.ledger", "LedgerMapper.upsert", "table.read_by",
                "LedgerMapper", "LedgerMapperImpl");
        l.add(link("db.table:public.ledger", "mybatis.statement:LedgerMapper.upsert", "table.written_by",
                Confidence.INFERRED, "sql-schema"));
        return new Fixture(a, l);
    }

    /**
     * Feature 447 diff-gate fold: {@link #entityWithoutRepositoryAndForeignLink()} plus ONE real repository,
     * so a count (or selection) that ignored the link type would see two sources, not one. The foreign
     * {@code calls} source id sorts BEFORE the repository, so a type-blind selection would pick it.
     */
    public static Fixture entityWithRepositoryAndForeignLink() {
        Fixture base = entityWithoutRepositoryAndForeignLink();
        List<Artifact> a = new ArrayList<>(base.artifacts());
        List<Link> l = new ArrayList<>(base.links());
        a.add(art("springdata.repository:AuditRepository", "springdata.repository", "AuditRepository",
                "com.x.AuditRepository", "src/main/java/com/x/AuditRepository.java", 5, Map.of()));
        l.add(link("springdata.repository:AuditRepository", "jpa.entity:Audit", "repository_for_entity",
                Confidence.EXACT, "spring-data-jpa"));
        return new Fixture(a, l);
    }

    /** Feature 447: an entity with no repository, plus an unrelated {@code calls} link INTO the entity. */
    public static Fixture entityWithoutRepositoryAndForeignLink() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.audit", "db.table", "audit", "public.audit",
                "src/main/resources/schema.sql", 1, Map.of()));
        a.add(art("jpa.entity:Audit", "jpa.entity", "Audit", "com.x.Audit", "src/main/java/com/x/Audit.java", 3,
                Map.of()));
        a.add(art("java.method:AuditService.touch", "java.method", "touch", "com.x.AuditService.touch",
                "src/main/java/com/x/AuditService.java", 7, Map.of()));
        l.add(link("jpa.entity:Audit", "db.table:public.audit", "maps_to", Confidence.EXACT, "jpa-hibernate"));
        l.add(link("java.method:AuditService.touch", "jpa.entity:Audit", "calls", Confidence.EXACT, "java"));
        return new Fixture(a, l);
    }

    /** Feature 447: the patient table with the SAME repository linked to the entity twice (distinct link ids). */
    public static Fixture duplicateRepositoryLink() {
        Fixture base = jpaOnly();
        List<Link> l = new ArrayList<>(base.links());
        Link original = l.stream().filter(x -> "repository_for_entity".equals(x.type())).findFirst().orElseThrow();
        l.add(new Link(original.id() + "|duplicate", original.sourceId(), original.targetId(), original.type(),
                original.confidence(), original.reason(), original.fields(), original.producer(),
                original.generationId(), original.evidence()));
        return new Fixture(base.artifacts(), l);
    }

    /** Feature 524: the number of methods {@link #wideHandler()}'s handler calls directly. */
    public static final int WIDE_DIRECT_CALLS = 26;

    /**
     * Feature 524 — a Spring {@code /wide/{id}} handler whose forward walk accepts more {@code calls} links than one
     * {@code explainFlow} page (20). The handler calls {@code Wide.m01..m26} directly; {@code m26} calls {@code m27}
     * (hop distance 2); {@code m25} reads table {@code public.ledger}. One test covers the handler. Before 524 the
     * trace served only the first 20 accepted links, so {@code m21..m27} and the {@code ledger} hop were never served.
     */
    public static Fixture wideHandler() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        String handler = "java.method:WideController.get";
        a.add(art("spring.endpoint:WideController.get", "spring.endpoint", "GET /wide/{id}",
                "com.x.WideController#get", "src/main/java/com/x/WideController.java", 10,
                Map.of("urlPatterns", List.of("/wide/{id}"), "httpMethods", List.of("GET"))));
        a.add(art(handler, "java.method", "get", "com.x.WideController#get",
                "src/main/java/com/x/WideController.java", 11, Map.of()));
        l.add(link("spring.endpoint:WideController.get", handler, "spring.endpoint.handled_by", Confidence.EXACT,
                "spring-mvc"));
        for (int i = 1; i <= WIDE_DIRECT_CALLS + 1; i++) {
            String name = String.format("m%02d", i);
            a.add(art(wideMethod(i), "java.method", name, "com.x.Wide#" + name, "src/main/java/com/x/Wide.java",
                    10 + i, Map.of()));
        }
        for (int i = 1; i <= WIDE_DIRECT_CALLS; i++) {
            l.add(link(handler, wideMethod(i), "calls", Confidence.EXACT, "java-calls"));
        }
        l.add(link(wideMethod(WIDE_DIRECT_CALLS), wideMethod(WIDE_DIRECT_CALLS + 1), "calls", Confidence.EXACT,
                "java-calls"));
        a.add(art("db.table:public.ledger", "db.table", "ledger", "public.ledger", "src/main/resources/schema.sql", 4,
                Map.of()));
        l.add(link(wideMethod(25), "db.table:public.ledger", "reads", Confidence.INFERRED, "jdbc"));
        a.add(art("test.junit.method:WideControllerTest.getWorks", "test.junit.method", "getWorks",
                "com.x.WideControllerTest#getWorks", "src/test/java/com/x/WideControllerTest.java", 20, Map.of()));
        l.add(link("test.junit.method:WideControllerTest.getWorks", handler, "tests", Confidence.EXACT, "junit"));
        return new Fixture(a, l);
    }

    /** Feature 524: the artifact id of {@link #wideHandler()}'s method {@code m<i>}. */
    public static String wideMethod(int i) {
        return String.format("java.method:Wide.m%02d", i);
    }

    /**
     * Feature 524 — a Spring {@code /narrow} handler calling three methods. Its walk fits one 20-link flow page, but
     * the flow's own byte measure of three steps passes a small {@code maxResponseSize}, so before 524 the trace
     * served fewer than three calls with no signal.
     */
    public static Fixture narrowHandler() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        String handler = "java.method:NarrowController.get";
        a.add(art("spring.endpoint:NarrowController.get", "spring.endpoint", "GET /narrow", "com.x.NarrowController#get",
                "src/main/java/com/x/NarrowController.java", 8,
                Map.of("urlPatterns", List.of("/narrow"), "httpMethods", List.of("GET"))));
        a.add(art(handler, "java.method", "get", "com.x.NarrowController#get",
                "src/main/java/com/x/NarrowController.java", 9, Map.of()));
        l.add(link("spring.endpoint:NarrowController.get", handler, "spring.endpoint.handled_by", Confidence.EXACT,
                "spring-mvc"));
        for (String name : List.of("alpha", "beta", "gamma")) {
            String id = "java.method:Narrow." + name;
            a.add(art(id, "java.method", name, "com.x.Narrow#" + name, "src/main/java/com/x/Narrow.java", 3,
                    Map.of()));
            l.add(link(handler, id, "calls", Confidence.EXACT, "java-calls"));
        }
        return new Fixture(a, l);
    }

    private static void addStatementWithTypes(List<Artifact> a, List<Link> l, String tableId, String statement,
                                              String accessLink, String interfaceName, String className) {
        String statementId = "mybatis.statement:" + statement;
        a.add(art(statementId, "mybatis.statement", statement.substring(statement.indexOf('.') + 1),
                "com.x." + statement, "src/main/resources/" + interfaceName + ".xml", 3, Map.of()));
        a.add(art("java.interface:" + interfaceName, "java.interface", interfaceName, "com.x." + interfaceName,
                "src/main/java/com/x/" + interfaceName + ".java", 5, Map.of()));
        a.add(art("java.class:" + className, "java.class", className, "com.x." + className,
                "src/main/java/com/x/" + className + ".java", 6, Map.of()));
        l.add(link(tableId, statementId, accessLink, Confidence.INFERRED, "sql-schema"));
        l.add(link("java.interface:" + interfaceName, statementId, "class.implements_statement", Confidence.EXACT,
                "mybatis"));
        l.add(link("java.class:" + className, statementId, "class.implements_statement", Confidence.EXACT,
                "mybatis"));
    }

    public static Artifact art(String id, String kind, String name, String qualifiedName,
                               String sourcePath, int line, Map<String, Object> fields) {
        Evidence evidence = new Evidence("trace-fixture", sourcePath, line, line, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourcePath + ":L" + line, fields, "trace-fixture",
                "fixture-generation", List.of(evidence));
    }

    public static Link link(String sourceId, String targetId, String type, Confidence confidence,
                            String producer) {
        Evidence evidence = new Evidence(producer, linkSourcePath(sourceId), 1, 1, type, "fixture " + type,
                confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, Map.of(), producer, "fixture-generation", List.of(evidence));
    }

    private static String linkSourcePath(String sourceId) {
        int colon = sourceId.indexOf(':');
        return "src/links/" + (colon < 0 ? sourceId : sourceId.substring(colon + 1)) + ".txt";
    }
}
