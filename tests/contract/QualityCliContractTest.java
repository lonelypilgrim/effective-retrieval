package contract;

import io.effective.retrieval.cli.commands.QualityCommand;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QualityCliContractTest {
    @Test
    void defaultsProjectRootAndRequiresExplicitBaseWhenNotProvided() {
        QualityCommand command = new QualityCommand(" ", null, true);

        assertThat(command.projectRoot()).isEqualTo(".");
        assertThat(command.baseRef()).isEqualTo("explicit-base-required");
        assertThat(command.json()).isTrue();
    }
}
