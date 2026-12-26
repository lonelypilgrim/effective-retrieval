package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class ReceiverResolutionTest {
    private static final String SOURCE="""
        package p;
        class Run {
            void run(Api arg) {
                api.pay();
            }
            private Api api;
            record Request(String name) {}
        }
        """;
    private final JavaInvocationTest fixture=new JavaInvocationTest();
    private final JavaSourceRetrievalPlugin plugin=new JavaSourceRetrievalPlugin();
    private final Predicate<String> exists="java.class:p.Api"::equals;

    @Test void onlyReceiverModeMayUseTheRecordException() {
        var method=fixture.method("java.method:p.Run#run(Api)","run","java-source","artifacts-1",
                List.of(fixture.evidence(3,5,"run")));
        var uses=plugin.receiverUses(method,SOURCE,exists);
        assertThat(uses).hasSize(1);
        var use=uses.getFirst();
        assertThat(use.type()).isEqualTo("p.Api");
        assertThat(use.field()).isEqualTo("api");
        assertThat(use.operation()).isEqualTo("pay");
        assertThat(use.line()).isEqualTo(4);
        assertThat(use.column()).isEqualTo(13);
        assertThat(use.ambiguous()).isFalse();
        assertThat(plugin.inspect(method,SOURCE,exists)).isEmpty();
        var unit=JavaDeclarationAnchor.parse(SOURCE);
        var owner=unit.getClassByName("Run").orElseThrow();
        var binding=new GenericBinding(owner,new ServiceMembers(unit,exists));
        assertThat(binding.names().resolveName("Api")).isNull();
        assertThat(binding.names().resolve(owner.getMethods().getFirst().getParameter(0).getType())).isNull();
        assertThat(plugin.receiverUses(method,SOURCE,k->false)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE,k->k.endsWith(":p.Api"))).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("Request","Api"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("Request","api"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("Run {","Run<Api> {"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("api.pay();","record R() {} api.pay();"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("Request(String name) {}","Request() {record R() {}}"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("package p;","package p; import p.Api;"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("package p;","package p; import q.*;"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("Api arg","Api api"),exists)).isEmpty();
        assertThat(plugin.receiverUses(method,SOURCE.replace("api.pay();","api.pay(); api.pay();"),exists))
                .hasSize(2).allMatch(u->u.ambiguous());
    }
}
