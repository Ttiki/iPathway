package com.clementcombier.ipathway;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

        public boolean canContributeTo(Kind target) {
            return switch (this) {
                case ACTIVITY -> target == OUTPUT;
                case OUTPUT   -> target == OUTCOME;
                case OUTCOME  -> target == IMPACT;
                case IMPACT   -> false;
            };
        }

        static Kind parse(String keyword) {
            for (Kind kind : values()) {
                if (kind.keyword.equals(keyword)) return kind;
            }
            throw new IllegalArgumentException("Unknown node type: " + keyword);
        }
    }

    public record Node(String id, Kind kind, String label, int line) {}
    public record Edge(String from, String to, int line) {}
    public record Diagnostic(int line, String code, String message) {}

    /** A validated graph. All collections exposed to callers are read-only. */
    public record Graph(
            Map<String, Node> nodes,
            Map<String, List<Edge>> incoming,
            Map<String, List<Edge>> outgoing,
            List<String> topologicalOrder, PathwayMetadata metadata) {

        public Graph {
            nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
            incoming = freeze(incoming);
            outgoing = freeze(outgoing);
            topologicalOrder = List.copyOf(topologicalOrder);
        }

        private static Map<String, List<Edge>> freeze(
                Map<String, List<Edge>> index) {
            var copy = new LinkedHashMap<String, List<Edge>>();
            index.forEach((id, edges) -> copy.put(id, List.copyOf(edges)));
            return Collections.unmodifiableMap(copy);
        }

        /**
         * Returns the edges reachable from a node in the chosen direction.
         * Shared nodes are expanded once, but every distinct edge is retained.
         * Edges always retain their original contribution direction.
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
                    if (visited.add(next)) queue.addLast(next);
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

        // Pass 2: resolve references and build both adjacency indexes.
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
                diagnostics.add(new Diagnostic(edge.line(), "UNKNOWN_SOURCE",
                        "Unknown source node '" + edge.from() + "'."));
            }
            if (to == null) {
                diagnostics.add(new Diagnostic(edge.line(), "UNKNOWN_TARGET",
                        "Unknown target node '" + edge.to() + "'."));
            }
            if (from == null || to == null) continue;

            var key = new EdgeKey(edge.from(), edge.to());
            Integer first = firstLinkLine.putIfAbsent(key, edge.line());
            if (first != null) {
                diagnostics.add(new Diagnostic(edge.line(), "DUPLICATE_LINK",
                        "This link was already declared on line " + first + "."));
                continue;
            }

            if (!from.kind().canContributeTo(to.kind())) {
                diagnostics.add(new Diagnostic(edge.line(), "INVALID_LINK_TYPE",
                        from.kind().keyword + " cannot contribute directly to "
                                + to.kind().keyword + "."));
            }

            // Keep resolved links for cycle analysis, even if mistyped.
            // That lets diagnostics identify an actual circular chain.
            outgoing.get(edge.from()).add(edge);
            incoming.get(edge.to()).add(edge);
        }

        var order = topologicalSort(incoming, outgoing);
        if (order.size() != nodes.size()) {
            diagnostics.add(findCycle(nodes, incoming, order));
        }

        // Check reachability only after parsing and link validation succeed.
        // This avoids reporting orphan nodes caused by an earlier typo.
        if (diagnostics.isEmpty()) {
            checkImpactReachability(nodes, incoming, diagnostics);
        }

        if (!diagnostics.isEmpty()) {
            return new Result(Optional.empty(), diagnostics);
        }

        return new Result(Optional.of(new Graph(nodes, incoming, outgoing, order,
                new PathwayMetadata(parser.declarations, parser.observations))),
                List.of());
    }

    /** Kahn's algorithm. Source order gives reproducible tie breaking. */
    private static List<String> topologicalSort(
            Map<String, List<Edge>> incoming,
            Map<String, List<Edge>> outgoing) {
        var remaining = new HashMap<String, Integer>();
        var ready = new ArrayDeque<String>();
        incoming.forEach((id, edges) -> {
            remaining.put(id, edges.size());
            if (edges.isEmpty()) ready.addLast(id);
        });

        var order = new ArrayList<String>();
        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            order.add(id);
            for (Edge edge : outgoing.get(id)) {
                int count = remaining.merge(edge.to(), -1, Integer::sum);
                if (count == 0) ready.addLast(edge.to());
            }
        }
        return order;
    }

    /**
     * Every node left by Kahn's algorithm has an incoming edge from another
     * remaining node. Follow those edges until a node repeats, then reverse
     * the collected edges to show a cycle in contribution order.
     */
    private static Diagnostic findCycle(
            Map<String, Node> nodes,
            Map<String, List<Edge>> incoming,
            List<String> order) {
        var remaining = new LinkedHashSet<>(nodes.keySet());
        remaining.removeAll(order);

        String current = remaining.iterator().next();
        var positions = new HashMap<String, Integer>();
        var backwards = new ArrayList<Edge>();

        while (!positions.containsKey(current)) {
            positions.put(current, backwards.size());
            Edge predecessor = incoming.get(current).stream()
                    .filter(edge -> remaining.contains(edge.from()))
                    .findFirst().orElseThrow();
            backwards.add(predecessor);
            current = predecessor.from();
        }

        var cycle = new ArrayList<>(
                backwards.subList(positions.get(current), backwards.size()));
        Collections.reverse(cycle);
        var path = new StringBuilder(cycle.get(0).from());
        for (Edge edge : cycle) {
            path.append(" -> ").append(edge.to())
                    .append(" (line ").append(edge.line()).append(")");
        }
        return new Diagnostic(cycle.get(0).line(), "CYCLE", path.toString());
    }

    /** Walk backwards from all Impacts once, including isolated Impacts. */
    private static void checkImpactReachability(
            Map<String, Node> nodes,
            Map<String, List<Edge>> incoming,
            List<Diagnostic> diagnostics) {
        var reached = new HashSet<String>();
        var queue = new ArrayDeque<String>();

        for (Node node : nodes.values()) {
            if (node.kind() == Kind.IMPACT) {
                reached.add(node.id());
                queue.addLast(node.id());
            }
        }

        if (queue.isEmpty()) {
            diagnostics.add(new Diagnostic(0, "NO_IMPACT",
                    "Declare at least one Impact."));
            return;
        }

        while (!queue.isEmpty()) {
            for (Edge edge : incoming.get(queue.removeFirst())) {
                if (reached.add(edge.from())) queue.addLast(edge.from());
            }
        }

        for (Node node : nodes.values()) {
            if (!reached.contains(node.id())) {
                diagnostics.add(new Diagnostic(node.line(), "NO_PATH_TO_IMPACT",
                        "'" + node.id() + "' has no contribution path to an Impact."));
            }
        }
    }

}
