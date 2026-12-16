package io.github.alexeyev.morphingbird.core;

import java.util.*;
import static io.github.alexeyev.morphingbird.core.TwolChecks.*;
import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.TWOL_CONFLICT;

/**
 * A positive witness search. Both contexts must admit the very same sequence of
 * alphabet pairs. Align the left sides backwards from the gap and the right sides
 * forwards. A shorter side places no further restrictions past its last atom.
 * Unsupported syntax is never interpreted as a wildcard.
 */
final class TwolOverlap {
    private record Pair(String upper, String lower) {
        @Override public String toString() { return upper.equals(lower) ? upper : upper + ":" + lower; }
    }
    private record Rule(int begin, int end, Token center, Pair pair, boolean exclude,
                        List<BitSet> left, List<BitSet> right) {}
    private static final int MAX_PAIRS = 2048, MAX_RULES = 4096, MAX_BRANCHES = 24, MAX_BINDINGS = 128;
    private final List<Pair> alphabet = new ArrayList<>();
    private record Candidate(int begin, int end, Token at, Pair pair, boolean exclude,
                             List<List<Token>> contexts, Map<String,String> binding) {}
    private final Map<String, Members> sets;
    private final Set<String> known;
    private final Runnable cancel;
    private final Map<String, List<Rule>> rules = new HashMap<>();
    private final Map<Pair, BitSet> masks = new HashMap<>();
    private int remaining = 100_000, count;
    private boolean limited;
    private static final BitSet EDGE = new BitSet(); // distinct from an empty pair selection

    TwolOverlap(List<Token> header, Map<String, Members> sets, Set<String> known, Runnable cancel) {
        this.sets = sets;
        this.known = known;
        this.cancel = cancel;
        var pairs = new LinkedHashSet<Pair>();
        boolean active = false;
        for (int i = 0; i < header.size(); i++) {
            if ((i & 1023) == 0) cancel.run();
            var t = header.get(i);
            if (t.is("Alphabet")) { active = true; continue; }
            if (!active) continue;
            if (t.is(";") || t.is("Sets") || t.is("Definitions")) break;
            Token lower = t;
            if (i + 1 < header.size() && header.get(i+1).is(":")) {
                if (i + 2 >= header.size()) break;
                lower = header.get(i+2);
                i += 2;
            }
            if (atom(t) && atom(lower)) pairs.add(new Pair(t.text(), lower.text()));
            if (pairs.size() >= MAX_PAIRS) { limited = true; break; }
        }
        alphabet.addAll(pairs);
    }

    private boolean atom(Token t) {
        return !known.contains(t.text()) && (literal(t, known) || t.text().startsWith("%"));
    }

    String check(List<Token> ts, Map<Integer, Finding> issues) {
        int candidates = 0;
        var expansions = new ArrayList<Candidate>();
        var pairs = new LinkedHashSet<>(alphabet);
        for (int i = 0; i < ts.size() && remaining > 0; ) {
            cancel.run();
            int start = i;
            boolean named = ts.get(i).is("\"");
            if (named) i++;
            int center = i;
            // A title or a new literal rule ends the previous statement. Keep
            // exception clauses attached, so they cannot be silently dropped.
            while (i < ts.size() && !ts.get(i).is("\"")) {
                if (i > center && ts.get(i-1).is(";") && startsRule(ts, i)) break;
                if ((i & 1023) == 0) cancel.run();
                i++;
            }
            if (!startsRule(ts, center)) continue;
            boolean forces = !ts.get(center+3).is("=>");
            if (forces) candidates++;
            if (i - center > 256 || i - center < 6 || !ts.get(i-1).is(";")) continue;
            var x = ts.get(center);
            var y = ts.get(center+2);
            int where = center+4;
            while (where < i && !ts.get(where).is("where") && !ts.get(where).is("except")) where++;
            if (where < i && (!named || !ts.get(where).is("where"))) continue;
            List<Map<String,String>> bindings = where == i ? List.of(Map.of()) : bindings(ts.subList(where+1, i-1));
            if (bindings.isEmpty()) continue;
            int end = where;
            if (ts.get(end-1).is(";")) end--;
            var contexts = new ArrayList<List<Token>>();
            int part = center+4;
            for (int j = part; j <= end; j++) if (j == end || ts.get(j).is(";")) {
                contexts.add(ts.subList(part, j));
                part = j+1;
            }
            if (!named && contexts.size() > 1) continue;
            for (var vars : bindings) {
                if (remaining <= 0) break;
                String upper = vars.getOrDefault(x.text(), x.text());
                String lower = vars.getOrDefault(y.text(), y.text());
                if ((!vars.containsKey(x.text()) && !atom(x)) || (!vars.containsKey(y.text()) && !atom(y))) continue;
                var pair = new Pair(upper, lower);
                // TWOL centres can supply pairs absent from the Alphabet section.
                if (pairs.size() < MAX_PAIRS) pairs.add(pair);
                else limited = true;
                if (!forces) continue;
                var at = new Token(upper + ":" + lower, x.start(), y.end());
                if (expansions.size() >= MAX_RULES) { limited = true; break; }
                expansions.add(new Candidate(ts.get(start).start(), ts.get(i-1).end(), at, pair,
                        ts.get(center+3).is("/<="), contexts, vars));
            }
        }
        alphabet.clear();
        alphabet.addAll(pairs);
        var checked = new HashSet<Integer>();
        for (var rule : expansions) {
            if (remaining <= 0) break;
            cancel.run();
            for (var ctx : rule.contexts) {
                if (--remaining <= 0) break;
                int gap = 0;
                while (gap < ctx.size() && !ctx.get(gap).is("_")) gap++;
                if (gap == ctx.size()) continue;
                var left = new Pattern(ctx.subList(0, gap), rule.binding).parse();
                var right = new Pattern(ctx.subList(gap+1, ctx.size()), rule.binding).parse();
                for (var l : left) for (var r : right) {
                    if (remaining <= 0) break;
                    checked.add(rule.begin);
                    compare(new Rule(rule.begin, rule.end, rule.at, rule.pair, rule.exclude, l.reversed(), r), issues);
                }
            }
        }
        return "Bounded TWOL overlap search. " + checked.size() + " of " + candidates + " candidate rules sampled."
                + (limited || remaining <= 0 ? " Search limit reached." : "");
    }

