package contract;

import io.effective.retrieval.mcp.tools.QualityReportTool;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QualityMcpContractTest {
    @Test
    void exposesBoundedQualityReportTool() {
        QualityReportTool tool = new QualityReportTool();

        assertThat(tool.name()).isEqualTo("quality_report");
        assertThat(tool.maxResponseSize()).isEqualTo(32768);
    }
}
