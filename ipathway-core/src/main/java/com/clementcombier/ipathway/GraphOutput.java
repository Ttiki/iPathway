package com.clementcombier.ipathway;

import java.util.Optional;
import java.util.Set;

/** A compiled graph with its resolved programme boundary, shared by Studio and the CLI. */
public final class GraphOutput {
    public enum Accountability { INSIDE, OUTSIDE, UNSPECIFIED }

    private final PathwayCompiler.Graph graph;
    private final Optional<Set<String>> inside;

    public GraphOutput(PathwayCompiler.Graph graph) {
        this.graph = graph;
        inside = graph.accountableNodes();
    }

    public Accountability accountabilityOf(String id) {
        if (!graph.nodes().containsKey(id)) throw new IllegalArgumentException("Unknown node: " + id);
        if (inside.isEmpty()) return Accountability.UNSPECIFIED;
        return inside.get().contains(id) ? Accountability.INSIDE : Accountability.OUTSIDE;
    }

    public boolean crossesCeiling(PathwayCompiler.Edge edge) {
        return accountabilityOf(edge.from()) != accountabilityOf(edge.to());
    }

    public String toDot() {
        var out = new StringBuilder("digraph pathway {\n");
        for (String id : graph.topologicalOrder()) {
            var node = graph.nodes().get(id);
            out.append("  ").append(quote(id)).append(" [label=").append(quote(node.label()));
            switch (accountabilityOf(id)) {
                case INSIDE -> out.append(", accountability=inside");
                case OUTSIDE -> out.append(", accountability=outside, style=dashed, xlabel=\"Outside accountability ceiling\"");
                case UNSPECIFIED -> { }
            }
            out.append("];\n");
            for (var edge : graph.outgoing().get(id)) {
                out.append("  ").append(quote(id)).append(" -> ").append(quote(edge.to()));
                if (crossesCeiling(edge)) out.append(" [style=dashed,label=\"accountability ceiling\"]");
                out.append(";\n");
            }
        }
        return out.append("}\n").toString();
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
