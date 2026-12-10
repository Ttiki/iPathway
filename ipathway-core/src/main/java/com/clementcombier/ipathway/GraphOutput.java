package com.clementcombier.ipathway;

import java.util.Optional;
import java.util.Set;

public final class GraphOutput {

    public enum Accountability {
        INSIDE,
        OUTSIDE,
        UNSPECIFIED
    }

    private final PathwayCompiler.Graph graph;
    private final Optional<Set<String>> inside;

    public GraphOutput(PathwayCompiler.Graph graph) {
        this.graph = graph;
        this.inside = resolveAccountableNodes(graph);
    }

    private static Optional<Set<String>> resolveAccountableNodes(
            PathwayCompiler.Graph graph) {

        var declarations = graph.metadata().declarations();
        var ceiling = declarations.get("@ceiling");
        var inside = new java.util.LinkedHashSet<String>();

        if (ceiling != null) {
            // Each "through" endpoint and all its upstream contributors are inside.
            var pending = new java.util.ArrayDeque<String>();

            for (var attribute : ceiling.attributes()) {
                if (attribute.key().equals("through")) {
                    pending.addLast(attribute.value());
                }
            }

            while (!pending.isEmpty()) {
                String id = pending.removeFirst();

                if (inside.add(id)) {
                    for (var edge : graph.incoming().get(id)) {
                        pending.addLast(edge.from());
                    }
                }
            }

            return Optional.of(Set.copyOf(inside));
        }

        // With block flags, only explicitly flagged nodes are outside.
        boolean foundFlag = false;

        for (String id : graph.nodes().keySet()) {
            var declaration = declarations.get(id);
            boolean outside = declaration.attributes().stream()
                    .anyMatch(attribute -> attribute.key().equals("not_accountable"));

            if (outside) {
                foundFlag = true;
            } else {
                inside.add(id);
            }
        }

        return foundFlag ? Optional.of(Set.copyOf(inside)) : Optional.empty();
    }

    public Accountability accountabilityOf(String id) {
        if (!graph.nodes().containsKey(id)) {
            throw new IllegalArgumentException("Unknown node: " + id);
        }

        if (inside.isEmpty()) {
            return Accountability.UNSPECIFIED;
        }

        return inside.get().contains(id)
                ? Accountability.INSIDE
                : Accountability.OUTSIDE;
    }

    public boolean crossesCeiling(PathwayCompiler.Edge edge) {
        return accountabilityOf(edge.from()) != accountabilityOf(edge.to());
    }

    public String toDot() {
        var out = new StringBuilder("digraph pathway {\n");

        for (String id : graph.topologicalOrder()) {
            var node = graph.nodes().get(id);

            out.append("  ")
                    .append(quote(id))
                    .append(" [label=")
                    .append(quote(node.label()));

            switch (accountabilityOf(id)) {
                case INSIDE -> out.append(", accountability=inside");
                case OUTSIDE -> out.append(
                        ", accountability=outside, style=dashed,"
                                + " xlabel=\"Outside accountability ceiling\""
                );
                case UNSPECIFIED -> {
                    // The programme has not declared an accountability ceiling.
                }
            }

            out.append("];\n");

            for (var edge : graph.outgoing().get(id)) {
                out.append("  ")
                        .append(quote(edge.from()))
                        .append(" -> ")
                        .append(quote(edge.to()));

                if (crossesCeiling(edge)) {
                    out.append(" [style=dashed,label=\"accountability ceiling\"]");
                }

                out.append(";\n");
            }
        }

        return out.append("}\n").toString();
    }

    private static String quote(String text) {
        String escaped = text.replace("\\", "\\\\")
                .replace("\"", "\\\"");

        return "\"" + escaped + "\"";
    }
}