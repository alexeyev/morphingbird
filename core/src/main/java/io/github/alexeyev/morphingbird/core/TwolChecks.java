package io.github.alexeyev.morphingbird.core;

import java.util.*;

import static io.github.alexeyev.morphingbird.core.SymbolIndex.*;
import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;

/** Local proofs only. In particular, a right arrow restricts a context, it
 * does not force one spelling. Rule centres can extend the alphabet. */
final class TwolChecks {
    private TwolChecks() {}

    record Token(String text, int start, int end) {
        boolean is(String s) { return text.equals(s); }
        Loc location(String file) { return new Loc(file, start, end); }
    }
    private record Group(String upper, List<String> context) {}
    private record Pair(Group group, String lower) {}
    private record Rule(Pair pair, Token center, int begin, int end, boolean exclude) {}
    record Members(Token name, Set<String> values) {}
    record Evidence(String label, Token at) {}
    record Finding(int begin, int end, Token at, Diagnostic.Kind kind, String message, List<Evidence> related) {
        Diagnostic diagnostic(String file) {
            return new Diagnostic(Diagnostic.Severity.WARNING, message, at.location(file), kind, at.text);
        }
    }

    static GrammarReport explain(String file, int offset, List<Finding> issues) {
        for (var issue : issues) {
            if (offset < issue.begin || offset >= issue.end) continue;
            var rows = new ArrayList<GrammarReport.Step>();
            rows.add(new GrammarReport.Step("Here · " + issue.at.text, issue.at.location(file)));
            for (var e : issue.related) rows.add(new GrammarReport.Step(e.label, e.at.location(file)));
            return new GrammarReport("TWOL — " + issue.message, "Select a source location", rows);
        }
        return GrammarReport.unavailable("Place the caret on a flagged TWOL rule to see the related sources.");
    }

    static List<Finding> analyze(String src, int start, TwolModel model, Runnable cancel) {
        if (start < 0) return List.of();
        var known = new HashSet<String>();
        for (var d : model.definitions) known.add(d.name);
        for (var d : model.sets) known.add(d.name);
        var header = scan(src, 0, start, cancel);
        var sets = simpleSets(header, known);
        var tokens = scan(src, start, src.length(), cancel);
        Map<Group, Rule> forced = new HashMap<>();
        Map<Pair, Rule> required = new HashMap<>(), excluded = new HashMap<>();
        var issues = new TreeMap<Integer, Finding>();
        for (int i = 0; i < tokens.size(); ) {
            cancel.run();
            int first = i;
            if (tokens.get(i).is("\"")) i++;
            int center = i;
            while (i < tokens.size() && !tokens.get(i).is(";") && !tokens.get(i).is("\"")) i++;
            if (i == tokens.size() || tokens.get(i).is("\"")) continue;
            int stop = i++;
            if (stop - center < 5) continue;
            // An exception, additional context or variable binding follows the
            // first semicolon. Require a title or a new literal centre instead.
            if (i < tokens.size() && !tokens.get(i).is("\"") && !startsRule(tokens, i)) continue;
            if (!startsRule(tokens, center)) continue;
            Token x = tokens.get(center), y = tokens.get(center + 2);
            if (!literal(x, known) || !literal(y, known)) continue;
            Token at = new Token(x.text + ":" + y.text, x.start, y.end);
            String arrow = tokens.get(center + 3).text;
            int begin = tokens.get(first).start, end = tokens.get(stop).end;
            List<Token> context = tokens.subList(center + 4, stop);
            int gap = -1;
            boolean simple = true;
            for (int j = 0; j < context.size(); j++) {
                Token t = context.get(j);
                if (t.is("_")) {
                    if (gap >= 0) { simple = false; break; }
                    gap = j;
                } else if (!t.is(".#.") && !t.is(":") && !symbol(t)
                        && !t.is("[") && !t.is("]") && !t.is("&")) simple = false;
            }
            if (!simple || gap < 0) continue;
            Finding impossible = impossible(context, gap, begin, end, at, sets, known);
            if (impossible != null) {
                issues.put(begin, impossible);
                continue;
            }
            if (arrow.equals("=>") || context.stream().anyMatch(t -> t.is("[") || t.is("]") || t.is("&")))
                continue;
            // The spaces in "a: b" and "a :b" change the pair constraints.
            var spelling = new ArrayList<String>();
            Token previous = null;
            for (var t : context) {
                if (previous != null && (t.is(":") || previous.is(":")) && previous.end != t.start)
                    spelling.add(" ");
                spelling.add(t.text);
                previous = t;
            }
            var key = new Group(x.text, spelling);
            var pair = new Pair(key, y.text);
            var r = new Rule(pair, at, begin, end, arrow.equals("/<="));
            if (!r.exclude) {
                Rule other = forced.putIfAbsent(key, r);
                if (other != null && !other.pair.equals(pair)) conflict(issues, r, other);
            }
            (r.exclude ? excluded : required).putIfAbsent(pair, r);
            Rule opposite = (r.exclude ? required : excluded).get(pair);
            if (opposite != null) conflict(issues, r, opposite);
        }
        model.coverage = new TwolOverlap(header, sets, known, cancel).check(tokens, issues);
        return List.copyOf(issues.values());
    }

