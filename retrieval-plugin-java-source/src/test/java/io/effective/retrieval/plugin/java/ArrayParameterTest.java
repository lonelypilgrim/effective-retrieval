package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.effective.retrieval.core.api.model.ArtifactIds;

class ArrayParameterTest {
    private List<String> resolve(String arg) {
        String source="package p;\nimport q.Row;\nclass Run {\n void run("+arg+" value) {}\n}";
        var unit=JavaDeclarationAnchor.parse(source);
        var param=unit.getClassByName("Run").orElseThrow().getMethods().getFirst().getParameter(0);
        var id=ArtifactIds.javaMethod("p.Run","run",List.of(JavaDeclarationArtifactFactory.parameterTypeForSignature(param)));
        var fixture=new JavaInvocationTest();
        var method=fixture.method(id,"run","java-source","artifacts-1",List.of(fixture.evidence(4,4,"run")));
        assertThat(new JavaInvocation().methodLine(method,source)).isEqualTo(4);
        return ServiceMembers.inspect(method,source,k->false).map(m->m.signature()).orElse(List.of());
    }
    @Test void exactRankAndOrdinaryTypes() {
        assertThat(resolve("Row")).containsExactly("q.Row");
        assertThat(resolve("Row[][]")).containsExactly("q.Row[][]");
        assertThat(resolve("long[]")).containsExactly("long[]");
        assertThat(resolve("String[]")).containsExactly("java.lang.String[]");
        String limit="int"+"[]".repeat(255);
        assertThat(resolve(limit)).containsExactly(limit);
        assertThat(resolve(limit+"[]")).isEmpty();
    }
    @Test void unsupportedLeavesAndDimensions() {
        for (String type:List.of("Row...","Row[]...","Row<String>[]","q.Row[]","Unknown[]","Row @Note []","Row[] @Note []"))
            assertThat(resolve(type)).as(type).isEmpty();
    }
}
