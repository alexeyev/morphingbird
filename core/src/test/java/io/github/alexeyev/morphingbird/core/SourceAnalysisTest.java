package io.github.alexeyev.morphingbird.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CancellationException;

import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

final class SourceAnalysisTest {
    private static final Runnable RUN = () -> {};
    private static SymbolIndex lexc(String src) {
        var index = new SymbolIndex();
        index.addLexc("src", LexcParser.parse(src));
        return index;
    }
    private static SymbolIndex twol(String src) {
        var index = new SymbolIndex();
        index.addTwol("src", TwolModel.parse(src));
        return index;
    }
    private static List<String> symbols(SymbolIndex i, SymbolIndex.Diagnostic.Kind kind) {
        return i.validate().stream().filter(d -> d.kind == kind).map(d -> d.symbol).toList();
    }

    @Test void terminalEndAndContinuationEnd() {
        for (String tail : List.of("END", "END   \r\nIgnored ;", "END ! done\nBad ;")) {
            String src = "LEXICON Root\nEND ;\nLEXICON END\nEND:end # ;\n" + tail;
            var i = lexc(src);
            assertTrue(i.validate().isEmpty());
            assertFalse(i.explain("src", src.indexOf("END ;"), RUN).steps().isEmpty());
        }
        assertEquals(List.of("END"), symbols(lexc("LEXICON Root\nEND ;"), UNRESOLVED_CONTINUATION));
    }

    @Test void preserveCombiningMarkAndMalformedTagDelimiter() {
        var i = lexc("LEXICON Root\nq \u05b4NUM-DIGIT ;\n%<pl%<:x POSS/CL7_PL ;\nx 𐐀N ;");
        assertEquals(List.of("\u05b4NUM-DIGIT","POSS/CL7_PL","𐐀N"), symbols(i, UNRESOLVED_CONTINUATION));
    }

    private static final String FLAGS = "Multichar_Symbols\n@P.F.a@ @R.F.b@ @P.F.b@\nLEXICON Root\n";
    @Test void unknownBranchesDoNotHideIndependentFlagFailures() {
        var i = lexc(FLAGS + "x Missing ;\nx:@P.F.b@ X ;\n@P.F.a@ Y ;\n"
                + "LEXICON X\n@R.F.b@ # ;\nLEXICON Y\n@R.F.b@ # ;");
        assertEquals(List.of("@R.F.b@"), symbols(i, FLAG_CONTRADICTION));
        assertTrue(i.inspectFile("src", RUN).coverage().contains("Partial"));
    }

    @Test void incomingUncertainStateProtectsAllDescendants() {
        var i = lexc(FLAGS + "x:@P.F.b@ X ;\n@P.F.a@ Y ;\n"
                + "LEXICON X\nZ ;\nLEXICON Z\nY ;\nLEXICON Y\n@R.F.b@ # ;");
        assertTrue(symbols(i, FLAG_CONTRADICTION).isEmpty());
        assertTrue(lexc("LEXICON Root\nx Incomplete").inspectFile("src", RUN).coverage().contains("incomplete"));
    }

    @Test void xmlPositionsOnlyReferToActualTags() {
        String xml = "<?pi <s n='bad'/> ?><!DOCTYPE d [<!ENTITY x \"<s n='bad'/>\">]>\n<d>𐐀"
                + "<!-- <sdef n='bad'/><par n='bad'/> --><![CDATA[<pardef n='bad'/>]]>"
                + "<sdef z='>' n = 'noun'/><s n=\"noun\"/><pardef n = 'P'/><par n='P'/>"
                + "<!-- unfinished <s n='bad'/>";
        var m = DixModel.parse(xml);
        assertEquals(List.of(1,1,1,1), List.of(m.sdefs.size(), m.sUses.size(), m.pardefs.size(), m.parUses.size()));
        var d = m.sdefs.getFirst();
        assertEquals("noun", xml.substring(d.start, d.end));
        assertEquals("P", m.parUses.getFirst().name);
    }

    @Test void cg3SetNamesAndLiteralTagsAreDistinct() {
        String src = "MAPPINGS\nLIST %for%-prep = prep ;\nLIST a#b/c = n ; # comment\n"
                + "SET tiny = %for%-prep OR a#b/c ;\nSELECT tiny IF (-1 a#b/c) (1 (v sg)) ;";
        var m = Cg3Model.parse(src);
        assertEquals(List.of("%for%-prep","a#b/c","tiny"), m.definitions.stream().map(d -> d.name).toList());
        assertEquals(List.of("<prep>","<n>","<v>","<sg>"), m.tagRefs.stream().map(r -> r.canonical).toList());
        assertEquals(List.of("%for%-prep","a#b/c","tiny","a#b/c"), m.nameRefs.stream().map(r -> r.canonical).toList());
        var scan = new Cg3Scanner(src, 0, src.length(), 0);
        for (var kind = scan.next(); kind != null; kind = scan.next()) {
            var restart = new Cg3Scanner(src, scan.start(), src.length(), scan.state());
            assertEquals(kind, restart.next());
            assertEquals(scan.end(), restart.end());
            assertEquals(scan.word(), restart.word());
        }
    }

