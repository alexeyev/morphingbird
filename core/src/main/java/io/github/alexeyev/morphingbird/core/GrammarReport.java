package io.github.alexeyev.morphingbird.core;

import java.util.List;

/** Presentation-neutral result. Every row can be opened in a source editor. */
public record GrammarReport(String title, String summary, List<Step> steps, List<SymbolIndex.Loc> upstream) {
    public record Step(String label, SymbolIndex.Loc location) {}
    public GrammarReport(String title, String summary, List<Step> steps) {
        this(title, summary, steps, List.of());
    }
    public GrammarReport {
        steps = List.copyOf(steps);
        upstream = List.copyOf(upstream);
    }
    public static GrammarReport unavailable(String reason) {
        return new GrammarReport("Morphingbird", reason, List.of());
    }
}