    static boolean startsRule(List<Token> tokens, int i) {
        if (i + 3 >= tokens.size() || !tokens.get(i + 1).is(":")) return false;
        return switch (tokens.get(i + 3).text) {
            case "<=", "<=>", "/<=", "=>" -> true;
            default -> false;
        };
    }

    private static void conflict(Map<Integer, Finding> issues, Rule a, Rule b) {
        String why = a.exclude != b.exclude
                ? "TWOL conflict — " + a.center.text + " is both required and forbidden in this context"
                : "TWOL conflict — " + a.center.text + " and " + b.center.text + " forced in the same context";
        link(issues, a, b, why);
        link(issues, b, a, why);
    }

    private static void link(Map<Integer, Finding> issues, Rule a, Rule b, String why) {
        issues.putIfAbsent(a.begin, new Finding(a.begin, a.end, a.center, TWOL_CONFLICT, why,
                List.of(new Evidence("Other rule · " + b.center.text, b.center))));
    }

    /** Only flat conjunctions of literal atoms. Optional, complemented and
     * alternative paths must not turn a single empty branch into a warning. */
    private static Finding impossible(List<Token> ctx, int gap, int begin, int end, Token center,
                                      Map<String, Members> sets, Set<String> known) {
        var evidence = new ArrayList<Evidence>();
        evidence.add(new Evidence("Rule centre · " + center.text, center));
        for (int j = 0; j < ctx.size(); j++) {
            var t = ctx.get(j);
            if (t.is(".#.") && (j > 0 && j < gap || j > gap && j < ctx.size() - 1)
                    && ctx.stream().noneMatch(p -> p.is(":") || p.is("[") || p.is("]") || p.is("&"))) {
                return new Finding(begin, end, t, IMPOSSIBLE_CONTEXT,
                        "Impossible context — a required symbol lies beyond the word boundary", evidence);
            }
            if (!t.is("[") || j + 4 >= ctx.size() || !ctx.get(j+2).is("&") || !ctx.get(j+4).is("]"))
                continue;
            if (j > 0 && ctx.get(j-1).is(":") || j+5 < ctx.size() && ctx.get(j+5).is(":")) continue;
            var left = ctx.get(j+1);
            var right = ctx.get(j+3);
            var a = members(left, sets, known);
            var b = members(right, sets, known);
            if (a == null || b == null || !Collections.disjoint(a.values, b.values)) continue;
            for (var set : List.of(a, b)) if (set.name != null)
                evidence.add(new Evidence("Set · " + set.name.text, set.name));
            var intersection = new Token(left.text + " & " + right.text, t.start, ctx.get(j+4).end);
            return new Finding(begin, end, intersection, IMPOSSIBLE_CONTEXT,
                    "Impossible context — " + intersection.text + " is empty", List.copyOf(evidence));
        }
        return null;
    }

