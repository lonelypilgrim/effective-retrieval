package contract;

import io.effective.retrieval.cli.commands.SearchCommand;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentNavigationSurfaceParityTest {
    @Test
    void cliSearchCommandCarriesSameBoundsAsMcpSearchSchema() {
        SearchCommand command = new SearchCommand("Order", "java.class", "orders", 0.25,
                20, 32768, 8, 8, 200, true, Set.of("java.calls"), Set.of("spring.bean"));

        assertThat(command.maxResults()).isEqualTo(20);
        assertThat(command.maxResponseSize()).isEqualTo(32768);
        assertThat(command.minScore()).isEqualTo(0.25);
        assertThat(command.intermediateKinds()).containsExactly("spring.bean");
    }
}
