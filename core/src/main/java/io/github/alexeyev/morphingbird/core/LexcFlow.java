package io.github.alexeyev.morphingbird.core;

import java.util.*;

import static io.github.alexeyev.morphingbird.core.SymbolIndex.*;
import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;
import static io.github.alexeyev.morphingbird.core.GrammarReport.Step;

/** One graph per compiler target. Shared files reuse parsed entries, never graph state. Created once per index snapshot. */
final class LexcFlow {
    private final Map<Target, Unit> scopes = new LinkedHashMap<>();
    private final Map<String, List<Unit>> byFile = new HashMap<>();

    private static final class Node {
        final String name;
        final Loc loc;
        final List<ContRef> entries;
        // Many thousands of stems can share one continuation. Walk it just once.
        final Map<Node, ContRef> next = new LinkedHashMap<>(), prev = new LinkedHashMap<>();
        final Map<Node, ContRef> plain = new LinkedHashMap<>();
        final List<ContRef> guarded = new ArrayList<>();
        boolean reachable, unknown, uncertainFlags;
        Node parent;
        ContRef via, exit;
        Node(String name, Loc loc, List<ContRef> entries) {
            this.name = name;
            this.loc = loc;
            this.entries = entries;
        }
    }

    private static final class Unit {
        final String name;
        Unit(Target target) { this.name = target.name(); }
        final Map<String, Node> nodes = new LinkedHashMap<>();
        final Set<String> declared = new HashSet<>();
        String skip, flagSkip;
        boolean partialFlags;
        Map<ContRef, Rejection> failures = Map.of();
    }

    void file(String file, Target scope, Set<String> flags, boolean unfinished, boolean complete) {
        if (scope == null) return;
        Unit u = scopes.computeIfAbsent(scope, Unit::new);
        byFile.computeIfAbsent(file, k -> new ArrayList<>()).add(u);
        u.declared.addAll(flags);
        if (!complete) u.skip = "Not all lexc inputs are indexed.";
        else if (unfinished) u.skip = "Finish the incomplete lexc entry or header to enable path checks.";
    }

    void add(Loc owner, String name, List<ContRef> refs) {
        for (var u : byFile.getOrDefault(owner.file, List.of())) {
            if (u.nodes.putIfAbsent(name, new Node(name, owner, refs)) != null)
                u.skip = "Multiple declarations of " + name + " prevent a unique path.";
        }
    }

