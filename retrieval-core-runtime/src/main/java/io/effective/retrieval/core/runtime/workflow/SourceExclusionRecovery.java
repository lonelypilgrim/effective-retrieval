package io.effective.retrieval.core.runtime.workflow;

import java.util.List;

/**
 * Feature 317 (FR-007): the per-{@code ruleKind} recovery wording for
 * {@code source.excluded_by_rule}.
 *
 * <p>One diagnostic code, four causes, and <b>one remediation string would be wrong</b>. Three of
 * the kinds are fixed by an operator editing the profile; {@code secret_skip} is not — no profile
 * key disables the built-in content-safety predicate, so telling an operator to "adjust
 * include/exclude" would send them to a setting that cannot change the outcome. That mis-direction
 * is the specific defect this class exists to prevent, and {@link #recommendedAction(String)} is the
 * single place the four strings live so a caller cannot pick the wrong one by accident.
 *
 * <p>The {@code secret_skip} wording deliberately does not describe how to bypass the rule.
 *
 * @since 317
 */
public final class SourceExclusionRecovery {

    private static final String PROFILE_EXCLUDE_ACTION =
            "Remove or narrow the matching profile exclude pattern, then re-index the project.";
    private static final String GENERATED_DIR_ACTION =
            "The default generated-directory excludes are active because the profile declares neither "
                    + "include nor exclude. Declare an explicit include or exclude in retrieval-profile.yml "
                    + "to take over selection, then re-index the project.";
    private static final String INCLUDE_MISS_ACTION =
            "Widen the profile include list so it admits this path, then re-index the project.";
    private static final String SECRET_SKIP_ACTION =
            "This path is withheld by a built-in content-safety rule, not by project configuration. "
                    + "Search a different path.";

    private SourceExclusionRecovery() {
    }

    /**
     * The recommended action for a {@code ruleKind} from the closed FR-004 set.
     *
     * <p>An unrecognized kind falls back to the {@code secret_skip} wording rather than to a
     * profile-edit instruction. That direction is chosen on purpose: the fallback must never invite
     * an operator to edit configuration on the strength of a rule this method does not understand.
     */
    public static String recommendedAction(String ruleKind) {
        return switch (ruleKind == null ? "" : ruleKind) {
            case "profile_exclude" -> PROFILE_EXCLUDE_ACTION;
            case "generated_dir_exclude" -> GENERATED_DIR_ACTION;
            case "include_miss" -> INCLUDE_MISS_ACTION;
            default -> SECRET_SKIP_ACTION;
        };
    }

    /** The closed set this class maps, for the FR-007 drift guard. */
    public static List<String> mappedRuleKinds() {
        return List.of("secret_skip", "profile_exclude", "generated_dir_exclude", "include_miss");
    }

    /** True iff {@code action} is one of the three profile-edit instructions. */
    public static boolean isProfileEditAction(String action) {
        return PROFILE_EXCLUDE_ACTION.equals(action)
                || GENERATED_DIR_ACTION.equals(action)
                || INCLUDE_MISS_ACTION.equals(action);
    }
}
