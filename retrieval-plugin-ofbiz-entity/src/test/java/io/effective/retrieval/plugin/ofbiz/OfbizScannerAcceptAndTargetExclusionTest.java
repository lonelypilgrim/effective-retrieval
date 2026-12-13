package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.plugin.ofbiz.OfbizDelegatorScanner.ResolvedCall;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — the scanner's file-walk gating: a {@code .java} file under {@code /target/} is excluded, and
 * the accept predicate filters out rejected source files before parsing.
 */
class OfbizScannerAcceptAndTargetExclusionTest {

    @TempDir
    Path projectRoot;

    @Test
    void javaFilesUnderTargetAreExcludedFromTheScan() {
        OfbizFixture.at(projectRoot)
                .write("target/generated-sources/Gen.java", """
                        package gen;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Gen {
                            Delegator delegator;
                            Object run() { return delegator.findOne("Party", false); }
                        }
                        """);
        List<ResolvedCall> calls = OfbizDelegatorScanner.scan(projectRoot, p -> true);
        assertThat(calls).isEmpty();
    }

    @Test
    void acceptPredicateRejectionSkipsTheSourceFile() {
        OfbizFixture.at(projectRoot)
                .writeJava("DelegatorReads");
        // A predicate that rejects everything → nothing scanned.
        List<ResolvedCall> rejected = OfbizDelegatorScanner.scan(projectRoot, p -> false);
        assertThat(rejected).isEmpty();

        // The same corpus with accept-all → the findOne call is found.
        List<ResolvedCall> accepted = OfbizDelegatorScanner.scan(projectRoot, p -> true);
        assertThat(accepted).hasSize(1);
        assertThat(accepted.getFirst().entityName()).isEqualTo("Party");
        assertThat(accepted.getFirst().linkType()).isEqualTo("reads");
        assertThat(accepted.getFirst().isLiteral()).isTrue();
    }
}