    void analyze(List<Diagnostic> out, Runnable cancel) {
        for (var u : scopes.values()) {
            cancel.run();
            var root = u.nodes.get("Root");
            if (root == null) u.skip = "This source has no unambiguous Root.";
            if (u.skip != null) continue;
            int first = out.size();
            connect(u, cancel);
            visit(root, cancel);
            // Existential reverse searches. An unresolved edge could still lead
            // to a terminator, so it must never prove a dead end upstream.
            backwards(u.nodes.values(), true, cancel);
            backwards(u.nodes.values(), false, cancel);
            for (Node n : u.nodes.values()) {
                if (!n.reachable) {
                    out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                            "LEXICON '" + n.name + "' is unreachable from Root" + count(n), n.loc,
                            UNREACHABLE_LEXICON, n.name));
                } else if (n.exit == null && !n.unknown) {
                    out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                            "Dead end at '" + n.name + "' — no path to #" + count(n), n.loc, DEAD_END, n.name));
                }
            }
            if (!u.declared.isEmpty()) {
                isolateUnknownFlags(u, cancel);
                checkFlags(u, root, out, cancel);
            }
            for (int i = first; i < out.size(); i++) {
                var d = out.get(i);
                if (byFile.get(d.loc.file).size() > 1)
                    out.set(i, new Diagnostic(d.severity, d.message + " [" + u.name + "]", d.loc, d.kind, d.symbol));
            }
        }
    }

    private static String count(Node n) {
        int k = n.entries.size();
        return " (" + k + (k == 1 ? " entry)" : " entries)");
    }

    private static void connect(Unit u, Runnable cancel) {
        int ticks = 0;
        for (var n : u.nodes.values()) {
            for (var e : n.entries) {
                if ((++ticks & 1023) == 0) cancel.run();
                var target = u.nodes.get(e.name);
                if (e.name.equals("#")) {
                    if (n.exit == null || (n.exit.flags != null && !n.exit.flags.isEmpty()
                            && e.flags != null && e.flags.isEmpty())) n.exit = e;
                } else if (target == null) {
                    n.unknown = true;
                } else {
                    n.next.putIfAbsent(target, e);
                    target.prev.putIfAbsent(n, e);
                }
                if (u.declared.isEmpty()) continue;
                if (e.flags != null && !e.flags.isEmpty()) {
                    n.guarded.add(e);
                } else if (e.flags != null && target != null) n.plain.putIfAbsent(target, e);
            }
        }
    }

    private static void visit(Node root, Runnable cancel) {
        var queue = new ArrayDeque<Node>();
        root.reachable = true;
        queue.add(root);
        while (!queue.isEmpty()) {
            cancel.run();
            Node n = queue.remove();
            n.next.forEach((child, entry) -> {
                if (child.reachable) return;
                child.reachable = true;
                child.parent = n;
                child.via = entry;
                queue.add(child);
            });
        }
    }

    private static void backwards(Collection<Node> nodes, boolean productive, Runnable cancel) {
        var queue = new ArrayDeque<Node>();
        for (var node : nodes) if (productive ? node.exit != null : node.unknown) queue.add(node);
        while (!queue.isEmpty()) {
            cancel.run();
            queue.remove().prev.forEach((parent, ref) -> {
                if (productive ? parent.exit != null : parent.unknown) return;
                if (productive) parent.exit = ref;
                else parent.unknown = true;
                queue.add(parent);
            });
        }
    }

    // A reachable opaque edge could change any feature. Exclude its destination
    // and every descendant, including any join with an otherwise known path.
    // Unresolved edges have no local successor and cannot reach an independent
    // branch in the current graph. Never report the dangling edge itself.
    private static void isolateUnknownFlags(Unit u, Runnable cancel) {
        var queue = new ArrayDeque<Node>();
        int ticks = 0;
        for (var n : u.nodes.values()) {
            if (!n.reachable) continue;
            for (var e : n.entries) {
                if ((++ticks & 1023) == 0) cancel.run();
                if (e.flags != null) continue;
                u.partialFlags = true;
                var child = u.nodes.get(e.name);
                if (child != null && !child.uncertainFlags) {
                    child.uncertainFlags = true;
                    queue.add(child);
                }
            }
        }
        while (!queue.isEmpty()) {
            cancel.run();
            for (var child : queue.remove().next.keySet()) {
                if (child.uncertainFlags) continue;
                child.uncertainFlags = true;
                queue.add(child);
            }
        }
    }

    private record State(Node node, Map<String, FlagOperation.Setting> values) {}
    private record Visit(State state, Visit previous, ContRef via) {}
    private record Rejection(Visit at, FlagOperation op, FlagOperation.Setting before) {
        String reason() {
            return op.spelling() + " fails when " + op.feature() + " " + (before == null ? "is unset" : before);
        }
    }

    private static final int MAX_STATES = 4096, MAX_WORK = 65536, MAX_FEATURES = 32;
    private static final String LIMIT = "Flag search reached its limit. No contradictions inferred.";

    /** Exact finite-state search within budget. A successful alternative,
     * including one found after looping, invalidates a tentative rejection. */
    private static void checkFlags(Unit u, Node root, List<Diagnostic> out, Runnable cancel) {
        if (root.unknown) u.partialFlags = true;
        var pending = new ArrayDeque<Visit>();
        var seen = new HashSet<State>();
        var rejected = new LinkedHashMap<ContRef, Rejection>();
        var passed = new HashSet<ContRef>();
        State start = new State(root, Map.of());
        pending.add(new Visit(start, null, null));
        seen.add(start);
        int work = 0;
        while (!pending.isEmpty()) {
            cancel.run();
            Visit v = pending.remove();
            Node n = v.state.node;
            if (n.uncertainFlags) continue;
            for (var dest : n.plain.entrySet()) {
                if (++work > MAX_WORK) { u.flagSkip = LIMIT; return; }
                var next = new State(dest.getKey(), v.state.values);
                if (seen.add(next)) {
                    if (seen.size() > MAX_STATES) { u.flagSkip = LIMIT; return; }
                    pending.add(new Visit(next, v, dest.getValue()));
                }
            }
            entry: for (var e : n.guarded) {
                if ((work & 255) == 0) cancel.run();
                if (!e.name.equals("#") && !u.nodes.containsKey(e.name)) continue;
                var values = new HashMap<>(v.state.values);
                for (var op : e.flags) {
                    if (++work > MAX_WORK) { u.flagSkip = LIMIT; return; }
                    if (!u.declared.contains(op.spelling())) continue;
                    if (!op.apply(values)) {
                        if (!passed.contains(e))
                            rejected.putIfAbsent(e, new Rejection(v, op, values.get(op.feature())));
                        continue entry;
                    }
                    if (values.size() > MAX_FEATURES) { u.flagSkip = LIMIT; return; }
                }
                passed.add(e);
                rejected.remove(e);
                Node child = u.nodes.get(e.name);
                if (child == null) continue;
                var next = new State(child, Map.copyOf(values));
                if (seen.add(next)) {
                    if (seen.size() > MAX_STATES) { u.flagSkip = LIMIT; return; }
                    pending.add(new Visit(next, v, e));
                }
            }
        }
        u.failures = rejected;
        rejected.forEach((e, r) -> {
            var loc = new Loc(e.loc.file, r.op.start(), r.op.start() + r.op.spelling().length());
            out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                    "Flags reject this entry on every " + (u.partialFlags ? "resolved " : "")
                            + "incoming path. Example — " + r.reason(),
                    loc, FLAG_CONTRADICTION, r.op.spelling()));
        });
    }

    String coverage(String file) {
        var units = byFile.get(file);
        if (units == null) return "Path checks skipped. Ambiguous or incomplete build targets.";
        if (units.size() == 1) return coverage(units.getFirst());
        var notes = new StringJoiner(" ");
        for (var u : units) {
            String note = coverage(u);
            if (!note.isEmpty()) notes.add(u.name + " · " + note);
        }
        return notes.toString();
    }

    private static String coverage(Unit u) {
        if (u.skip != null) return u.skip;
        if (u.flagSkip != null) return u.flagSkip;
        if (u.partialFlags) return "Partial flag check. Unresolved or opaque paths were excluded.";
        return "";
    }

    GrammarReport explain(String file, int offset, Runnable cancel) {
        var units = byFile.get(file);
        if (units == null) return GrammarReport.unavailable("This file has ambiguous or incomplete build targets.");
        if (units.size() == 1) return explain(units.getFirst(), file, offset, cancel);
        var steps = new ArrayList<Step>();
        record Site(String file, int start) {}
        var upstream = new LinkedHashMap<Site, Loc>();
        for (var u : units) {
            var report = explain(u, file, offset, cancel);
            if (report.steps().isEmpty()) continue;
            steps.add(new Step(u.name + " · " + report.title(), report.steps().getFirst().location()));
            steps.addAll(report.steps());
            for (var loc : report.upstream()) upstream.putIfAbsent(new Site(loc.file, loc.start), loc);
        }
        return new GrammarReport("Shared source · " + units.size() + " targets",
                steps.isEmpty() ? "No path available at this position. " + coverage(file)
                        : upstream.size() + " distinct upstream entries. " + coverage(file),
                steps, List.copyOf(upstream.values()));
    }

    private static GrammarReport explain(Unit u, String file, int offset, Runnable cancel) {
        if (u.skip != null) return GrammarReport.unavailable(u.skip);
        int ticks = 0;
        for (var n : u.nodes.values()) {
            if (!file.equals(n.loc.file)) continue;
            if (offset >= n.loc.start && offset <= n.loc.end) return report(u, n, null, cancel);
            for (var e : n.entries) {
                if ((++ticks & 1023) == 0) cancel.run();
                if (offset >= e.start && offset < e.end) return report(u, n, e, cancel);
            }
        }
        return GrammarReport.unavailable("Place the caret on a LEXICON name or an entry.");
    }

    private static GrammarReport report(Unit u, Node node, ContRef chosen, Runnable cancel) {
        List<Step> rows = new ArrayList<>();
        Rejection failure = chosen == null ? null : u.failures.get(chosen);
        String status;
        if (!node.reachable) {
            status = "Unreachable from Root";
            rows.add(new Step("Disconnected lexicon · " + node.name, node.loc));
            rows.add(new Step("Entry point · Root", u.nodes.get("Root").loc));
            for (var e : node.prev.entrySet()) {
                if (rows.size() >= 10) break;
                rows.add(edge("Unreachable caller", e.getKey(), e.getValue()));
            }
        } else {
            var prefix = new ArrayDeque<Step>();
            if (failure != null) {
                for (var v = failure.at; v.previous != null; v = v.previous)
                    prefix.addFirst(edge("Path", v.previous.state.node, v.via));
            } else {
                for (var n = node; n.parent != null; n = n.parent) {
                    var blocked = u.failures.get(n.via);
                    prefix.addFirst(edge(blocked == null ? "Path" : "Blocked · " + blocked.reason(), n.parent, n.via));
                }
            }
            int size = prefix.size();
            int index = 0;
            for (var s : prefix) {
                if (index < 12 || index >= size - 12) rows.add(s);
                index++;
            }
            if (chosen != null) rows.add(edge("Selected", node, chosen));
            else rows.add(new Step("Lexicon · " + node.name, node.loc));
            if (failure != null) {
                status = "Blocked on all incoming paths";
                rows.add(new Step(failure.reason(), new Loc(chosen.loc.file, failure.op.start(),
                        failure.op.start() + failure.op.spelling().length())));
            } else {
                Node target = chosen == null ? node : u.nodes.get(chosen.name);
                if (chosen != null && "#".equals(chosen.name)) status = "Structural path to #";
                else status = suffix(rows, u, target);
            }
            if (size > 24) status += " · " + (size - 24) + " middle steps omitted";
        }
        if (chosen != null && !node.reachable) rows.add(edge("Selected", node, chosen));
        List<Loc> upstream = new ArrayList<>();
        String impact = impact(rows, upstream, u, node, chosen, cancel);
        if (u.flagSkip != null) impact += " · " + u.flagSkip;
        else if (node.uncertainFlags) impact += " · Flag check unavailable here. An incoming form has unknown effects.";
        else if (u.partialFlags) impact += " · Partial flag check. Unknown paths excluded.";
        return new GrammarReport(node.name + " — " + status, impact, rows, upstream);
    }

    private static Step edge(String label, Node node, ContRef e) {
        return new Step(label + " · " + node.name + " → " + e.name, e.entry());
    }

    private static String suffix(List<Step> rows, Unit u, Node start) {
        if (start == null) return "Unresolved continuation";
        if (start.exit == null && start.unknown) return "Completion unknown — unresolved continuation";
        var seen = new HashSet<Node>();
        Node n = start;
        for (int i = 0; i < 24; i++) {
            if (!seen.add(n)) {
                rows.add(new Step("Cycle returns to " + n.name, n.loc));
                return "Dead end — no path to #";
            }
            if (n.exit != null) {
                var rejection = u.failures.get(n.exit);
                if (rejection != null) {
                    rows.add(edge("Blocked · " + rejection.reason(), n, n.exit));
                    return "Flags block this structural route";
                }
                rows.add(edge("Exit", n, n.exit));
                if ("#".equals(n.exit.name)) return "Structural path to #";
                n = u.nodes.get(n.exit.name);
            } else if (n.next.isEmpty()) {
                rows.add(new Step("Empty lexicon · " + n.name, n.loc));
                return "Dead end — no path to #";
            } else {
                var next = n.next.entrySet().iterator().next();
                rows.add(edge("Blocked", n, next.getValue()));
                n = next.getKey();
            }
        }
        return (start.exit == null ? "No path to #" : "Structural path to #") + " · route shortened";
    }

    private static String impact(List<Step> rows, List<Loc> upstream, Unit u, Node node,
                                 ContRef chosen, Runnable cancel) {
        int followers = 0, ticks = 0;
        Map<String, Loc> tags = new LinkedHashMap<>();
        if (node.reachable) {
            var before = closure(node, false, cancel);
            int shown = 0;
            for (var src : before) {
                if (!src.reachable) continue;
                for (var e : src.entries) {
                    if ((++ticks & 1023) == 0) cancel.run();
                    if (e == chosen || !before.contains(u.nodes.get(e.name))) continue;
                    upstream.add(e.entry());
                    if (shown++ < 24) rows.add(edge("Upstream", src, e));
                }
            }
        }
        var target = chosen == null ? node : u.nodes.get(chosen.name);
        if (chosen != null) collectTags(tags, chosen);
        if (target != null) {
            for (var dest : closure(target, true, cancel)) {
                if (dest != node && ++followers <= 16) rows.add(new Step("Downstream · " + dest.name, dest.loc));
                for (var e : dest.entries) {
                    if ((++ticks & 1023) == 0) cancel.run();
                    if (e == chosen) continue;
                    collectTags(tags, e);
                }
            }
        }
        tags.entrySet().stream().limit(24).forEach(t -> rows.add(new Step("Possible tag · " + t.getKey(), t.getValue())));
        if (chosen == null) {
            int i = 0;
            for (var e : node.entries) {
                if (++i > 16) break;
                rows.add(edge("Entry", node, e));
            }
        }
        return "Structural impact · " + upstream.size() + " upstream entries · " + followers
                + " downstream lexicons · " + tags.size() + " possible tags"
                + (chosen == null ? "" : " · via " + chosen.name) + " · examples shown";
    }

    private static Set<Node> closure(Node start, boolean forward, Runnable cancel) {
        Set<Node> seen = new LinkedHashSet<>();
        var pending = new ArrayDeque<Node>();
        seen.add(start);
        pending.add(start);
        while (!pending.isEmpty()) {
            cancel.run();
            Node n = pending.remove();
            for (Node other : (forward ? n.next : n.prev).keySet())
                if (seen.add(other)) pending.add(other);
        }
        return seen;
    }

    private static void collectTags(Map<String, Loc> tags, ContRef entry) {
        for (var t : entry.tags) {
            tags.putIfAbsent(t.canonical, new Loc(entry.loc.file, t.start, t.end));
        }
    }
}
