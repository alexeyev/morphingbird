package io.github.alexeyev.morphingbird.core;

import java.util.*;
import io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic;

/** Keep every source location available even when highlighters are condensed. */
public record FileDiagnostics(List<Group> groups, int total, String coverage) {
    public record Group(Diagnostic first, List<Diagnostic> occurrences) {}
    private record Key(Diagnostic.Kind kind, String symbol, int site) {}
    private static final int LIMIT = 200;

    static FileDiagnostics of(List<Diagnostic> findings, String coverage, Runnable cancel) {
        var grouped = new LinkedHashMap<Key, List<Diagnostic>>();
        int count = 0;
        for (var d : findings) {
            if ((++count & 1023) == 0) cancel.run();
            int site = switch (d.kind) {
                case UNDECLARED_TAG, UNRESOLVED_ARCHIPHONEME, UNRESOLVED_CONTINUATION -> -1;
                default -> d.loc.start; // Keep distinct rule pairs and flag witnesses.
            };
            grouped.computeIfAbsent(new Key(d.kind, d.symbol, site), k -> new ArrayList<>()).add(d);
        }
        var groups = new ArrayList<Group>(grouped.size());
        for (var values : grouped.values()) {
            if ((++count & 1023) == 0) cancel.run();
            groups.add(new Group(values.getFirst(), List.copyOf(values)));
        }
        groups.sort(Comparator.comparing((Group g) -> g.first.severity)
                .thenComparingInt(g -> switch (g.first.kind) {
                    case DEAD_END, FLAG_CONTRADICTION, TWOL_CONFLICT, IMPOSSIBLE_CONTEXT -> 0;
                    default -> 1;
                }).thenComparingInt(g -> g.first.loc.start));
        return new FileDiagnostics(List.copyOf(groups), findings.size(), coverage);
    }

    public static List<Diagnostic> inline(List<Diagnostic> findings, Runnable cancel) {
        if (findings.size() <= LIMIT) return findings;
        var report = of(findings, "", cancel);
        var result = new ArrayList<Diagnostic>();
        for (var group : report.groups) {
            if (result.size() == LIMIT) break;
            var d = group.first;
            int count = group.occurrences.size();
            String note = count > 1 ? " · " + count + " occurrences" : "";
            if (result.isEmpty() && report.groups.size() > LIMIT)
                note += " · Showing " + LIMIT + " of " + report.groups.size() + " groups";
            if (!note.isEmpty()) note += " · See Grammar Diagnostics";
            result.add(note.isEmpty() ? d : new Diagnostic(d.severity, d.message + note, d.loc, d.kind, d.symbol, true));
        }
        return List.copyOf(result);
    }
}
