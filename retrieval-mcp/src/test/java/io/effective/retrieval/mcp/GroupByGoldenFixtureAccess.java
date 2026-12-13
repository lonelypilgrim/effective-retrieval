package io.effective.retrieval.mcp;

import java.util.Map;

/** Feature 407: the {@code tools} package's door into {@link GroupByGoldenFixture} (package-private by design). */
public final class GroupByGoldenFixtureAccess {

    private GroupByGoldenFixtureAccess() {
    }

    public static String query() {
        return GroupByGoldenFixture.QUERY;
    }

    public static Object invoke(String tool, Map<String, Object> request) throws Exception {
        return GroupByGoldenFixture.shared().invoke(tool, request);
    }
}
