package io.effective.retrieval.cluster.core;

import java.util.List;
import java.util.Map;

public class ClusterNameGenerator {

    public String generate(List<String> entrypointIds, Map<String, String> artifactKindIndex) {
        // Try Struts first
        for (String id : entrypointIds) {
            String kind = artifactKindIndex.getOrDefault(id, "");
            if ("struts.action".equals(kind)) {
                return nameFromStrutsId(id);
            }
        }
        // Try FTL template
        for (String id : entrypointIds) {
            String kind = artifactKindIndex.getOrDefault(id, "");
            if ("ftl.template".equals(kind)) {
                return nameFromTemplateId(id);
            }
        }
        // Try spring.bean
        for (String id : entrypointIds) {
            String kind = artifactKindIndex.getOrDefault(id, "");
            if ("spring.bean".equals(kind)) {
                return nameFromBeanId(id);
            }
        }
        // Try java.class
        for (String id : entrypointIds) {
            String kind = artifactKindIndex.getOrDefault(id, "");
            if ("java.class".equals(kind)) {
                return nameFromJavaClassId(id);
            }
        }
        // Fallback: use first entrypoint
        if (!entrypointIds.isEmpty()) {
            String id = entrypointIds.get(0);
            int colon = id.indexOf(':');
            return colon >= 0 ? id.substring(colon + 1) : id;
        }
        return "unnamed-cluster";
    }

    private String nameFromStrutsId(String id) {
        // e.g. "struts.action:/orders/approve" → extract last path segments
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        String[] parts = path.split("/");
        StringBuilder name = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                name.append(capitalize(part)).append(" ");
            }
        }
        return name.toString().trim();
    }

    private String nameFromTemplateId(String id) {
        int colon = id.lastIndexOf(':');
        int slash = id.lastIndexOf('/');
        int start = Math.max(colon, slash) + 1;
        String filename = id.substring(start);
        int dot = filename.lastIndexOf('.');
        String base = dot > 0 ? filename.substring(0, dot) : filename;
        // Convert kebab-case to Title Case
        String[] parts = base.split("[-_]");
        StringBuilder name = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) name.append(capitalize(part)).append(" ");
        }
        return name.toString().trim();
    }

    private String nameFromBeanId(String id) {
        int colon = id.indexOf(':');
        String beanName = colon >= 0 ? id.substring(colon + 1) : id;
        return capitalize(beanName);
    }

    private String nameFromJavaClassId(String id) {
        int dot = id.lastIndexOf('.');
        int colon = id.lastIndexOf(':');
        int start = Math.max(dot, colon) + 1;
        return id.substring(start);
    }

    private String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