    // Only expand ordered lists and literal sets. Two or more variables require
    // an explicit relation between their values.
    private List<Map<String,String>> bindings(List<Token> ts) {
        if (ts.isEmpty()) return List.of();
        boolean mixed = ts.getLast().is("mixed"), matched = ts.getLast().is("matched");
        int end = ts.size() - (mixed || matched ? 1 : 0);
        var values = new LinkedHashMap<String, List<String>>();
        int size = 1;
        for (int i = 0; i < end; ) {
            if (i+2 >= end || !ts.get(i+1).is("in")) return List.of();
            String name = ts.get(i).text();
            i += 2;
            var list = new ArrayList<String>();
            if (ts.get(i).is("(")) {
                i++;
                while (i < end && !ts.get(i).is(")")) {
                    var v = ts.get(i++);
                    if (!atom(v)) return List.of();
                    list.add(v.text());
                }
                if (i++ >= end) return List.of();
            } else {
                var set = sets.get(ts.get(i++).text());
                if (set == null) return List.of();
                if (set.values().size() > MAX_BINDINGS) { limited = true; return List.of(); }
                list.addAll(set.values());
            }
            if (list.isEmpty() || values.containsKey(name) || known.contains(name)) return List.of();
            if (!values.isEmpty() && !mixed && (!matched || size != list.size())) return List.of();
            size = mixed ? size * list.size() : list.size();
            if (size > MAX_BINDINGS) { limited = true; return List.of(); }
            values.put(name, list);
        }
        var result = new ArrayList<Map<String,String>>();
        for (int k = 0; k < size; k++) {
            int index = k;
            var vars = new HashMap<String,String>();
            for (var entry : values.entrySet()) {
                var list = entry.getValue();
                vars.put(entry.getKey(), list.get(index % list.size()));
                if (mixed) index /= list.size();
            }
            result.add(vars);
        }
        return result;
    }

    private boolean matches(String name, String value) {
        return name == null || (sets.containsKey(name) ? sets.get(name).values().contains(value) : name.equals(value));
    }

    private BitSet mask(String x, String y) {
        return masks.computeIfAbsent(new Pair(x,y), k -> {
            var result = new BitSet();
            for (int i = 0; i < alphabet.size(); i++) {
                var pair = alphabet.get(i);
                if (matches(x, pair.upper) && matches(y, pair.lower)) result.set(i);
            }
            return result;
        });
    }

