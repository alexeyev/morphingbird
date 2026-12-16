package io.github.alexeyev.morphingbird.core;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;

class SharedTargetTest {
    private static final String BUILD = """
            LEXC := hfst-lexc
            BASE = ./root.lexc
            EAST = $(BASE) east.lexc
            east.hfst: $(EAST) stamp.txt
            \t@cat $(EAST) | $(LEXC) -o $@
            west.hfst: $(BASE) west.lexc
            \t$(LEXC) -o $@ $^
            """;
    private static final String ROOT = "/m/root.lexc";
    private static final String STEM = "LEXICON Root\nstem Slot ;\nLEXICON End\n# ;\n";
    private static final String SLOT = "LEXICON Slot\nEnd ;\n";

    private static SymbolIndex source(String name, String text) {
        var part = new SymbolIndex();
        part.addLexc("/m/" + name + ".lexc", LexcParser.parse(text));
        return part;
    }

    private static SymbolIndex index(String west) {
        var make = new SymbolIndex();
        make.addMakefile("/m", BUILD);
        return SymbolIndex.join(List.of(source("east", SLOT), make, source("west", west), source("root", STEM)));
    }

    @Test void expandCommandsBeforeIdentifyingInputs() {
        var expected = List.of(Set.of("root.lexc", "east.lexc"), Set.of("root.lexc", "west.lexc"));
        assertEquals(expected, BuildGraphModel.lexcUnits(BUILD));
        assertEquals(expected, BuildGraphModel.lexcUnits(BUILD.replace("$(LEXC) -o $@ $^", "cat $^ | hfst-lexc -o $@")
                .replace("\n", "\r\n")));
        assertTrue(BuildGraphModel.build("", BUILD, List.of()).nodes.containsKey("tool:hfst-lexc:east.hfst"));
        for (String input : List.of("cat $^ | grep -v X", "cat $(UNKNOWN)", "cat *.lexc", "echo $^",
                "cat a.lexc && cat b.lexc", "cat ../outside.lexc", "cat a.lexc | sed s/x/y/"))
            assertTrue(BuildGraphModel.lexcUnits("t.hfst: a.lexc b.lexc\n\t" + input + " | hfst-lexc -o $@").isEmpty(), input);
    }

    @Test void compilerOptionValuesAreNotSourceFiles() {
        var expected = List.of(Set.of("root.lexc", "east.lexc"), Set.of("root.lexc", "west.lexc"));
        for (String option : List.of("-v --format foma", "-f foma", "--format=foma",
                "-x false -X flag-is-epsilon", "--xfst flag-is-epsilon --xerox-composition true")) {
            assertEquals(expected, BuildGraphModel.lexcUnits(BUILD.replace("$(LEXC)", "$(LEXC) " + option)), option);
        }
        String generated = "LANG = ab\n.deps/$(LANG).bin: .deps/$(LANG).lexc\n\thfst-lexc -v --format foma $< -o $@\n";
        assertEquals(List.of(Set.of(".deps/ab.lexc")), BuildGraphModel.lexcUnits(generated));
        assertTrue(BuildGraphModel.lexcUnits("out: a.lexc\n\thfst-lexc $< --format").isEmpty());
    }

    @Test void twoValidDestinationsAndOneCommonDeclaration() {
        var i = index(SLOT);
        assertTrue(i.validate().isEmpty(), () -> i.validate().toString());
        var hits = i.lexiconDefinitions("Slot", ROOT);
        assertEquals(List.of("/m/east.lexc", "/m/west.lexc"), hits.stream().map(loc -> loc.file).toList());
        assertNull(i.lexiconDefinition("Slot", ROOT));
        for (var hit : hits) {
            assertEquals(ROOT, i.lexiconUsages("Slot", hit).getFirst().file);
            assertSame(hit, i.lexiconDefinition("Slot", hit.file));
            assertTrue(i.lexiconRenameSites("Slot", hit.file).isEmpty());
        }
        assertEquals(ROOT, i.lexiconDefinition("End", ROOT).file);
        assertEquals(3, i.lexiconRenameSites("End", ROOT).size());
        assertEquals(3, i.explain(ROOT, STEM.indexOf("End"), () -> {}).upstream().size());
    }

    @Test void anotherTargetCannotSupplyAMissingOrDuplicateDefinition() {
        for (String broken : List.of("LEXICON Other\nEnd ;", SLOT + SLOT)) {
            var i = index(broken);
            var errors = i.validate().stream().filter(d -> d.kind == UNRESOLVED_CONTINUATION).toList();
            assertEquals(1, errors.size());
            var d = errors.getFirst();
            assertEquals(STEM.indexOf("Slot"), d.loc.start);
            assertTrue(d.message.contains("west.hfst"));
            assertFalse(d.message.contains("east.hfst"));
            assertNull(i.lexiconDefinition("Slot", ROOT));
            assertTrue(i.lexiconRenameSites("Slot", "/m/east.lexc").isEmpty());
        }
    }

    @Test void equivalentRecipesProduceOneWarning() {
        var i = source("root", "LEXICON Root\n# ;\nLEXICON Unused\n# ;");
        i.addMakefile("/m", "all:\n\thfst-lexc root.lexc -o test.hfst\n"
                + "compile: root.lexc\n\tcat $< | hfst-lexc -o test.hfst\n");
        assertEquals(1, i.validate().stream().filter(d -> d.kind == UNREACHABLE_LEXICON).count());
    }

    @Test void incompleteTargetDoesNotHideTheOtherPath() {
        var make = new SymbolIndex();
        make.addMakefile("/m", BUILD);
        var i = SymbolIndex.join(List.of(make, source("root", STEM), source("east", SLOT)));
        var report = i.explain(ROOT, STEM.indexOf("Slot"), () -> {});
        assertTrue(report.steps().stream().anyMatch(s -> s.label().contains("east.hfst")));
        assertTrue(report.summary().contains("west.hfst"));
        assertTrue(i.lexiconRenameSites("End", ROOT).isEmpty());
    }

    @Test void onlyOneTargetCanReachTheTerminal() {
        var i = index("LEXICON Slot\nSlot ;\n");
        var dead = i.validate().stream().filter(d -> d.kind == DEAD_END).toList();
        assertEquals(2, dead.size());
        assertTrue(dead.stream().anyMatch(d -> d.loc.file.equals(ROOT) && d.message.contains("west.hfst")));
        assertTrue(i.validateFile("/m/east.lexc", () -> {}).isEmpty());
        var report = i.explain(ROOT, STEM.indexOf("Slot"), () -> {});
        assertTrue(report.steps().stream().anyMatch(s -> s.label().contains("east.hfst") && s.label().contains("Structural path to #")));
        assertTrue(report.steps().stream().anyMatch(s -> s.label().contains("west.hfst") && s.label().contains("Dead end")));
    }
}
