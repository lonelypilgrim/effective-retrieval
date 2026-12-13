package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginFailureIsolationTest {
    @Test
    void missingDependencyFailsOnlyAffectedPlugin() {
        PluginDescriptor broken = new PluginDescriptor("struts", "0.1.0",
                List.of(new PluginDependency("PLUGIN", "java-source", "[0.1,1.0)", false, "fail")), List.of(),
                List.of("struts.action"), List.of("struts.dispatches"), List.of(), List.of(), List.of(), List.of());
        PluginDescriptor healthy = new PluginDescriptor("sql-schema", "0.1.0", List.of(), List.of(),
                List.of("db.table"), List.of("db.reads"), List.of(), List.of(), List.of(), List.of());

        assertThat(new PluginLifecycleService().evaluate(List.of(broken, healthy)))
                .extracting(record -> record.pluginId() + ":" + record.state())
                .containsExactly("struts:" + PluginLifecycleState.FAILED,
                        "sql-schema:" + PluginLifecycleState.DOCUMENTATION_REGISTERED);
    }
}
