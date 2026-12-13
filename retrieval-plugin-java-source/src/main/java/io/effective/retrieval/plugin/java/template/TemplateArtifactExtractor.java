package io.effective.retrieval.plugin.java.template;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class TemplateArtifactExtractor {
    public List<Artifact> extract(Path projectRoot) {
        try (var stream = Files.walk(projectRoot)) {
            return stream.filter(path -> path.toString().endsWith(".jsp") || path.toString().endsWith(".ftl"))
                    .map(path -> artifact(projectRoot, path))
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Artifact artifact(Path root, Path file) {
        try {
            String text = Files.readString(file);
            String relative = root.relativize(file).toString();
            // Feature 338: the leading 1 is a whole-file placeholder — the fact is "this file is a
            // template", which no line localises. The path is real, nothing finer is.
            Evidence evidence = new Evidence("java-source", relative, 1, null, file.getFileName().toString(),
                    "template file", Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
            return new Artifact("template.view:" + relative, "template.view", "root", file.getFileName().toString(),
                    relative, "Template " + file.getFileName(), text, relative,
                    Map.of("templatePath", relative), "java-source", "artifacts-1", List.of(evidence));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
