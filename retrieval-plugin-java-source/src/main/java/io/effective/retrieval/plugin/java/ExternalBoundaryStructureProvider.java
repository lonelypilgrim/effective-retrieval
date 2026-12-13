package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.List;
import java.util.Set;

/**
 * Feature 348 (ROADMAP #185) - a boundary record has NO structure, and saying so is the point.
 *
 * <p>Without this provider the structure surface falls back to the generic renderer, which projects
 * an artifact's field map into a section titled <b>Fields</b>. For a type this repository does not
 * declare that is a structural claim, and a false one: an agent reading
 * {@code describe_artifact_structure} on an external interface would be shown
 * {@code Fields: architecturalRole = role.unknown} and could reasonably take it for a declared
 * member. The record asserts a <b>reference</b>, never a declaration, so the honest answer is no
 * sections at all - the relationships and the reference evidence are the whole of what it can say.
 *
 * <p>Returning an empty list is deliberate rather than lazy: the service falls back to the generic
 * renderer only when NO provider is registered for the kind, so registering one that produces
 * nothing is exactly how a kind opts out of a claim it cannot support.
 */
public final class ExternalBoundaryStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "java-source";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of(JavaExternalBoundaryFields.KIND);
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        return List.of();
    }
}