    @Test void angleBracketsInSetNamesAreKeptInContext() {
        var m = Cg3Model.parse("LIST <verb-part> = pp <tag> ; SELECT <verb-part> IF (-1 <verb-part>) ;");
        assertEquals(List.of("<pp>", "<tag>"), m.tagRefs.stream().map(r -> r.canonical).toList());
        assertEquals(List.of("<verb-part>", "<verb-part>"), m.nameRefs.stream().map(r -> r.canonical).toList());
    }

    @Test void condensedWarningsRetainAllLocations() {
        var i = lexc("LEXICON Root\n" + "x Missing ;\n".repeat(300) + "x More ;\n");
        var report = i.inspectFile("src", RUN);
        assertEquals(301, report.total());
        assertEquals(2, report.groups().size());
        assertEquals(300, report.groups().getFirst().occurrences().size());
        assertEquals(300, report.groups().getFirst().occurrences().stream().map(d -> d.loc.start).distinct().count());
        var inline = i.inlineDiagnostics("src", RUN);
        assertEquals(2, inline.size());
        assertTrue(inline.getFirst().message.contains("300 occurrences"));
        assertEquals(301, i.validateFile("src", RUN).size());
        var src = new StringBuilder("LEXICON Root\n");
        for (int k=0; k<220; k++) src.append("x N").append(k).append(" ;\n");
        var distinct = lexc(src.toString());
        assertEquals(200, distinct.inlineDiagnostics("src",RUN).size());
        assertEquals(220, distinct.inspectFile("src",RUN).groups().size());
    }

    private static final String ABC = "Alphabet\na b m n d e x y z %>:0 %{I%}:i %{W%}:w ;\n"
            + "Sets\nStops = b d ;\nNasal = n m ;\nRules\n";
    @Test void unequalLeftAndRightShareOneConcreteWitness() {
        String text = ABC + "\"one\" x:e <=> _ %>: %{I%}: ;\n\"two\" x:0 <=> :a %>: %{W%}: _ ;";
        var i = twol(text);
        assertEquals(List.of("x:e","x:0"), symbols(i, TWOL_CONFLICT));
        assertTrue(i.validate().getFirst().message.contains("a %>:0 %{W%}:w _ %>:0 %{I%}:i"));
        assertEquals(text.indexOf("x:e"), i.explain("src", text.indexOf("two"), RUN).steps().getLast().location().start);
    }

    @Test void matchedAndMixedExpandDifferentAssignments() {
        String head = ABC + "\"one\" Cx:0 <=> _ %>: :Cy ; where Cx in Nasal Cy in Stops ";
        String tail = " ;\n\"two\" m:n <=> _ %>: :b ;";
        assertTrue(symbols(twol(head+"matched"+tail), TWOL_CONFLICT).isEmpty());
        assertEquals(List.of("m:0","m:n"), symbols(twol(head+"mixed"+tail), TWOL_CONFLICT));
    }

    @Test void positiveOptionalPathsAndMustNotCrossBoundaries() {
        String start = ABC + "\"one\" x:y <= _ [ ( %>: ) ]* [ a | :b ] ;\n";
        assertEquals(2, symbols(twol(start+"\"two\" x:z <= _ %>: :b ;"), TWOL_CONFLICT).size());
        for (String other : List.of("x:z <= _ d ;", "x:z => _ a ;", "x:z <= _ a ; except _ a ;",
                "x:z <= _ .#. ;", "x:z <= _ a .#. b ;", "x:z <= _ Foo ;"))
            assertTrue(symbols(twol(start + "\"two\" " + other), TWOL_CONFLICT).isEmpty(), other);
        assertTrue(twol(ABC + "x:y <= a: b _ ; x:z <= a :b _ ;").validate()
                .getFirst().message.contains("overlap"));
        assertTrue(twol(ABC + "x:y <= a:b _ ; x:z <= a :b _ ;").validate().isEmpty());
    }

    @Test void twoBindingsOfOneRuleCanCompete() {
        String src = ABC + "\"harmony\" x:Y <= _ S: ; S: _ ; where S in ( a b ) Y in ( y z ) matched ;";
        var i = twol(src);
        assertEquals(1, symbols(i, TWOL_CONFLICT).size());
        assertTrue(i.explain("src", src.indexOf("harmony"), RUN).steps().getLast().label().contains("expansion"));
    }

    @Test void expansionBudgetIsVisibleAndCancellationIsRespected() {
        String src = ABC + "\"many\" x:y <= " + "( a ) ".repeat(12) + "_ ;\n\"other\" x:z <= _ ;";
        assertTrue(twol(src).inspectFile("src",RUN).coverage().contains("limit"));
        Runnable stop = () -> { throw new CancellationException(); };
        assertThrows(CancellationException.class, () -> TwolModel.parse(src, stop));
        assertThrows(CancellationException.class, () -> Cg3Model.parse("LIST a = b ;", stop));
        assertThrows(CancellationException.class, () -> DixModel.parse("<s n='a'/>", stop));
    }
}