    private static Members members(Token t, Map<String, Members> sets, Set<String> known) {
        if (literal(t, known) && !t.is("0")) return new Members(null, Set.of(t.text));
        return sets.get(t.text);
    }

    private static Map<String, Members> simpleSets(List<Token> ts, Set<String> known) {
        Map<String, Members> result = new HashMap<>();
        Set<String> seen = new HashSet<>();
        boolean inSets = false;
        for (int i = 0; i < ts.size(); i++) {
            Token name = ts.get(i);
            if (name.is("Sets")) { inSets = true; continue; }
            if (name.is("Definitions") || name.is("Rules")) inSets = false;
            if (!inSets || i+1 >= ts.size() || !ts.get(i+1).is("=")) continue;
            known.add(name.text);
            while (++i < ts.size() && !ts.get(i).is(";")) { /* collect names before resolving members */ }
        }
        inSets = false;
        for (int i = 0; i < ts.size(); i++) {
            Token name = ts.get(i);
            if (name.is("Sets")) { inSets = true; continue; }
            if (name.is("Definitions") || name.is("Rules")) inSets = false;
            if (!inSets || i+1 >= ts.size() || !ts.get(i+1).is("=")) continue;
            boolean valid = seen.add(name.text);
            var values = new LinkedHashSet<String>();
            for (i += 2; i < ts.size() && !ts.get(i).is(";"); i++) {
                var t = ts.get(i);
                if (!(literal(t, known) || t.text.startsWith("%")) || t.is("0")) valid = false;
                values.add(t.text);
            }
            if (valid && !values.isEmpty() && i < ts.size()) result.put(name.text, new Members(name, values));
            else result.remove(name.text);
        }
        return result;
    }

    static boolean literal(Token t, Set<String> known) {
        return !known.contains(t.text) && symbol(t)
                && (t.text.codePointCount(0, t.text.length()) == 1
                    || t.text.startsWith("%{") && t.text.endsWith("%}"));
    }

    private static boolean symbol(Token t) {
        int cp = t.text.codePointAt(0);
        int kind = Character.getType(cp);
        return Character.isLetterOrDigit(cp) || cp == '%' || kind == Character.NON_SPACING_MARK
                || kind == Character.COMBINING_SPACING_MARK || kind == Character.ENCLOSING_MARK
                || cp > 127 && kind == Character.OTHER_PUNCTUATION;
    }

    private static final String SPECIAL = ":;_[]=!\"&|()~*+?-\\<>/{}^$";
    private static List<Token> scan(String s, int start, int end, Runnable cancel) {
        List<Token> result = new ArrayList<>();
        for (int i = start; i < end;) {
            if ((result.size() & 1023) == 0) cancel.run();
            char c = s.charAt(i);
            int begin = i++;
            if (Character.isWhitespace(c)) continue;
            if (c == '!') {
                while (i < end && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
                continue;
            }
            if (c == '"') {
                while (i < end && s.charAt(i) != '\n') {
                    char ch = s.charAt(i++);
                    if (ch == '"') break;
                    if (ch == '%' && i < end) i++;
                }
                result.add(new Token("\"", begin, i));
                continue;
            }
            if (s.startsWith("<=>", begin) || s.startsWith("/<=", begin)) i = begin + 3;
            else if (s.startsWith("<=", begin) || s.startsWith("=>", begin)) i = begin + 2;
            else if (SPECIAL.indexOf(c) < 0) {
                i = begin;
                while (i < end && !Character.isWhitespace(s.charAt(i)) && SPECIAL.indexOf(s.charAt(i)) < 0)
                    i += s.charAt(i) == '%' && i+1 < end ? 2 : 1;
            }
            result.add(new Token(s.substring(begin, i), begin, i));
        }
        return result;
    }
}
