package io.github.alexeyev.morphingbird.core;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class GrammarAnalysisTest {
    private static final Runnable RUN = () -> {};
    private static SymbolIndex index(String src) {
        var i = new SymbolIndex();
        i.addLexc("a", LexcParser.parse(src));
        return i;
    }
    private static List<String> find(SymbolIndex i, SymbolIndex.Diagnostic.Kind kind) {
        return i.validate().stream().filter(d -> d.kind == kind).map(d -> d.symbol).toList();
    }
    private static String labels(GrammarReport r) {
        return String.join("\n", r.steps().stream().map(GrammarReport.Step::label).toList());
    }

    @Test void disconnectedAndNonProductiveAreDifferent() {
        String src = "LEXICON Root\nok # ; stuck A ;\nLEXICON A\nB ;\nLEXICON B\nA ;\n"
                + "LEXICON Detached\ncat # ; dog # ;\nLEXICON Orphan\nOrphan ;";
        var i = index(src);
        assertEquals(List.of("Detached", "Orphan"), find(i, UNREACHABLE_LEXICON));
        assertEquals(List.of("A", "B"), find(i, DEAD_END));
        var bad = i.explain("a", src.indexOf("stuck"), RUN);
        assertTrue(labels(bad).contains("Cycle returns to A"));
        assertTrue(bad.title().contains("Dead end"));
        var unused = i.explain("a", src.indexOf("cat"), RUN);
        assertTrue(unused.title().contains("Unreachable"));
        assertTrue(i.validate().stream().anyMatch(d -> d.message.contains("2 entries")));
        assertTrue(unused.steps().stream().anyMatch(s -> s.location().start == src.indexOf("cat")));
    }

    @Test void cyclesWithExitsAndUnresolvedEscapesAreSafe() {
        assertTrue(index("LEXICON Root\nA ;\nLEXICON A\nRoot ; End ;\nLEXICON End\n# ;").validate().isEmpty());
        var i = index("LEXICON Root\nA ;\nLEXICON A\nRoot ; Missing ;");
        assertEquals(List.of("Missing"), find(i, UNRESOLVED_CONTINUATION));
        assertTrue(find(i, DEAD_END).isEmpty());
        assertTrue(i.explain("a", 8, RUN).title().contains("unknown"));
        var empty = index("LEXICON Root\nA ;\nLEXICON A\n");
        assertEquals(List.of("Root", "A"), find(empty, DEAD_END));
        assertTrue(labels(empty.explain("a", 9, RUN)).contains("Empty lexicon"));
    }

    @Test void scopeAndIncompleteEditsSuppressInvalidClaims() {
        var i = index("LEXICON Root\nA ;\nLEXICON A\nA ;\nLEXICON Lost\nA");
        assertTrue(i.validate().isEmpty());
        assertTrue(i.explain("a", 9, RUN).summary().contains("incomplete"));
        assertTrue(index("LEXICON Part\nPart ;").validate().isEmpty());
        assertTrue(index("LEXICON Root\nA ;\nLEXICON A\nA ;\nLEXICON A\n# ;")
                .explain("a", 9, RUN).summary().contains("Multiple"));
        var main = index("LEXICON Root\nA ;\nLEXICON A\nA ;");
        main.addLexc("b", LexcParser.parse("LEXICON Root\nA ;\nLEXICON A\n# ;"));
        main.addLexc("c", LexcParser.parse("LEXICON Loose\n# ;"));
        assertEquals(List.of("Root", "A"), find(main, DEAD_END));
        assertTrue(find(main, UNREACHABLE_LEXICON).isEmpty());
        assertTrue(main.explain("c", 10, RUN).steps().isEmpty());
    }

    @Test void targetsWithSameNamesUseDifferentFlagAndExitPaths() {
        var i = new SymbolIndex();
        String input = "LEXICON Root\nN ;";
        for (String x : List.of("x", "y")) i.addLexc("/m/"+x+".lexc", LexcParser.parse(input));
        i.addLexc("/m/a.lexc", LexcParser.parse("LEXICON N\nN ;"));
        i.addLexc("/m/b.lexc", LexcParser.parse("LEXICON N\nn # ;"));
        i.addMakefile("/m", "x.hfst: x.lexc a.lexc\n\thfst-lexc $^ -o $@\n"
                + "y.hfst: y.lexc b.lexc\n\thfst-lexc $^ -o $@\n");
        assertEquals(List.of("Root", "N"), find(i, DEAD_END));
        assertTrue(i.validateFile("/m/y.lexc", RUN).isEmpty());
        assertTrue(i.explain("/m/y.lexc", 8, RUN).steps().stream()
                .anyMatch(s -> s.location().file.equals("/m/b.lexc")));
    }

    @Test void impactIsForSelectedEntryAndItsDependenciesOnly() {
        String base = "LEXICON Root\nStems ;\nLEXICON Stems\nкитеп N ;\nалма N ;\nоку V ;";
        String parts = "LEXICON N\n%<n%>: Case ;\nLEXICON Case\n%<dat%>:ге # ;\nLEXICON V\n%<v%>: # ;";
        var i = index(base);
        var part = new SymbolIndex();
        part.addLexc("b", LexcParser.parse(parts));
        i = SymbolIndex.join(List.of(i, part));
        var entry = i.explain("a", base.indexOf("китеп"), RUN);
        assertTrue(labels(entry).contains("Possible tag · <dat>"));
        assertFalse(labels(entry).contains("<v>"));
        assertFalse(labels(entry).contains("→ V"));
        var impact = i.explain("b", parts.indexOf("%<dat"), RUN);
        assertTrue(impact.summary().contains("4 upstream entries"), impact.summary());
        var offsets = impact.steps().stream().filter(s -> s.location().file.equals("a"))
                .map(s -> s.location().start).toList();
        assertTrue(offsets.containsAll(List.of(base.indexOf("китеп"), base.indexOf("алма"))));
        assertFalse(offsets.contains(base.indexOf("оку")));
        assertTrue(impact.title().contains("path to #"));
    }

    private static final String DECL = "Multichar_Symbols\n@P.F.a@ @P.F.b@ @N.F.a@ @R.F.b@ @R.F.a@ "
            + "@D.F.a@ @U.F.a@ @U.F.b@ @D.F@ @R.F@ @C.F@\nLEXICON Root\n";
    private static List<String> blocked(String body) {
        return find(index(DECL + body), FLAG_CONTRADICTION);
    }

    @Test void flagWitnessIncludesSetterAndExactFailingOffset() {
        String head = DECL + "cat@P.F.a@ Infl ;";
        String tail = "LEXICON Infl\n@R.F.b@ # ;\n@R.F.a@ # ;";
        var i = index(head);
        i.addLexc("b", LexcParser.parse(tail));
        assertEquals(List.of("@R.F.b@"), find(i, FLAG_CONTRADICTION));
        var d = i.validate().getFirst();
        assertEquals("@R.F.b@", tail.substring(d.loc.start, d.loc.end));
        var r = i.explain("b", d.loc.start, RUN);
        assertTrue(labels(r).contains("F is a"), labels(r));
        assertEquals(head.indexOf("cat"), r.steps().getFirst().location().start);
        assertEquals("a", r.steps().getFirst().location().file);
    }

    @Test void laterSuccessfulAlternativeOrLoopCancelsRejection() {
        assertTrue(blocked("@P.F.a@ N ; X ;\nLEXICON X\n@P.F.b@ N ;\nLEXICON N\n@R.F.b@ # ;").isEmpty());
        assertTrue(blocked("@P.F.a@ N ;\nLEXICON N\n@R.F.b@ # ; @P.F.b@ N ;").isEmpty());
        assertTrue(blocked("@P.F.a@@P.F.b@@R.F.b@ # ;").isEmpty());
        assertEquals(List.of("@R.F.b@"), blocked("@P.F.a@ N ;\nLEXICON N\n@R.F.b@ X ;\nLEXICON X\n@R.F.a@ # ;"));
    }

    @Test void negativeSettingsClearDisallowAndUnification() {
        assertEquals(List.of("@R.F@"), blocked("@R.F@ # ;"));
        assertEquals(List.of("@U.F.a@"), blocked("@N.F.a@@U.F.a@ # ;"));
        assertEquals(List.of("@U.F.b@"), blocked("@P.F.a@@U.F.b@ # ;"));
        assertTrue(blocked("@N.F.a@@R.F@@D.F.a@@U.F.b@@R.F.b@ # ;").isEmpty());
        assertTrue(blocked("@P.F.a@@C.F@@D.F@@U.F.b@ # ;").isEmpty());
        assertEquals(List.of("@D.F.a@"), blocked("@P.F.a@@D.F.a@ # ;"));
        assertEquals(List.of("@D.F@"), blocked("@N.F.a@@D.F@ # ;"));
    }

    @Test void respectEscapesCommentsWeightsMirroringAndDeclarations() {
        assertTrue(blocked("! @R.F.a@ # ;\nx # \"@R.F.a@\" ;\n%@R.F.a%@ # ;").isEmpty());
        assertTrue(find(index("LEXICON Root\n@R.F.a@ # ;"), FLAG_CONTRADICTION).isEmpty());
        assertEquals(List.of("@R.F.b@"), blocked("x@P.F.a@:x@P.F.a@ N ;\nLEXICON N\n@R.F.b@:@R.F.b@ # ;"));
        assertTrue(blocked("x:@P.F.a@ N ;\nLEXICON N\n@R.F.b@ # ;").isEmpty());
        assertTrue(blocked("< [ @P.F.b@ ] > N ;\nLEXICON N\n@R.F.b@ # ;").isEmpty());
    }

    @Test void flagBudgetDiscardsPartialResultsWithoutDiscardingStructure() {
        var src = new StringBuilder("Multichar_Symbols\n@R.X.a@\n");
        for (int i=0; i<14; i++) src.append("@P.F").append(i).append(".x@ ");
        src.append("\nLEXICON Root\n@R.X.a@ # ;\n");
        for (int i=0; i<14; i++) src.append("@P.F").append(i).append(".x@ Root ;\n");
        src.append("Loop ;\nLEXICON Loop\nLoop ;");
        var i = index(src.toString());
        assertTrue(find(i, FLAG_CONTRADICTION).isEmpty());
        assertEquals(List.of("Loop"), find(i, DEAD_END));
        assertTrue(i.explain("a", src.indexOf("Root"), RUN).summary().contains("limit"));
    }

    @Test void cancellationDoesNotPoisonTheCacheAndNewInputInvalidatesIt() {
        String text = "LEXICON Root\n" + "stem N ;\n".repeat(8000) + "LEXICON N\nN ;";
        var i = index(text);
        var calls = new AtomicInteger();
        assertThrows(CancellationException.class, () -> i.validateFile("a", () -> {
            if (calls.incrementAndGet() == 11) throw new CancellationException();
        }));
        assertEquals(2, i.validate().size());
        assertSame(i.validateFile("a", RUN), i.validateFile("a", RUN));
        i.addLexc("b", LexcParser.parse("LEXICON Extra\n# ;"));
        assertEquals(List.of("Extra"), find(i, UNREACHABLE_LEXICON));
        assertThrows(CancellationException.class, () -> LexcParser.parse(text, () -> {throw new CancellationException();}));
    }

    @Test void fullUpstreamListSurvivesPreviewLimit() {
        String text = "LEXICON Root\n" + "stem N ;\n".repeat(20_000) + "LEXICON N\nn # ;";
        var r = index(text).explain("a", text.lastIndexOf("n #"), RUN);
        assertTrue(r.steps().size() < 50);
        assertEquals(20_000, r.upstream().size());
        assertEquals(text.lastIndexOf("stem N"), r.upstream().getLast().start);
    }

    @Test void longChainUsesNoRecursionAndBoundsPopup() {
        StringBuilder s = new StringBuilder("LEXICON Root\nN0 ;\n");
        for (int k=0; k<10000; k++) s.append("LEXICON N").append(k).append("\nN").append(k+1).append(" ;\n");
        s.append("LEXICON N10000\n# ;");
        var i = index(s.toString());
        assertTrue(i.validate().isEmpty());
        var r = i.explain("a", s.lastIndexOf("#"), RUN);
        assertTrue(r.steps().size() < 100);
        assertTrue(r.title().contains("omitted"));
    }

    private static SymbolIndex twol(String src) {
        var i = new SymbolIndex();
        i.addTwol("r.twolc", TwolModel.parse(src));
        return i;
    }

    private static final String RULES = "Alphabet\na b x y %{G%}:g %{G%}:k ;\n"
            + "Sets\nV = a ;\nC = b x ;\nRules\n";

    @Test void opposingDemandsLinkBothSourcesAndNormalizeTrivia() {
        String text = RULES + "\"one\" %{G%}:g <= a _ ;\n\"two\" %{G%}:k <=> ! note\n  a  _ ;";
        var i = twol(text);
        assertEquals(List.of("%{G%}:g","%{G%}:k"), find(i, TWOL_CONFLICT));
        var r = i.explain("r.twolc", text.indexOf("two"), RUN);
        assertEquals(2, r.steps().size());
        assertEquals(text.indexOf("%{G%}:g <="), r.steps().getLast().location().start);
        assertEquals(CompilerRunner.Kind.TWOL, CompilerRunner.kindForFile("x.twolc"));
    }

    @Test void requireAndForbidSamePair() {
        var i = twol(RULES + "x:y <= _ ; x:y /<= _ ;");
        assertEquals(2, find(i, TWOL_CONFLICT).size());
        assertTrue(find(twol(RULES + "x:y <= _ ; x:x /<= _ ;"), TWOL_CONFLICT).isEmpty());
    }

    @Test void impossibleSetIntersectionAndInteriorBoundaryHaveWitnesses() {
        String text = RULES + "\"empty\" x:y => [ V & C ] _ ;\n\"boundary\" x:y <= a .#. _ ;";
        var i = twol(text);
        assertEquals(List.of("V & C",".#."), find(i, IMPOSSIBLE_CONTEXT));
        var r = i.explain("r.twolc", text.indexOf("empty"), RUN);
        assertEquals(4, r.steps().size());
        assertEquals(text.indexOf("C ="), r.steps().getLast().location().start);
        assertTrue(find(twol(text.replace("b x ;","a x ;").replace("a .#.",".#. a")), IMPOSSIBLE_CONTEXT).isEmpty());
    }

    @Test void neverInferConflictsFromDifferentContextsOrComplexRules() {
        String text = RULES + "\"x:y <= _ ;\" x:x <= a _ ;\n"
                + "! x:y <= a _ ;\nx:y <= b _ ;\nx:y => a _ ;\n"
                + "x:y <= a _ ; except b _ ;\nx:y <= a _ ; where y in (a b) ;\n"
                + "x:y <= a _ ; b _ ;\nC:y <= a _ ;\n"
                + "x:y <= [ V & C ] | a _ ;\nx:y <= ( [ V & C ] ) _ ;\n"
                + "x:y <= a _ ";
        assertTrue(twol(text).validate().isEmpty(), () -> twol(text).validate().toString());
        assertTrue(twol(RULES+"x:y <= %! _ ;\nx:x <= %; _ ;").validate().isEmpty());
    }
}
