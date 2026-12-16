package io.github.alexeyev.morphingbird.core;

import java.util.*;
import java.util.regex.Pattern;

/** Literal stems for explicit navigation and example lookup. No language-specific guesses. */
public final class LexcExamples {
    private LexcExamples() {}
    private static final Pattern WORD = Pattern.compile("[\\p{L}][\\p{L}\\p{M}'’\\-]{0,127}");
    private static final Pattern CLASS = Pattern.compile("[\\p{L}\\p{N}_+.-]{1,128}");
    public record Example(String lemma, String surface, String section, String continuation,
                          int offset, int reference, int declaration) {
        public String draft(String word) {
            if (!WORD.matcher(word).matches() || !lemma.equals(surface)
                    || !CLASS.matcher(continuation).matches() || word.equals(lemma)) return "";
            return word + ":" + word + " " + continuation + " ;";
        }
        @Override public String toString() {
            return lemma + (surface.equals(lemma) ? "" : ":" + surface) + "   ·   " + section + " → " + continuation;
        }
    }

    public static String lemma(String input) {
        String text = input.strip();
        if (text.startsWith("^")) text = text.substring(1);
        int end = text.indexOf('<');
        if (end >= 0) text = text.substring(0, end);
        return WORD.matcher(text).matches() ? text : "";
    }

    private static int shared(String a, String b, boolean suffix) {
        int i = 0;
        while (i < Math.min(a.length(), b.length()) && a.charAt(suffix ? a.length()-1-i : i)
                == b.charAt(suffix ? b.length()-1-i : i)) i++;
        return i;
    }

    private record Ranked(int score, Example example) {}
    private static final Comparator<Ranked> BEST = Comparator.comparingInt(Ranked::score).reversed()
            .thenComparing(r -> r.example.lemma).thenComparingInt(r -> r.example.offset);

    /** Exact hits first, then literal analogues with similar endings or beginnings.
     * A user can restrict the search to a source lexicon or continuation class. */
    public static List<Example> search(String source, String query, String group, Runnable cancel) {
        String key = lemma(query).toLowerCase(Locale.ROOT);
        if (key.isBlank() && group.isBlank()) return List.of();
        var groupKey = group.strip().toLowerCase(Locale.ROOT);
        var model = LexcParser.parse(source, cancel);
        Map<String,Integer> declarations = new HashMap<>();
        for (var lex : model.lexicons) declarations.merge(lex.name, lex.nameStart, (a,b) -> -1);
        var best = new PriorityQueue<>(BEST.reversed());
        int n = 0;
        for (var lex : model.lexicons) for (var e : lex.entries) {
            if ((n++ & 255) == 0) cancel.run();
            if (e.continuation == null || e.continuationStart <= e.lineStart || !e.tags.isEmpty()
                    || !e.archiphonemes.isEmpty() || e.flags == null || !e.flags.isEmpty()) continue;
            if (!groupKey.isEmpty() && !lex.name.toLowerCase(Locale.ROOT).contains(groupKey)
                    && !e.continuation.toLowerCase(Locale.ROOT).contains(groupKey)) continue;
            String raw = source.substring(e.lineStart, e.continuationStart).stripTrailing();
            int split = SourceTrace.separator(raw);
            if (split == -2) continue;
            String upper = SourceTrace.decode(split < 0 ? raw : raw.substring(0, split));
            String lower = split < 0 ? upper : SourceTrace.decode(raw.substring(split + 1));
            if (!WORD.matcher(upper).matches() || !WORD.matcher(lower).matches()) continue;
            String candidate = upper.toLowerCase(Locale.ROOT);
            boolean exact = candidate.equals(key);
            if (!exact && (!upper.equals(lower) || e.continuation.equals("#"))) continue;
            int score = exact ? 10000 : 10 * shared(key, candidate, true) + 7 * shared(key, candidate, false)
                    - Math.min(30, Math.abs(key.length() - candidate.length()));
            if (!declarations.containsKey(e.continuation)) score -= 50;
            if (best.size() == 30 && score < best.peek().score) continue;
            best.add(new Ranked(score, new Example(upper, lower, lex.name, e.continuation, e.lineStart,
                    e.continuationStart, declarations.getOrDefault(e.continuation, -1))));
            if (best.size() > 30) best.remove();
        }
        return best.stream().sorted(BEST).map(Ranked::example).toList();
    }

    /** Extract lemmas from a lexical test or the stored readings of a surface test. */
    public static Set<String> testLemmas(String input, String expected) {
        var result = new LinkedHashSet<String>();
        if (input.startsWith("^") && input.endsWith("$") && input.contains("<") && !input.contains("/")) {
            String value = lemma(input);
            if (!value.isEmpty()) result.add(value);
        } else if (WORD.matcher(input).matches()) {
            String token = "^" + input + "/";
            int from = expected.indexOf(token);
            if (from >= 0) {
                int end = expected.indexOf('$', from);
                if (end > from && end - from < 32768) {
                    for (var entry : expected.substring(from + token.length(), end).split("/")) {
                        if (!entry.contains("<")) continue;
                        String value = lemma(entry);
                        if (!value.isEmpty()) result.add(value);
                    }
                }
            }
        }
        return result;
    }
}
