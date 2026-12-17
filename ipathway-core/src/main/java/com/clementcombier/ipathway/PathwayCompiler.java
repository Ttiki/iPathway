package com.clementcombier.ipathway;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class PathwayCompiler {
    private PathwayCompiler() {}

    public enum Kind {
        ACTIVITY("activity"),
        OUTPUT("output"),
        OUTCOME("outcome"),
        IMPACT("impact");

        public final String keyword;

        Kind(String keyword) {
            this.keyword = keyword;
        }

        static Kind parse(String keyword) {
            for (Kind kind : values()) {
                if (kind.keyword.equals(keyword)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("Unknown node type: " + keyword);
        }
    }

    public record Node(String id, Kind kind, String label, int line) {}
    public record Edge(String from, String to, int line) {}
    public record Diagnostic(int line, String code, String message) {}

    /** A validated DAG with read-only node and adjacency collections. */
    public record Graph(
            Map<String, Node> nodes,
            Map<String, List<Edge>> incoming,
            Map<String, List<Edge>> outgoing,
            List<String> topologicalOrder,
            PathwayMetadata metadata) {

        public Graph {
            nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
            incoming = freeze(incoming);
            outgoing = freeze(outgoing);
            topologicalOrder = List.copyOf(topologicalOrder);
        }

        /** Empty optional means that the programme has not placed a ceiling. */
        public Optional<java.util.Set<String>> accountableNodes() {
            var ceiling = metadata.declarations().get("@ceiling");
            if (ceiling == null) {
                var inside = new LinkedHashSet<>(nodes.keySet());
                for (String id : nodes.keySet()) {
                    var declaration = metadata.declarations().get(id);
                    if (declaration.attributes().stream().anyMatch(a -> a.key().equals("not_accountable")))
                        inside.remove(id);
                }
                if (inside.size() == nodes.size()) return Optional.empty();
                return Optional.of(Collections.unmodifiableSet(inside));
            }
            var included = new LinkedHashSet<String>();
            var pending = new ArrayDeque<String>();
            ceiling.attributes().stream().filter(a -> a.key().equals("through"))
                    .forEach(a -> pending.add(a.value()));
            while (!pending.isEmpty()) {
                String id = pending.remove();
                if (included.add(id))
                    incoming.get(id).forEach(edge -> pending.add(edge.from()));
            }
            return Optional.of(Collections.unmodifiableSet(included));
        }

        private static Map<String, List<Edge>> freeze(
                Map<String, List<Edge>> index) {
            var copy = new LinkedHashMap<String, List<Edge>>();
            index.forEach((id, edges) -> copy.put(id, List.copyOf(edges)));
            return Collections.unmodifiableMap(copy);
        }

        /**
         * Returns all edges reachable from a node, walking upstream when
         * upstream is true and downstream otherwise.
         */
        public List<Edge> trace(String start, boolean upstream) {
            if (!nodes.containsKey(start)) {
                throw new IllegalArgumentException("Unknown node: " + start);
            }

            var index = upstream ? incoming : outgoing;
            var queue = new ArrayDeque<String>();
            var visited = new HashSet<String>();
            var result = new ArrayList<Edge>();

            queue.add(start);
            visited.add(start);

            while (!queue.isEmpty()) {
                String current = queue.removeFirst();

                for (Edge edge : index.get(current)) {
                    result.add(edge);

                    String next = upstream ? edge.from() : edge.to();
                    if (visited.add(next)) {
                        queue.addLast(next);
                    }
                }
            }

            return List.copyOf(result);
        }
    }

    public record Result(Optional<Graph> graph, List<Diagnostic> diagnostics) {
        public Result {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    private record EdgeKey(String from, String to) {}

    public static Result compile(String source) {
        var parser = new BlockParser(source);
        var nodes = parser.nodes;
        var declarations = parser.edges;
        var diagnostics = parser.errors;

        // Resolve link endpoints and build incoming/outgoing indexes.
        // Link endpoints may have any block kinds.
        var incoming = new LinkedHashMap<String, List<Edge>>();
        var outgoing = new LinkedHashMap<String, List<Edge>>();

        for (String id : nodes.keySet()) {
            incoming.put(id, new ArrayList<>());
            outgoing.put(id, new ArrayList<>());
        }

        var firstLinkLine = new HashMap<EdgeKey, Integer>();

        for (Edge edge : declarations) {
            Node from = nodes.get(edge.from());
            Node to = nodes.get(edge.to());

            if (from == null) {
                diagnostics.add(new Diagnostic(
                        edge.line(),
                        "UNKNOWN_SOURCE",
                        "Unknown source node '" + edge.from() + "'."));
            }

            if (to == null) {
                diagnostics.add(new Diagnostic(
                        edge.line(),
                        "UNKNOWN_TARGET",
                        "Unknown target node '" + edge.to() + "'."));
            }

            if (from == null || to == null) {
                continue;
            }

            var key = new EdgeKey(edge.from(), edge.to());
            Integer first = firstLinkLine.putIfAbsent(key, edge.line());

            if (first != null) {
                diagnostics.add(new Diagnostic(
                        edge.line(),
                        "DUPLICATE_LINK",
                        "This link was already declared on line " + first + "."));
                continue;
            }

            outgoing.get(edge.from()).add(edge);
            incoming.get(edge.to()).add(edge);
        }

        // A directed graph is accepted only if it is acyclic.
        var order = topologicalSort(incoming, outgoing);

        if (order.size() != nodes.size()) {
            diagnostics.add(findCycle(nodes, incoming, order));
        }

        if (!diagnostics.isEmpty()) {
            return new Result(Optional.empty(), diagnostics);
        }

        var graph = new Graph(
                nodes,
                incoming,
                outgoing,
                order,
                new PathwayMetadata(parser.declarations, parser.observations));

        return new Result(Optional.of(graph), List.of());
    }

    /** Kahn's algorithm; source order makes tie-breaking reproducible. */
    private static List<String> topologicalSort(
            Map<String, List<Edge>> incoming,
            Map<String, List<Edge>> outgoing) {

        var remaining = new HashMap<String, Integer>();
        var ready = new ArrayDeque<String>();

        incoming.forEach((id, edges) -> {
            remaining.put(id, edges.size());
            if (edges.isEmpty()) {
                ready.addLast(id);
            }
        });

        var order = new ArrayList<String>();

        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            order.add(id);

            for (Edge edge : outgoing.get(id)) {
                int count = remaining.merge(edge.to(), -1, Integer::sum);
                if (count == 0) {
                    ready.addLast(edge.to());
                }
            }
        }

        return order;
    }

    /**
     * Finds a cycle among the nodes left by Kahn's algorithm and reports it
     * in link direction.
     */
    private static Diagnostic findCycle(
            Map<String, Node> nodes,
            Map<String, List<Edge>> incoming,
            List<String> order) {

        var remaining = new LinkedHashSet<>(nodes.keySet());
        order.forEach(remaining::remove);

        String current = remaining.iterator().next();
        var positions = new HashMap<String, Integer>();
        var backwards = new ArrayList<Edge>();

        while (!positions.containsKey(current)) {
            positions.put(current, backwards.size());

            Edge predecessor = incoming.get(current).stream()
                    .filter(edge -> remaining.contains(edge.from()))
                    .findFirst()
                    .orElseThrow();

            backwards.add(predecessor);
            current = predecessor.from();
        }

        var cycle = new ArrayList<>(
                backwards.subList(positions.get(current), backwards.size()));
        Collections.reverse(cycle);

        var path = new StringBuilder(cycle.get(0).from());

        for (Edge edge : cycle) {
            path.append(" -> ")
                    .append(edge.to())
                    .append(" (line ")
                    .append(edge.line())
                    .append(")");
        }

        return new Diagnostic(
                cycle.get(0).line(),
                "CYCLE",
                path.toString());
    }
}