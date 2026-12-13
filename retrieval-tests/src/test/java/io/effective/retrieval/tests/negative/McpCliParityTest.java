package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskWeights;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T037, SC-003/Q4/R9 + C-1/C-2) — cross-SURFACE parity for an IDENTICAL method subject id, driven
 * through BOTH REAL service paths under a NON-DEFAULT profile that DISABLES one rule:
 * <ul>
 *   <li>{@link FixContextReadModel} (the {@code assemble_fix_context} core) → a {@code NegativeConstraintsBlock}, and</li>
 *   <li>{@link ArtifactStructureService} (the {@code describe_artifact_structure} core) → a
 *       {@link NegativeConstraintsView},</li>
 * </ul>
 * asserting the two produce IDENTICAL constraint sets BY FIELD EQUALITY (code/severity/confidence/reason +
 * every evidence row), NOT substring matching.
 *
 * <p>This is the regression guard for C-1: before C-1, {@code ArtifactStructureService} hard-coded
 * {@code NegativeConstraintsConfig.DEFAULT} and IGNORED the loaded profile, so the disabled rule still appeared
 * on the describe surface while {@code FixContextService} suppressed it — the two field sets DIVERGED and this
 * test FAILED. After C-1 (the config is threaded into describe), both surfaces suppress the disabled rule and
 * the field sets MATCH.
 */
class McpCliParityTest {

    private static final String MAPPER = "java.class:com.acme.UserMapper";
    private static final String METHOD = "java.method:com.acme.UserMapper.selectActiveUsers";
    private static final String STATEMENT = "mybatis.statement:com.acme.UserMapper.selectActiveUsers";
    private static final String XML_BEAN = "spring.bean:userMapper";

    /** A field-equal constraint projection (kind-agnostic across Block/View) for set comparison. */
    private record ConstraintShape(String code, String severity, String confidence, String reason,
                                   List<String> evidenceIds) {
    }

    private static GraphSnapshot snapshot() {
        return NegativeRuleFixtures.builder()
                .artifact(MAPPER, "java.class", "UserMapper", "UserMapper.java", 1)
                .artifact(METHOD, "java.method", "selectActiveUsers", "UserMapper.java", 12)
                .artifact(STATEMENT, "mybatis.statement", "selectActiveUsers", "mappers/UserMapper.xml", 42,
                        NegativeRuleFixtures.fields("statementId", "selectActiveUsers"), Confidence.EXACT)
                .artifact(XML_BEAN, "spring.bean", "userMapper", "beans.xml", 7,
                        NegativeRuleFixtures.fields("xmlSource", "spring-xml"), Confidence.EXACT)
                .declares(MAPPER, METHOD)
                .link(MAPPER, STATEMENT, "class.implements_statement", Confidence.EXACT, "mappers/UserMapper.xml", 42)
                .link(XML_BEAN, MAPPER, "configured_as", Confidence.EXACT, "beans.xml", 7)
                .build();
    }

    /** A NON-DEFAULT profile config that DISABLES DO_NOT_RENAME (loaded exactly as the services load it). */
    private static NegativeConstraintsConfig disableRenameConfig(List<String> warnings) {
        Map<String, Object> pluginSettings = Map.of("negativeConstraints",
                Map.of("disabledRules", List.of(NegativeConstraintCodes.DO_NOT_RENAME)));
        return NegativeConstraintsConfig.fromProfile(pluginSettings, warnings::add);
    }

    private static List<ConstraintShape> fixContextShapes(GraphSnapshot snapshot,
                                                          NegativeConstraintsConfig config,
                                                          List<String> warnings) {
        FixContextPacket packet = new FixContextReadModel().assemble(snapshot, METHOD, ChangeRiskWeights.DEFAULT,
                PackingWeights.DEFAULT, new ArrayList<>(), config, warnings);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        List<ConstraintShape> shapes = new ArrayList<>();
        for (NegativeConstraint c : packet.negativeConstraints().constraints()) {
            List<String> ids = c.evidence().stream().map(ConstraintEvidence::id).toList();
            shapes.add(new ConstraintShape(c.code(), c.severity().name(), c.confidence().name(), c.reason(), ids));
        }
        return shapes;
    }

