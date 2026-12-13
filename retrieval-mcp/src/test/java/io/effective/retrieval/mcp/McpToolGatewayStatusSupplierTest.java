package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 316 (FR-008): the gateway's connect-time status seam. Absent, null-returning and
 * throwing suppliers must all be indistinguishable to {@code initialize} — each renders the honest
 * "unavailable" class rather than failing the connect or fabricating a state.
 */
class McpToolGatewayStatusSupplierTest {

    @Test
    void an_unwired_gateway_reports_no_status() {
        assertThat(new McpToolGateway().statusOrNull()).isNull();
    }

    @Test
    void a_null_returning_supplier_reports_no_status() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> null);

        assertThat(gateway.statusOrNull()).isNull();
    }

    @Test
    void a_throwing_supplier_is_swallowed_rather_than_propagated() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> {
            throw new IllegalStateException("manifest read failed");
        });

        assertThat(gateway.statusOrNull()).isNull();
    }

    @Test
    void all_three_degrade_paths_render_the_same_instructions() {
        // The honesty class is what matters, not which of the three gaps occurred: an agent cannot
        // act differently on "no supplier" than on "supplier threw", so promising a distinction
        // would be a distinction without a difference.
        McpToolGateway absent = new McpToolGateway();
        McpToolGateway returnsNull = new McpToolGateway();
        returnsNull.installStatusSupplier(() -> null);
        McpToolGateway throwing = new McpToolGateway();
        throwing.installStatusSupplier(() -> {
            throw new IllegalStateException("boom");
        });

        String a = AgentInstructions.text(absent.statusOrNull());
        String b = AgentInstructions.text(returnsNull.statusOrNull());
        String c = AgentInstructions.text(throwing.statusOrNull());

        assertThat(a).isEqualTo(b).isEqualTo(c);
        assertThat(a).contains(AgentInstructions.UNAVAILABLE_LINE);
    }

    @Test
    void a_working_supplier_is_read_on_every_call_so_state_is_not_frozen_at_wiring_time() {
        // The supplier is invoked per connect rather than sampled once, so a server that is
        // indexed after startup does not keep telling agents it is empty.
        AtomicInteger calls = new AtomicInteger();
        McpToolGateway gateway = new McpToolGateway();
        gateway.installStatusSupplier(() -> {
            calls.incrementAndGet();
            return RetrievalStatus.async("SUCCEEDED", "/srv/demo", null, null, null, "FRESH",
                    null, null, null, 0, 0L, List.of(), null);
        });

        gateway.statusOrNull();
        gateway.statusOrNull();

        assertThat(calls.get()).isEqualTo(2);
    }
}
