package golden;

import fixtures.SampleEnterpriseSmokeFixtures;
import fixtures.SampleEnterpriseSmokeFixtures.SampleEvidenceRef;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SampleEnterpriseRouteToTableSmokeTest {
    @Test
    void routeToTableGraphPathAndStepPlanAreGolden() {
        // setup
        var check = SampleEnterpriseSmokeFixtures.routeToTableCheck();

        // action
        var path = check.graphPath();
        var steps = SampleEnterpriseSmokeFixtures.routeToTableGuidedSteps();

        // verification
        assertThat(path).containsExactly("java.method:com.example.orders.OrderRoute#getOrder",
                "java.class:com.example.orders.OrderService",
                "java.class:com.example.orders.OrderDao",
                "mybatis.statement:com.example.orders.OrderMapper.selectOrder",
                "java.class:com.example.orders.OrderEntity",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
        assertThat(steps).containsExactly("route.find_handler", "java.follow_service_dao", "persistence.resolve_table");
        assertThat(steps.size() <= 3).isEqualTo(true);
    }

    @Test
    void routeToTableEvidenceLineRangesAreGolden() {
        // setup
        var evidence = SampleEnterpriseSmokeFixtures.routeToTableCheck().evidence();

        // action
        var rendered = evidence.stream()
                .map(SampleEnterpriseRouteToTableSmokeTest::render)
                .toList();

        // verification
        assertThat(rendered).containsExactly(
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java:L3-L8",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderService.java:L3-L12",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderDao.java:L3-L5",
                "samples/sample-enterprise-app/src/main/resources/mappers/OrderMapper.xml:L3-L4",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderEntity.java:L3-L4",
                "samples/sample-enterprise-app/db/schema.sql:L1-L4");
    }

    @Test
    void dynamicSqlSmokeCheckDoesNotFabricateATablePath() {
        // setup
        var dynamic = SampleEnterpriseSmokeFixtures.dynamicSqlCheck();

        // action
        var graphPath = dynamic.graphPath();

        // verification
        assertThat(graphPath).containsExactly("mybatis.statement:com.example.orders.DynamicOrderMapper.selectDynamic");
        assertThat(graphPath).noneMatch(artifactId -> artifactId.startsWith("db.table:"));
        assertThat(dynamic.observed()).containsEntry("targetEmitted", false);
    }

    private static String render(SampleEvidenceRef evidence) {
        return evidence.sourcePath() + ":L" + evidence.startLine() + "-L" + evidence.endLine();
    }
}