    private static List<ConstraintShape> describeShapes(GraphSnapshot snapshot,
                                                        NegativeConstraintsConfig config,
                                                        List<String> warnings) {
        ArtifactStructureService service =
                new ArtifactStructureService(new StructureProviderRegistry(List.of()));
        ArtifactStructure structure = service.describe(snapshot, StructureRequest.of(METHOD), List.of(),
                null, config, warnings);
        NegativeConstraintsView view = structure.negativeConstraints();
        assertThat(view).as("describe surface carries the negativeConstraints view on a resolved subject")
                .isNotNull();
        List<ConstraintShape> shapes = new ArrayList<>();
        for (NegativeConstraintsView.Constraint c : view.constraints()) {
            List<String> ids = c.evidence().stream().map(NegativeConstraintsView.Evidence::id).toList();
            shapes.add(new ConstraintShape(c.code(), c.severity(), c.confidence(), c.reason(), ids));
        }
        return shapes;
    }

    @Test
    void bothSurfacesProduceIdenticalConstraintSetsUnderANonDefaultProfile() {
        GraphSnapshot snapshot = snapshot();
        List<String> fixWarnings = new ArrayList<>();
        List<String> describeWarnings = new ArrayList<>();
        NegativeConstraintsConfig config = disableRenameConfig(new ArrayList<>());

        List<ConstraintShape> fixShapes = fixContextShapes(snapshot, config, fixWarnings);
        List<ConstraintShape> describeShapes = describeShapes(snapshot, config, describeWarnings);

        // The disabled rule (DO_NOT_RENAME) is suppressed on BOTH surfaces; only DO_NOT_CHANGE_SIGNATURE remains.
        assertThat(fixShapes).extracting(ConstraintShape::code)
                .containsExactly(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE)
                .doesNotContain(NegativeConstraintCodes.DO_NOT_RENAME);

        // FIELD EQUALITY (not substring): the two surfaces' constraint sets are identical, ordering included.
        assertThat(describeShapes).containsExactlyElementsOf(fixShapes);
    }

    @Test
    void withDefaultConfigBothSurfacesAgreeWithBothRules() {
        GraphSnapshot snapshot = snapshot();
        List<ConstraintShape> fixShapes =
                fixContextShapes(snapshot, NegativeConstraintsConfig.DEFAULT, new ArrayList<>());
        List<ConstraintShape> describeShapes =
                describeShapes(snapshot, NegativeConstraintsConfig.DEFAULT, new ArrayList<>());
        assertThat(fixShapes).extracting(ConstraintShape::code)
                .containsExactly(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE,
                        NegativeConstraintCodes.DO_NOT_RENAME);
        assertThat(describeShapes).containsExactlyElementsOf(fixShapes);
    }

    @Test
    void methodSubjectAndClassSubjectAreDistinctSubjectSets() {
        GraphSnapshot snapshot = snapshot();
        var methodBlock = NegativeRuleFixtures.compose(snapshot, METHOD);
        var classBlock = NegativeRuleFixtures.compose(snapshot, MAPPER);

        assertThat(methodBlock.constraints().stream().map(NegativeConstraint::code))
                .containsExactly("negative.do_not_change_signature", "negative.do_not_rename")
                .doesNotContain("negative.do_not_move_class");
        // the class subject emits the class-scoped move constraint only — never the method-scoped ones.
        assertThat(classBlock.constraints().stream().map(NegativeConstraint::code))
                .containsExactly("negative.do_not_move_class")
                .doesNotContain("negative.do_not_rename", "negative.do_not_change_signature");
    }
}
