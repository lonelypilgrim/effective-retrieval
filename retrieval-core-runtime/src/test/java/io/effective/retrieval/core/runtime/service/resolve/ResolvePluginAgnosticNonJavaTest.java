package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T034, SC-005) — plugin-agnostic non-Java fixture. */
class ResolvePluginAgnosticNonJavaTest {

    @TempDir
    Path projectRoot;

    @Test
    void demoWidgetKindsResolveWithoutJavaKindList() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.demoWidget("demo.widget:com.app.Widget", "Widget", "com.app.Widget"),
                ResolveSymbolTestFixtures.demoWidgetAction("demo.widget_action:com.app.Widget#click",
                        "click", "com.app.Widget#click", "com.app.Widget")));
        var type = service.resolveSymbol(new ResolveSymbolRequest("Widget", null, null));
        assertThat(type.unique().kind()).isEqualTo("demo.widget");
        var member = service.resolveSymbol(new ResolveSymbolRequest("Widget#click", null, null));
        assertThat(member.unique().kind()).isEqualTo("demo.widget_action");
    }
}
