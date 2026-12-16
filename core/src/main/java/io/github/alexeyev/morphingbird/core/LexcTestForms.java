package io.github.alexeyev.morphingbird.core;

import java.util.*;
import java.util.regex.Pattern;

/** Propose short lexical test inputs from one stem's continuation classes.
 * Surface spellings can only come from an explicit generator lookup. */
public final class LexcTestForms {
    private LexcTestForms() {}
    public record Sample(String lemma, List<String> classes, List<String> readings, boolean limited) {}
    private record State(String lexicon, String tags) {}
    private record Step(State state, int count, int sequence) {}
    private static final Pattern TAGS = Pattern.compile("(?:<[^<>\\s]{1,64}>){0,8}");

    private static String upper(String source, LexcModel.Entry e) {
        if (e.continuation == null || e.continuationStart < e.lineStart
                || e.flags == null || !e.flags.isEmpty()) return null;
        String raw = source.substring(e.lineStart, e.continuationStart).stripTrailing();
        int colon = SourceTrace.separator(raw);
        if (colon == -2) return null;
        return SourceTrace.decode(colon < 0 ? raw : raw.substring(0, colon));
    }

    public static Sample suggest(String source, String input, Runnable cancel) {
        String lemma = LexcExamples.lemma(input);
        if (lemma.isEmpty()) throw new IllegalArgumentException("Enter a single lemma.");
        var graph = new HashMap<String, List<LexcModel.Entry>>();
        var classes = new LinkedHashSet<String>();
        // Epsilon transitions cost nothing. A shallow suffix behind several such
        // transitions must still be considered before long derivational chains.
        var queue = new PriorityQueue<>(Comparator.comparingInt(Step::count).thenComparingInt(Step::sequence));
        var visited = new HashSet<State>();
        int sequence = 0, scanned = 0;
        boolean limited = false;
        for (var lex : LexcParser.parse(source, cancel).lexicons) {
            graph.computeIfAbsent(lex.name, k -> new ArrayList<>()).addAll(lex.entries);
            for (var e : lex.entries) {
                if ((++scanned & 255) == 0) cancel.run();
                if (!source.startsWith(lemma, e.lineStart)) continue;
                String text = upper(source, e);
                if (text == null || !text.startsWith(lemma)) continue;
                String tags = text.substring(lemma.length());
                if (!TAGS.matcher(tags).matches()) continue;
                if (classes.size() >= 32 || queue.size() >= 128) { limited = true; continue; }
                classes.add(e.continuation);
                var state = new State(e.continuation, tags);
                if (visited.add(state)) queue.add(new Step(state, tags(tags), sequence++));
            }
        }
        var results = new ArrayList<String>();
        int budget = 60_000;
        outer: while (!queue.isEmpty()) {
            cancel.run();
            var s = queue.remove().state();
            if (s.lexicon.equals("#")) {
                results.add(lemma + s.tags);
                if (results.size() == 96) { limited |= !queue.isEmpty(); break; }
                continue;
            }
            for (var e : graph.getOrDefault(s.lexicon, List.of())) {
                if ((--budget & 255) == 0) cancel.run();
                if (budget <= 0 || visited.size() >= 12_000) { limited = true; break outer; }
                String part = upper(source, e);
                if (part == null || !TAGS.matcher(part).matches()) continue;
                var next = new State(e.continuation, s.tags + part);
                int count = tags(next.tags);
                if (count > 8) { limited = true; continue; }
                if (visited.add(next)) queue.add(new Step(next, count, sequence++));
            }
        }
        return new Sample(lemma, List.copyOf(classes), List.copyOf(results), limited);
    }

    private static int tags(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '<') count++;
        return count;
    }
}
