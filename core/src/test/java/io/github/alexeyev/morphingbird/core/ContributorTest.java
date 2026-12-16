package io.github.alexeyev.morphingbird.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ContributorTest {
    private static final String MAKE = """
        LANG1 = xx
        .deps/xx.LR.lexc: main.lexc
        \tcat $< | grep -v 'Dir/RL' | grep -v 'Use/MT' > $@
        .deps/xx.RL.lexc: main.lexc
        \tcat $< | grep -v 'Dir/LR' | grep -v 'Use/MT' > $@
        xx.automorf.hfst: .deps/xx.LR.lexc
        \thfst-lexc $< -o $@
        xx.autogen.hfst: .deps/xx.RL.lexc
        \thfst-lexc $< -o $@
        xx.autogen.att.gz: xx.autogen.hfst
        \thfst-fst2txt $< | gzip > $@
        $(LANG1).autogen.bin: xx.autogen.att.gz
        \tlt-comp lr foo $@
        """;
    private static final String MODES = """
        <modes>
          <!-- <mode name="gone"><pipeline/></mode> -->
          <mode name='xx-gener'><pipeline>
           <!-- <program name="hfst-proc -g"><file name="xx.autogen.hfst"/></program> -->
           <program name='lt-proc -g'><file name='xx.autogen.bin'/></program>
          </pipeline></mode>
          <mode name='xx-morph'><pipeline>
           <program name="hfst-proc"><file name="xx.automorf.hfst"/></program>
          </pipeline></mode>
        </modes>""";
    private static final String SOURCE = """
        Multichar_Symbols
        %<n%>
        LEXICON Root
        cat:cat Noun ; ! Dir/LR
        bat:bat Noun ;
        LEXICON Noun
        %<n%>: # ;
        """;

    @Test void graphUsesRealDirectionsAndCompressedIntermediates() {
        var g = BuildGraphModel.build(MODES, MAKE, List.of("main.lexc"));
        assertEquals(2, g.modePipelines.size());
        assertEquals(List.of("lt-proc -g"), g.modePipelines.get("xx-gener"));
        assertEquals(Set.of("xx.autogen.bin"), g.filesForMode("xx-gener"));
        assertEquals(Set.of("xx.autogen.att.gz", "xx.autogen.hfst", ".deps/xx.RL.lexc", "main.lexc"),
                g.inputsFor("xx.autogen.bin"));
        assertEquals(2, g.nodesOfType(BuildGraphModel.NodeType.TOOL).stream().filter(n -> n.label.equals("hfst-lexc")).count());
        assertTrue(g.filtersFor("xx.autogen.bin","other.lexc").isEmpty());
        assertTrue(g.edges.stream().filter(e -> e.from.equals("src:.deps/xx.RL.lexc"))
                .noneMatch(e -> e.to.contains("automorf")));
    }

    @Test void exclusionsRequireAnActualRecipeOnEveryPath() throws Exception {
        var g = BuildGraphModel.build(MODES,MAKE,List.of());
        var gen = g.filtersFor("xx.autogen.hfst", "main.lexc");
        var ana = g.filtersFor("xx.automorf.hfst", "main.lexc");
        String lost = SourceTrace.explain("cat<n>", "cat", SOURCE,"", null,gen,()->{});
        assertTrue(lost.contains(".deps/xx.RL.lexc excludes L4 containing Dir/LR"),lost);
        assertTrue(lost.contains("No literal path"),lost);
        assertFalse(lost.contains("Verified correspondence"));
        assertTrue(SourceTrace.explain("cat<n>", "cat", SOURCE,"",null,ana,()->{}).contains("Root (L4)"));
        assertTrue(SourceTrace.explain("bat<n>", "bat", SOURCE,"",null,gen,()->{}).contains("Root (L5)"));
        var multiple = BuildGraphModel.build(MODES, MAKE.replace("xx.autogen.hfst: ", "xx.autogen.hfst: main.lexc "), List.of());
        assertTrue(multiple.filtersFor("xx.autogen.hfst","main.lexc").isEmpty());
        var other = BuildGraphModel.build(MODES, MAKE.replace("grep -v", "grep"), List.of());
        assertTrue(other.filters().isEmpty());
    }

    @Test void commandsAreGroupsEvenWithoutInputAndDoNotInventModes() {
        var t = TestSuiteModel.parse("""
                {"settings":{"structure":"flat"},
                 "pair":{"input":null,"command":"check \\"foo\\" {abc}"},
                 "words":{"input":"x.txt","mode":"xx-gener"}}
                """);
        assertEquals(2,t.tests.size());
        assertEquals("check \"foo\" {abc}",t.tests.getFirst().command);
        assertNull(t.tests.getFirst().inputFile);
        assertEquals(Set.of("xx-gener"),t.byMode().keySet());
    }

    @Test void rawModesAreNotMisreadAsPrograms() {
        var g = BuildGraphModel.build("<modes><![CDATA[<mode name='hidden'/>]]></modes>","",List.of());
        assertTrue(g.modePipelines.isEmpty());
        assertFalse(BuildGraphModel.build("<modes><mode name='unfinished'>","",List.of()).notes.isEmpty());
    }

    @Test void modelsPreserveOffsetsAndOnlyDraftSimpleLiteralPairs() {
        var exact=LexcExamples.search(SOURCE + "\n@R.X.Y@foo:bar Noun ;\n", "cat", "noun",()->{}).getFirst();
        assertEquals("cat",exact.lemma());
        assertEquals("Noun",exact.continuation());
        assertEquals(SOURCE.indexOf("cat:"),exact.offset());
        assertEquals(SOURCE.lastIndexOf("Noun"),exact.declaration());
        assertEquals("китеп:китеп Noun ;",exact.draft("китеп"));
        assertEquals("",exact.draft("bad:entry ;"));
        assertEquals("",exact.draft("cat"));
        assertTrue(LexcExamples.search(SOURCE,"cat","absent",()->{}).isEmpty());
        var other=LexcExamples.search(SOURCE.replace("cat:cat","cat:kitten"),"cat","",()->{}).getFirst();
        assertEquals("",other.draft("cow"));
        assertTrue(LexcExamples.search("LEXICON Root\n! cached:cached N ;\n","cached","",()->{}).isEmpty());
    }

    @Test void testsUseOnlyAttestedLemmas() {
        assertEquals(Set.of("китеп"),LexcExamples.testLemmas("^китеп<n><dat>$",""));
        assertEquals(Set.of("китеп"),LexcExamples.testLemmas("китепке","^китепке/китеп<n><dat>$"));
        assertEquals(Set.of("lead","led"),LexcExamples.testLemmas("led","^led/lead<v>/led<n>$"));
        assertTrue(LexcExamples.testLemmas("cat","^cats/cat<n><pl>$").isEmpty());
        assertTrue(LexcExamples.testLemmas("cat","^cat/*cat$").isEmpty());
    }

    @Test void suggestedTestsIncludeRemovedReadingsAndFollowTagOnlyPaths() {
        var source = """
            LEXICON Root
            cat:cat N ;
            catalog:catalog V ;
            LEXICON N
            %<n%>: Cases ;
            %<n%>: Plural ;
            LEXICON Plural
            %<pl%>: Cases ;
            LEXICON Cases
            Cases ;
            %<dat%>:%{G%} # ;
            %<nom%>: # ;
            %<ignored%>:@R.X.Y@ # ;
            LEXICON V
            %<v%>: # ;
            """;
        var old = LexcTestForms.suggest(source, "cat", () -> {});
        var now = LexcTestForms.suggest(source.replace("%<n%>: Plural ;", ""), "^cat<n>$", () -> {});
        assertEquals(List.of("N"), old.classes());
        assertEquals(List.of("cat<n><dat>", "cat<n><nom>", "cat<n><pl><dat>", "cat<n><pl><nom>"), old.readings());
        assertEquals(old.readings().subList(0,2), now.readings());
        assertFalse(old.limited());
        assertTrue(LexcTestForms.suggest(source, "unknown", () -> {}).readings().isEmpty());
    }

    @Test void testSuggestionsTerminateOnRecursiveTagsAndRespectCancellation() {
        String source = "LEXICON Root\ncat:cat N ;\nLEXICON N\n%<a%>: N ;\n# ;\n";
        var sample = LexcTestForms.suggest(source, "cat", () -> {});
        assertTrue(sample.limited());
        assertEquals(9, sample.readings().size());
        assertThrows(java.util.concurrent.CancellationException.class, () ->
            LexcTestForms.suggest(source, "cat", () -> { throw new java.util.concurrent.CancellationException(); }));
    }
}
