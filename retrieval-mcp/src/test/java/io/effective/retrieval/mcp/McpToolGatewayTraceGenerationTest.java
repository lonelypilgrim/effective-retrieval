package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 442 (FR-004, FR-005): how the trace generation is chosen.
 *
 * <ul>
 *   <li>A bound binding's served generation wins, even when it is null.
 *   <li>The connect-time cache is used only while nothing is bound, or while no source is installed.
 *   <li>A failing source reads as "no source".
 * </ul>
 * In every row the status supplier is never invoked.
 */
class McpToolGatewayTraceGenerationTest {

    private static McpToolGateway gatewayObserving(String connectGeneration, AtomicInteger probes) {
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> {
            probes.incrementAndGet();
            return new RetrievalStatus(connectGeneration, connectGeneration, "FRESH", List.of());
        });
        gateway.statusOrNull(); // what initialize does, once
        probes.set(0);
        return gateway;
    }

    @Test
    void withNoSourceTheTraceKeepsTodaysConnectTimeLabel() {
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayObserving("g-connect", probes);

        assertThat(gateway.traceGenerationOrNull()).isEqualTo("g-connect");
        assertThat(probes).hasValue(0);
    }

    @Test
    void whileUnboundTheConnectTimeLabelIsTheFallback() {
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayObserving("g-connect", probes);
        gateway.installServedGenerationSource(() -> McpToolGateway.ServedGeneration.UNBOUND);

        assertThat(gateway.traceGenerationOrNull()).isEqualTo("g-connect");
        assertThat(probes).hasValue(0);
    }

    @Test
    void aBoundBindingWinsEvenWhenItHasServedNothing() {
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayObserving("g-connect", probes);

        gateway.installServedGenerationSource(() -> new McpToolGateway.ServedGeneration(true, "g-served"));
        assertThat(gateway.traceGenerationOrNull()).isEqualTo("g-served");

        gateway.installServedGenerationSource(() -> new McpToolGateway.ServedGeneration(true, null));
        assertThat(gateway.traceGenerationOrNull())
                .as("bound but unserved: never another binding's connect-time label").isNull();
        assertThat(probes).hasValue(0);
    }

    @Test
    void aFailingSourceReadsAsNoSourceAndNeverThrows() {
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = gatewayObserving("g-connect", probes);
        gateway.installServedGenerationSource(() -> {
            throw new IllegalStateException("source failed");
        });

        assertThat(gateway.traceGenerationOrNull()).isEqualTo("g-connect");
        gateway.installServedGenerationSource(() -> null);
        assertThat(gateway.traceGenerationOrNull()).isEqualTo("g-connect");
        assertThat(probes).hasValue(0);
    }

    @Test
    void withNothingObservedAndNothingBoundTheLabelIsNull() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.installServedGenerationSource(() -> McpToolGateway.ServedGeneration.UNBOUND);

        assertThat(gateway.traceGenerationOrNull()).isNull();
    }
}
