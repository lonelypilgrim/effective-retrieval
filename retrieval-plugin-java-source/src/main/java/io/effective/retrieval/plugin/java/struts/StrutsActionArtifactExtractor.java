package io.effective.retrieval.plugin.java.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public class StrutsActionArtifactExtractor {
    private static final Pattern ACTION = Pattern.compile("<action\\s+[^>]*path=\"([^\"]+)\"[^>]*type=\"([^\"]+)\"");

    public List<Artifact> extract(Path projectRoot) {
        List<Artifact> artifacts = new ArrayList<>();
        try (var stream = Files.walk(projectRoot)) {
            stream.filter(path -> path.getFileName().toString().contains("struts"))
                    .filter(path -> path.toString().endsWith(".xml"))
                    .forEach(path -> read(projectRoot, path, artifacts));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return artifacts;
    }

    private void read(Path root, Path file, List<Artifact> artifacts) {
        try {
            String xml = Files.readString(file);
            var matcher = ACTION.matcher(xml);
            while (matcher.find()) {
                String path = matcher.group(1);
                String type = matcher.group(2);
                // Feature 338: the (1, 1) pair is a whole-file placeholder — this extractor regex-scans
                // the file text and never locates the declaring line. The path is real, nothing finer is.
                Evidence evidence = new Evidence("java-source", root.relativize(file).toString(), 1, 1,
                        path, "Struts action declaration", Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
                artifacts.add(new Artifact("struts.action:" + path, "struts.action", "root", path, type,
                        "Struts action " + path, xml, root.relativize(file).toString(),
                        Map.of("type", type), "java-source", "artifacts-1", List.of(evidence)));
            }
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