    private final class Pattern {
        private final List<Token> tokens;
        private final Map<String,String> vars;
        private int pos;
        Pattern(List<Token> tokens, Map<String,String> vars) { this.tokens = tokens; this.vars = vars; }
        boolean at(String s) { return pos < tokens.size() && tokens.get(pos).is(s); }
        boolean adjacent() { return pos < tokens.size() && tokens.get(pos-1).end() == tokens.get(pos).start(); }
        boolean value() {
            if (pos >= tokens.size()) return false;
            var t = tokens.get(pos);
            return vars.containsKey(t.text()) || sets.containsKey(t.text()) || atom(t);
        }
        String take() {
            var t = tokens.get(pos++);
            return vars.getOrDefault(t.text(), t.text());
        }
        BitSet next() {
            if (at(".#.")) { pos++; return EDGE; }
            if (at("?")) { pos++; return mask(null, null); }
            String x = null, y = null;
            if (value()) x = take();
            if (at(":") && (x == null || adjacent())) {
                pos++;
                if (adjacent() && value()) y = take();
            } else if (x != null) y = x;
            else return null;
            return mask(x,y);
        }
        List<List<BitSet>> parse() {
            if (tokens.isEmpty()) return List.of(List.of());
            var result = branches(0);
            return pos == tokens.size() ? result : List.of();
        }
        List<List<BitSet>> branches(int depth) {
            if (depth > 6) { limited = true; return List.of(); }
            var result = new ArrayList<List<BitSet>>();
            while (true) {
                int first = pos;
                List<List<BitSet>> paths = List.of(List.of());
                while (pos < tokens.size() && !at("|") && !at(")") && !at("]")) {
                    if ((remaining & 255) == 0) cancel.run();
                    if (--remaining <= 0) return List.of();
                    boolean optional = at("(");
                    List<List<BitSet>> choices;
                    if (optional || at("[")) {
                        pos++;
                        choices = branches(depth+1);
                        if (choices.isEmpty() || !at(optional ? ")" : "]")) return List.of();
                        pos++;
                    } else {
                        var m = next();
                        if (m == null) return List.of();
                        choices = List.of(List.of(m));
                    }
                    // Bound repetition to actual paths through the expression.
                    if ((at("*") || at("+")) && choices.size() == 1 && choices.getFirst().size() == 1
                            && choices.getFirst().getFirst() != EDGE) {
                        var atom = choices.getFirst().getFirst();
                        choices = List.of(List.of(atom), Collections.nCopies(2, atom),
                                Collections.nCopies(3, atom), Collections.nCopies(4, atom));
                    }
                    optional |= at("*");
                    if (at("*") || at("+")) pos++;
                    var product = new ArrayList<List<BitSet>>();
                    if (optional) product.addAll(paths);
                    combine: for (var prefix : paths) for (var suffix : choices) {
                        if (product.size() >= MAX_BRANCHES || prefix.size()+suffix.size() > 64) {
                            limited = true;
                            break combine;
                        }
                        var path = new ArrayList<>(prefix);
                        path.addAll(suffix);
                        product.add(path);
                    }
                    paths = product;
                }
                if (pos == first) return List.of();
                int room = MAX_BRANCHES - result.size();
                if (paths.size() > room) limited = true;
                result.addAll(paths.subList(0, Math.min(room, paths.size())));
                if (!at("|")) return result;
                pos++;
            }
        }
    }

    private void compare(Rule r, Map<Integer, Finding> issues) {
        if (count >= MAX_RULES) { remaining = 0; return; }
        var prior = rules.computeIfAbsent(r.pair.upper, k -> new ArrayList<>());
        for (var other : prior) {
            if ((remaining & 255) == 0) cancel.run();
            if (--remaining <= 0) return;
            if (other.exclude && r.exclude) continue;
            boolean opposite = other.exclude != r.exclude;
            if (opposite != other.pair.equals(r.pair)) continue;
            if (issues.containsKey(r.begin) && issues.containsKey(other.begin)) continue;
            var left = unify(r.left, other.left);
            if (left == null) continue;
            var right = unify(r.right, other.right);
            if (right == null) continue;
            String example = (String.join(" ", left.reversed()) + " _ " + String.join(" ", right)).strip();
            String why = "TWOL overlap — " + r.center.text() + (other.exclude == r.exclude
                    ? " and " + other.center.text() + " compete" : " is required and forbidden")
                    + " in " + example;
            link(issues, r, other, why);
            link(issues, other, r, why);
        }
        prior.add(r);
        count++;
    }

    private void link(Map<Integer, Finding> issues, Rule a, Rule b, String why) {
        issues.putIfAbsent(a.begin, new Finding(a.begin, a.end, a.center, TWOL_CONFLICT, why,
                List.of(new Evidence((a.begin == b.begin ? "Other expansion · " : "Other rule · ") + b.center.text(), b.center))));
    }

    private List<String> unify(List<BitSet> a, List<BitSet> b) {
        int n = Math.max(a.size(), b.size());
        var words = new ArrayList<String>(n);
        for (int i = 0; i < n; i++) {
            BitSet x = i < a.size() ? a.get(i) : null;
            BitSet y = i < b.size() ? b.get(i) : null;
            if (x == EDGE || y == EDGE) {
                if (i != n-1 || x != null && y != null && x != y) return null;
                words.add(".#.");
            } else {
                if (x == null) x = y;
                int j = x.nextSetBit(0);
                if (y != null) while (j >= 0 && !y.get(j)) j = x.nextSetBit(j+1);
                if (j < 0) return null;
                words.add(alphabet.get(j).toString());
            }
        }
        return words;
    }
}
