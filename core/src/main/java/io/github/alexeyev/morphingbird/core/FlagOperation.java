package io.github.alexeyev.morphingbird.core;

import java.util.*;
import java.util.regex.Pattern;

/** An explicit lexc flag. Only a declared multichar symbol acts as a flag. */
record FlagOperation(String spelling, String feature, String value, int start) {
    private static final Pattern FLAG = Pattern.compile(
            "@([PNRDCU])\\.([\\p{L}\\p{N}_-]+)(?:\\.([\\p{L}\\p{N}_-]+))?@");

    static FlagOperation parse(String raw, int start) {
        var m = FLAG.matcher(raw);
        if (!m.matches()) return null;
        if (m.group(3) == null && "PNU".indexOf(raw.charAt(1)) >= 0) return null;
        if (m.group(3) != null && raw.charAt(1) == 'C') return null;
        return new FlagOperation(raw, m.group(2), m.group(3), start);
    }

    /** null means an opaque operation. Never infer failure across unknown effects. */
    static List<FlagOperation> read(List<LexcToken> tokens) {
        List<FlagOperation> left = new ArrayList<>(), right = new ArrayList<>();
        boolean lower = false;
        for (int i = 0; i < tokens.size() - 1; i++) {
            var tok = tokens.get(i);
            if (tok.kind == LexcToken.Kind.COLON) { lower = true; continue; }
            if (tok.kind != LexcToken.Kind.IDENTIFIER) continue;
            String s = tok.text;
            for (int j = 0; j < s.length(); j++) {
                if (s.charAt(j) == '%') { j++; continue; }
                if (s.charAt(j) == '<') return null; // embedded regular expression
                if (s.charAt(j) != '@') continue;
                int stop = s.indexOf('@', j + 1);
                if (stop < 0) return null;
                var op = parse(s.substring(j, stop + 1), tok.start + j);
                if (op == null) return null;
                (lower ? right : left).add(op);
                j = stop;
            }
        }
        if (lower) {
            if (left.size() != right.size()) return null;
            for (int i = 0; i < left.size(); i++)
                if (!left.get(i).spelling.equals(right.get(i).spelling)) return null;
        }
        return List.copyOf(left);
    }

    record Setting(String value, boolean negative) {
        @Override public String toString() { return negative ? "excludes " + value : "is " + value; }
    }

    /** Mutates a private scratch copy. Negative settings count as set for R.F and D.F. */
    boolean apply(Map<String, Setting> state) {
        Setting old = state.get(feature);
        boolean same = old != null && old.value.equals(value);
        return switch (spelling.charAt(1)) {
            case 'R' -> value == null ? old != null : same && !old.negative;
            case 'D' -> value == null ? old == null : !same || old.negative;
            case 'C' -> { state.remove(feature); yield true; }
            case 'U' -> {
                if (old != null && same == old.negative) yield false;
                state.put(feature, new Setting(value, false));
                yield true;
            }
            case 'P', 'N' -> {
                state.put(feature, new Setting(value, spelling.charAt(1) == 'N'));
                yield true;
            }
            default -> throw new IllegalStateException(spelling);
        };
    }
}
