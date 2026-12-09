package com.clementcombier.ipathway;

import java.util.*;

public record PathwayMetadata(Map<String, Declaration> declarations,
                              List<Observation> observations) {
    public record Attribute(String key, String value, int line) {}
    public record Declaration(String kind, String id, String label, String owner,
                              int line, List<Attribute> attributes) {
        public Declaration { attributes = List.copyOf(attributes); }
    }
    public record Observation(String block, String datasource, int line) {}

    public PathwayMetadata {
        declarations = Collections.unmodifiableMap(new LinkedHashMap<>(declarations));
        observations = List.copyOf(observations);
    }
}
