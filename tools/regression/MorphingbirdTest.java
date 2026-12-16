import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.*;
import com.intellij.testFramework.*;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import java.nio.file.*;
import java.util.*;

/** Black-box checks against the installed plugin. Each test gets a disposable content root. */
public class MorphingbirdTest extends BasePlatformTestCase {
    private VirtualFile root;

    private void use(String folder) throws Exception {
        Path dir = Path.of(System.getProperty("fixtures"), folder);
        root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
        assertNotNull(dir.toString(), root);
        root.refresh(false, true);
        PsiTestUtil.addContentRoot(getModule(), root);
        IndexingTestUtil.waitUntilIndexesAreReady(getProject());
        assertNotNull(ActionManager.getInstance().getAction("Morphingbird.RenameLexicon"));
    }

    private PsiFile open(String file) {
        VirtualFile vf = root.findChild(file);
        assertNotNull(file, vf);
        myFixture.openFileInEditor(vf);
        return getPsiManager().findFile(vf);
    }

    private void result(String name, boolean ok, Object actual) {
        String message = name + " | " + actual.toString().replace("\n", " ↵ ");
        System.out.println("CHECK " + (ok ? "PASS " : "FAIL ") + message);
        assertTrue(message, ok);
    }

    private void rename(PsiFile file, String match, String replacement) {
        var editor = myFixture.getEditor();
        int pos = file.getText().indexOf(match);
        assertTrue(match, pos >= 0);
        editor.getCaretModel().moveToOffset(pos);
        var action = ActionManager.getInstance().getAction("Morphingbird.RenameLexicon");
        var context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, getProject())
                .add(CommonDataKeys.PSI_FILE, file).add(CommonDataKeys.EDITOR, editor).build();
        var previous = TestDialogManager.setTestInputDialog(prompt -> { if (onPrompt != null) onPrompt.run(); return replacement; });
        try {
            action.actionPerformed(TestActionEvent.createTestEvent(action, context));
        } finally {
            TestDialogManager.setTestInputDialog(previous);
        }
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    }

    private void checkRename(String folder, boolean unsaved) throws Exception {
        use(folder);
        var file = open("test.lexc");
        var doc = myFixture.getEditor().getDocument();
        String raw = new String(file.getVirtualFile().contentsToByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(folder.equals("crlf"), raw.contains("\r\n"));
        if (unsaved) {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> doc.insertString(0, "!test\n"));
            PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
            assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(doc));
        }
        var expected = doc.getText().replace("Noun", "Stem");
        rename(file, "Noun ;", "Stem");
        result("Rename " + folder + (unsaved ? " unsaved" : " saved"), expected.equals(doc.getText()), doc.getText());
    }

    public void testSaved() throws Exception { checkRename("lf", false); }
    public void testUnsaved() throws Exception { checkRename("lf", true); }
    public void testWindows() throws Exception { checkRename("crlf", false); }

    public void testSeparateTransducers() throws Exception {
        use("duplicate");
        var f = open(root.findChild("cyr-ara.lexc") == null ? "1.lexc" : "cyr-ara.lexc");
        rename(f, "Alpha ;", "Letters");
        int changed = 0, declarations = 0, dangling = 0;
        for (var vf : root.getChildren()) {
            String text = FileDocumentManager.getInstance().getDocument(vf).getText();
            boolean defined = text.contains("LEXICON Letters");
            int refs = (int)text.lines().filter(s -> s.contains("Letters ;")).count();
            if (defined || refs > 0) changed++;
            if (defined) declarations++;
            else dangling += refs;
        }
        result("Rename stays in one transducer or declines an ambiguous edit",
                changed <= 1 && dangling == 0, changed + " files changed, " + declarations
                + " definition(s) changed, " + dangling + " dangling references");
    }

    private List<PsiElement> jump(String file, String mark, int offset) {
        var psi = open(file);
        int i = psi.getText().indexOf(mark);
        assertTrue(mark, i >= 0);
        myFixture.getEditor().getCaretModel().moveToOffset(i + offset);
        var targets = GotoDeclarationAction.findTargetElementsNoVS(
                getProject(), myFixture.getEditor(), i + offset, false);
        return targets == null ? List.of() : Arrays.asList(targets);
    }

    private void checkJump(String file, String mark, int offset, String destination, String token) throws Exception {
        use("tiny");
        var targets = jump(file, mark, offset);
        var locations = targets.stream().map(e -> e.getContainingFile().getName() +
                "@" + e.getTextOffset() + " " + e.getText()).toList();
        boolean matches = targets.stream().anyMatch(e -> {
            var fileTarget = e.getContainingFile();
            if (!fileTarget.getName().equals(destination) || !e.getText().equals(token)) return false;
            String text = fileTarget.getText();
            int expected = (token.equals("Noun") || token.equals("MyRoot"))
                    ? text.lastIndexOf(token) : text.indexOf(token);
            return e.getTextOffset() == expected;
        });
        result("Jump from " + file + " to " + token, matches, locations);
    }

    public void testContinuation() throws Exception { checkJump("sample.lexc","Noun ;",1,"sample.lexc","Noun"); }
    public void testCg3() throws Exception { checkJump("sample.rlx","nom",1,"sample.lexc","%<nom%>"); }
    public void testUdx() throws Exception { checkJump("sample.udx","nom",1,"sample.lexc","%<nom%>"); }
    public void testLexd() throws Exception { checkJump("sample.lexd","MyRoot",1,"sample.lexd","MyRoot"); }
    public void testReverseTwol() throws Exception { checkJump("sample.twol","%{G%}",2,"sample.lexc","%{G%}"); }

    public void testRuleTarget() throws Exception {
        boolean kir = Files.exists(Path.of(System.getProperty("fixtures"), "kir"));
        use(kir ? "kir" : "tiny");
        String basename = kir ? "apertium-kir.kir" : "sample";
        var targets = jump(basename + ".lexc", kir ? "%{G%}%{A%}" : ":%{G%}", kir ? 2 : 3);
        List<String> lines = new ArrayList<>();
        boolean rule = false;
        for (var t : targets) {
            var f = t.getContainingFile();
            int line = f.getText().substring(0,t.getTextOffset()).split("\n",-1).length;
            lines.add(f.getName() + " line " + line);
            int start = f.getText().indexOf("\nRules");
            if (f.getName().endsWith(".twol") && start >= 0 && t.getTextOffset() > start) rule = true;
        }
        result("At least one {G} target in Rules", rule, lines);
    }

    private void checkUsages(boolean tag) throws Exception {
        use("tiny");
        var f = open("sample.lexc");
        int at = tag ? f.getText().indexOf("%<nom%>") : f.getText().indexOf("LEXICON Noun") + 8;
        var usages = myFixture.findUsages(f.findElementAt(at));
        var hits = usages.stream().map(u -> u.getFile().getName()+"@"+u.getNavigationOffset()).toList();
        int expected = tag ? f.getText().lastIndexOf("%<nom%>") : f.getText().indexOf("Noun ;");
        result("Find Usages for " + (tag ? "nom" : "Noun"), hits.contains("sample.lexc@" + expected), hits);
    }

    public void testFindNoun() throws Exception { checkUsages(false); }
    public void testFindTag() throws Exception { checkUsages(true); }

    private void checkAnnotation(String file, String problem) throws Exception {
        use("tiny");
        open(file);
        var messages = myFixture.doHighlighting().stream().map(h -> h.getDescription())
                .filter(Objects::nonNull).toList();
        result(file + " inline warning for " + problem, messages.stream().anyMatch(s -> s.contains(problem)), messages);
    }

    public void testLexcWarning() throws Exception { checkAnnotation("sample.lexc","Missing"); }
    public void testUdxWarning() throws Exception { checkAnnotation("sample.udx","ghost"); }
    public void testCg3Warning() throws Exception { checkAnnotation("sample.rlx","what"); }

    public void testSharedSource() throws Exception {
        use("shared");
        var destinations = jump("root.lexc", "Slot ;", 1).stream()
                .map(e -> e.getContainingFile().getName()).sorted().toList();
        result("Shared reference offers both declarations",
                destinations.equals(List.of("east.lexc", "west.lexc")), destinations);
        var west = open("west.lexc");
        var refs = myFixture.findUsages(west.findElementAt(west.getText().indexOf("Slot")))
                .stream().map(u -> u.getFile().getName()).toList();
        result("Shared reference appears in Find Usages", refs.equals(List.of("root.lexc")), refs);
        rename(west, "Slot", "Unsafe");
        result("Decline a rename that would split a shared reference", !west.getText().contains("Unsafe"), west.getText());
        var doc = FileDocumentManager.getInstance().getDocument(west.getVirtualFile());
        int pos = doc.getText().indexOf("Slot");
        WriteCommandAction.runWriteCommandAction(getProject(), () -> doc.insertString(pos, "Missing"));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        open("root.lexc");
        var errors = myFixture.doHighlighting().stream().map(h -> h.getDescription())
                .filter(s -> s != null && s.contains("Unresolved continuation")).toList();
        result("Unsaved target error identifies only the broken build",
                errors.size() == 1 && errors.getFirst().contains("west.hfst"), errors);
    }

    public void testCompiledTogether() throws Exception {
        use("targets");
        var base = open("a.lexc");
        rename(base, "Noun ;", "Inflection");
        List<String> changed = new ArrayList<>();
        for (var child : root.getChildren()) {
            if (child.getName().endsWith(".lexc") && FileDocumentManager.getInstance()
                    .getDocument(child).getText().contains("Inflection")) changed.add(child.getName());
        }
        Collections.sort(changed);
        result("Rename respects two independent multi-file HFST targets",changed.equals(
                List.of("a-part.lexc","a.lexc")),changed);
    }

    private void checkNamed(String file, String name, String declaration, String useSite) throws Exception {
        use("named");
        PsiFile f = open(file);
        String text = f.getText();
        int start = text.indexOf(declaration) + declaration.indexOf(name);
        int expected = text.indexOf(useSite) + useSite.indexOf(name);
        var hits = myFixture.findUsages(f.findElementAt(start)).stream().map(u->u.getNavigationOffset()).toList();
        result("Named usage in " + file, hits.equals(List.of(expected)), hits);
    }

    public void testLexdUsages() throws Exception { checkNamed("example.lexd","MyRoot","LEXICON MyRoot","MyRoot ["); }
    public void testTwolUsages() throws Exception { checkNamed("example.twol","Vowel","Vowel =","Vowel _"); }
    public void testCg3Usages() throws Exception { checkNamed("example.rlx","Nouns","LIST Nouns","SELECT Nouns"); }

    public void testPunctuatedSetUsages() throws Exception {
        checkNamed("punctuation.rlx", "%for%-prep", "LIST %for%-prep", "SELECT %for%-prep");
    }

    public void testBrowseGroupedDiagnostics() throws Exception {
        use("grouped");
        var file = open("small.lexc");
        var vf = file.getVirtualFile();
        var doc = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () ->
                doc.insertString(doc.getTextLength(), "x Missing ;\n".repeat(310)));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        var highlights = warnings();
        var action = ActionManager.getInstance().getAction("Morphingbird.GrammarDiagnostics");
        assertNotNull(action);
        var prepare = action.getClass().getDeclaredMethod("prepare", com.intellij.openapi.project.Project.class,
                VirtualFile.class);
        prepare.setAccessible(true);
        var report = prepare.invoke(null, getProject(), vf);
        var rows = (List<?>) member(report, "rows");
        assertEquals(1, rows.size());
        assertTrue(member(report, "note").toString().contains("310 occurrences in one group"));
        var places = (List<?>) member(rows.getFirst(), "places");
        var current = report.getClass().getDeclaredMethod("current", VirtualFile.class);
        current.setAccessible(true);
        assertTrue((boolean) current.invoke(report, vf));
        assertEquals(doc.getText().lastIndexOf("Missing"), member(places.getLast(), "offset"));
        WriteCommandAction.runWriteCommandAction(getProject(), () -> doc.insertString(0, "! edited\n"));
        result("Grouped findings retain every location and reject stale offsets",
                highlights.stream().filter(m -> m.contains("310 occurrences")).count() == 1 &&
                places.size() == 310 && !(boolean) current.invoke(report, vf), member(report, "note"));
    }

    private Runnable onPrompt;

    public void testSplitSources() throws Exception {
        use("split");
        var f = open("base.lexc");
        var base = myFixture.getEditor().getDocument();
        var part = FileDocumentManager.getInstance().getDocument(root.findChild("part.lexc"));
        WriteCommandAction.runWriteCommandAction(getProject(), () -> part.insertString(0, "! unsaved\n"));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        String expected = part.getText().replace("Noun","LongName");
        rename(f,"Noun ;","LongName");
        result("Split lexc rename including unsaved CRLF part",
                expected.equals(part.getText()) && base.getText().contains("LongName ;"), part.getText());
    }

    public void testGuardedSource() throws Exception {
        use("guard");
        var f = open("base.lexc");
        var base = myFixture.getEditor().getDocument();
        var part = FileDocumentManager.getInstance().getDocument(root.findChild("part.lexc"));
        String a = base.getText(), b = part.getText();
        var block = part.createGuardedBlock(0, part.getTextLength());
        try {
            rename(f, "Noun ;", "LongName");
            result("One guarded file prevents the entire edit", a.equals(base.getText()) && b.equals(part.getText()),
                    base.getText() + part.getText());
        } finally { part.removeGuardedBlock(block); }
    }

    public void testStaleDialog() throws Exception {
        use("lf");
        var f = open("test.lexc");
        var d = myFixture.getEditor().getDocument();
        String expected = "! concurrent edit\n" + d.getText();
        onPrompt = () -> WriteCommandAction.runWriteCommandAction(getProject(),
                () -> d.insertString(0,"! concurrent edit\n"));
        rename(f,"Noun ;","Stem");
        result("Cancel after text changes during the rename dialog", expected.equals(d.getText()),d.getText());
    }

    public void testRefuseUnsafeNameAndStem() throws Exception {
        use("safe");
        var f = open("test.lexc");
        String initial = f.getText();
        rename(f,"Noun:cat","Stem");
        rename(f,"Root","Renamed");
        for (String name : List.of("Other","A B","!bad","#","x;","LEXICON","Root","a:b"))
            rename(f,"Noun ;",name);
        result("Refuse stems, Root, collisions and malformed names", f.getText().equals(initial), f.getText());
    }

    public void testDuplicateInFile() throws Exception {
        use("duplicatesame");
        var f = open("test.lexc");
        String initial = f.getText();
        rename(f,"Noun ;","Stem");
        result("Decline ambiguous definition within one file", f.getText().equals(initial), f.getText());
    }

    public void testTagInsertion() throws Exception {
        use("quick");
        var f = open("test.lexc");
        var editor = myFixture.getEditor();
        var d = editor.getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () -> d.insertString(0, "! new\n"));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        String before = d.getText();
        editor.getCaretModel().moveToOffset(f.getText().indexOf("%<acc%>")+2);
        myFixture.doHighlighting();
        var fixes = myFixture.filterAvailableIntentions("Declare tag");
        assertFalse("No tag fix available", fixes.isEmpty());
        myFixture.launchAction(fixes.get(0));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        result("Quick fix respects live text, CRLF and inline comment",
                d.getText().equals(before.replace("comment\n","comment\n%<acc%>\n")), d.getText());
    }

    public void testFindAllFormats() throws Exception {
        use("tiny");
        var f = open("sample.lexc");
        var refs = myFixture.findUsages(f.findElementAt(f.getText().indexOf("%<nom%>")));
        var locations = refs.stream().map(u->u.getFile().getName()).sorted().toList();
        result("Find all five occurrences across four languages",locations.equals(List.of(
                "sample.dix","sample.lexc","sample.rlx","sample.rlx","sample.udx")), locations);
    }

    public void testRealReferences() throws Exception {
        use("tiny");
        var f = open("sample.lexc");
        var r = f.findReferenceAt(f.getText().indexOf("Noun ;") + 2);
        var d = f.findElementAt(f.getText().lastIndexOf("Noun"));
        result("PSI continuation resolves to declaration", r != null && r.resolve() == d,
                String.valueOf(r));
    }

    private Object index(VirtualFile source) throws Exception {
        var action = ActionManager.getInstance().getAction("Morphingbird.RenameLexicon");
        var clazz = action.getClass().getClassLoader().loadClass(
                "io.github.alexeyev.morphingbird.index.MorphingbirdIndexService");
        var service = getProject().getService(clazz);
        return clazz.getMethod("getIndex", VirtualFile.class).invoke(service,source);
    }

    public void testUnrelatedEdit() throws Exception {
        use("safe");
        var source = open("test.lexc").getVirtualFile();
        var previous = index(source);
        var d = FileDocumentManager.getInstance().getDocument(root.findChild("note.txt"));
        WriteCommandAction.runWriteCommandAction(getProject(), () -> d.insertString(0, "Unrelated "));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        result("Unrelated document edit preserves cached graph", previous == index(source), source.getName());
    }

    public void testPartialReindex() throws Exception {
        use("split");
        var source = open("base.lexc").getVirtualFile();
        var graph = index(source);
        var query = graph.getClass().getMethod("lexiconDefinition",String.class);
        var initial = query.invoke(graph,"Noun");
        assertNotNull(initial);
        var d = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () -> d.insertString(0, "! edit\n"));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        var fresh = index(source);
        result("Reparse changed file and reuse unchanged definition",graph != fresh
                && initial == query.invoke(fresh,"Noun") && query.invoke(graph,"Root") != query.invoke(fresh,"Root"),source.getName());
    }

    private static Object member(Object instance, String name) throws Exception {
        var field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    public void testModuleSelection() throws Exception {
        use("modules");
        var a = ActionManager.getInstance().getAction("Morphingbird.ShowBuildPipeline");
        var render = a.getClass().getDeclaredMethod("render", com.intellij.openapi.project.Project.class, VirtualFile.class);
        render.setAccessible(true);
        String overview = render.invoke(null, getProject(), root.findFileByRelativePath("a/dev/Makefile")).toString();
        String ambiguous = render.invoke(null, getProject(), null).toString();
        result("Helper Makefile and adjacent module stay out of the active graph",
                overview.contains("a-morph") && !overview.contains("b-morph") && !overview.contains("ghost.lexc")
                && overview.contains("a-words") && !ambiguous.contains("a-morph"), overview.substring(0,70));
        var file = root.findFileByRelativePath("a/test/words-input.txt");
        myFixture.openFileInEditor(file);
        var targets = GotoDeclarationAction.findTargetElementsNoVS(getProject(),myFixture.getEditor(),1,false);
        result("Surface test navigates to its own source",
                targets != null && targets.length==1 && targets[0].getTextOffset()=="LEXICON Root\n".length()
                && root.findFileByRelativePath("a/words.lexc").equals(targets[0].getContainingFile().getVirtualFile()),
                Arrays.toString(targets));
    }

    public void testWorkbench() throws Exception {
        use("tiny");
        var action = ActionManager.getInstance().getAction("Morphingbird.Lookup");
        assertNotNull(action);
        var type = action.getClass().getClassLoader().loadClass(action.getClass().getName()+"$Workbench");
        var ctor = type.getDeclaredConstructor(com.intellij.openapi.project.Project.class, VirtualFile.class);
        ctor.setAccessible(true);
        var dialog = (com.intellij.openapi.ui.DialogWrapper)ctor.newInstance(getProject(),root.findChild("sample.lexc"));
        try {
            var field = (com.intellij.openapi.ui.TextFieldWithBrowseButton) member(dialog,"lexc");
            var tabs = (javax.swing.JTabbedPane)member(dialog,"tabs");
            result("Lookup dialog initializes and selects the current source",
                    tabs.getTabCount()==4 && tabs.getTitleAt(2).equals("Model entries") && field.getText().endsWith("sample.lexc"), tabs.getTitleAt(1));
            var inputs = (javax.swing.JTextArea)member(dialog, "inputs");
            inputs.setText("bat");
            ((javax.swing.JButton)member(dialog, "examples")).doClick(0);
            var search = (javax.swing.JButton)member(dialog,"search");
            PlatformTestUtil.waitWithEventsDispatching("Model search timed out", search::isEnabled, 20);
            String draft = ((javax.swing.JTextArea)member(dialog,"draft")).getText();
            result("Unrecognized lemma has an editable local model without a binary",
                    tabs.getSelectedIndex()==2 && draft.equals("bat:bat Noun ;"), draft);
            var reading = (javax.swing.JTextField)member(dialog,"testAnalysis");
            reading.setText("bat<nom>");
            ((javax.swing.JButton)member(dialog,"tryAnalysis")).doClick(0);
            boolean switched = inputs.getText().equals("bat<nom>");
            ((javax.swing.JComboBox<?>)member(dialog,"mode")).setSelectedIndex(0);
            result("Test drafts keep surface and lexical batches separate",
                    switched && inputs.getText().equals("bat"), inputs.getText());
            tabs.setSelectedIndex(3);
            ((javax.swing.JTextField)member(dialog,"lemma")).setText("cat");
            var suggest = (javax.swing.JButton)member(dialog,"suggest");
            runAndWait(suggest);
            var list = (javax.swing.JList<?>)member(dialog,"suggestions");
            assertEquals(2, list.getModel().getSize());
            ((javax.swing.JButton)member(dialog,"remember")).doClick(0);
            assertTrue(((javax.swing.JButton)member(dialog,"forget")).isEnabled());
            var other = Files.createTempFile("morphingbird-test", ".lexc");
            try {
                Files.writeString(other, "LEXICON Root\ncat:cat Changed ;\nLEXICON Changed\n%<nom%>: # ;\n%<new%>: # ;\n");
                field.setText(other.toString());
                runAndWait(suggest);
                var labels = new java.util.ArrayList<String>();
                for (int j = 0; j < list.getModel().getSize(); j++) labels.add(list.getModel().getElementAt(j).toString());
                result("Suggested tests retain earlier and current readings", labels.size()==3
                        && labels.get(0).contains("Earlier    cat<acc>") && labels.get(1).contains("Current    cat<new>")
                        && labels.get(2).contains("Both    cat<nom>"), labels.toString());
                list.setSelectionInterval(0,2);
                ((javax.swing.JButton)member(dialog,"addReadings")).doClick(0);
                result("Send multiple test suggestions to the generator without a binary",
                        inputs.getText().equals("bat<nom>\ncat<acc>\ncat<new>\ncat<nom>"), inputs.getText().replace("\n"," "));
            } finally { Files.deleteIfExists(other); }
        } finally { dialog.close(1); }
    }

    private void runAndWait(javax.swing.JButton button) {
        button.doClick(0);
        PlatformTestUtil.waitWithEventsDispatching("HFST lookup did not return", button::isEnabled, 20);
    }

    public void testLiveComparison() throws Exception {
        String work = System.getProperty("morphingbird.lookup");
        if (work == null) { result("Optional HFST lookup",true,"SKIP without HFST"); return; }
        use("tiny");
        var action = ActionManager.getInstance().getAction("Morphingbird.Lookup");
        var clazz = action.getClass().getClassLoader().loadClass(action.getClass().getName()+"$Workbench");
        var ctor = clazz.getDeclaredConstructor(com.intellij.openapi.project.Project.class, VirtualFile.class);
        ctor.setAccessible(true);
        var dialog = (com.intellij.openapi.ui.DialogWrapper) ctor.newInstance(getProject(),null);
        try {
            var input = (javax.swing.JTextArea)member(dialog,"inputs");
            var output = (javax.swing.JTextArea)member(dialog,"output");
            var analyzer = (com.intellij.openapi.ui.TextFieldWithBrowseButton)member(dialog,"analyzer");
            var generator = (com.intellij.openapi.ui.TextFieldWithBrowseButton)member(dialog,"generator");
            var run = (javax.swing.JButton)member(dialog,"run");
            analyzer.setText(work+"/before.ana");
            input.setText("cat\ndog");
            runAndWait(run);
            assertTrue(output.getText(), output.getText().contains("dog<n>"));
            ((javax.swing.JButton)member(dialog,"pin")).doClick(0);
            assertFalse(input.isEditable());
            analyzer.setText(work+"/after.ana");
            runAndWait(run);
            String diff = output.getText();
            var choices = (javax.swing.JComboBox<?>)member(dialog, "readings");
            assertEquals(3, choices.getItemCount());
            choices.setSelectedIndex(2);
            assertTrue(choices.getSelectedItem().toString().contains("[Lost] dog"));
            var source = (com.intellij.openapi.ui.TextFieldWithBrowseButton)member(dialog, "lexc");
            source.setText(work+"/after.lexc");
            runAndWait((javax.swing.JButton)member(dialog, "explain"));
            String explanation = ((javax.swing.JTextArea)member(dialog, "trace")).getText();
            assertTrue(explanation, explanation.contains("Lost since") && explanation.contains("No literal path"));
            ((javax.swing.JButton)member(dialog,"reset")).doClick(0);
            assertEquals(2, choices.getItemCount());
            assertTrue(input.isEditable());
            ((javax.swing.JComboBox<?>)member(dialog,"mode")).setSelectedIndex(1);
            generator.setText(work+"/before.gen");
            input.setText("cat<n>");
            runAndWait(run);
            result("Workbench sees lost and newly ambiguous readings, then generates",
                    diff.contains("newly ambiguous") && diff.contains("+ cat<v>") && diff.contains("− dog<n>")
                    && output.getText().contains("  cat\n"), diff+" "+output.getText());
        } finally { dialog.close(1); }
    }

    public void testCompilerHighlight() throws Exception {
        if (!Boolean.getBoolean("morphingbird.hfst")) { result("Optional compiler test",true,"SKIP without HFST"); return; }
        use("compiler");
        open("bad.twol");
        var doc = myFixture.getEditor().getDocument();
        var action = (ToggleAction)ActionManager.getInstance().getAction("Morphingbird.CompilerChecks");
        var context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, getProject()).build();
        var event = TestActionEvent.createTestEvent(action, context);
        assertFalse(action.isSelected(event));
        assertTrue(warnings().stream().noneMatch(m -> m.contains("hfst-twolc")));
        action.setSelected(event, true);
        try {
            var messages = myFixture.doHighlighting().stream().filter(h -> h.getDescription()!=null
                    && h.getDescription().contains("hfst-twolc")).toList();
            result("Opt-in hfst-twolc error highlighted on line 8",
                    messages.stream().anyMatch(h -> doc.getLineNumber(h.getStartOffset())==7), messages);
        } finally { action.setSelected(event, false); }
    }

    @Override protected void tearDown() throws Exception {
        try {
            var manager = FileDocumentManager.getInstance();
            for (var d : manager.getUnsavedDocuments()) {
                var vf = manager.getFile(d);
                if (root != null && vf != null && root.equals(vf.getParent())) manager.reloadFromDisk(d);
            }
            if (root != null) PsiTestUtil.removeContentEntry(getModule(),root);
        } finally { super.tearDown(); }
    }

    private Object prepareReport(VirtualFile source, int offset) throws Exception {
        var action = ActionManager.getInstance().getAction("Morphingbird.ExplainGrammar");
        assertNotNull(action);
        var method = action.getClass().getDeclaredMethod("prepare", com.intellij.openapi.project.Project.class,
                VirtualFile.class, int.class);
        method.setAccessible(true);
        return method.invoke(null, getProject(), source, offset);
    }

    private boolean navigate(Object row) throws Exception {
        var jump = row.getClass().getDeclaredMethod("navigate", com.intellij.openapi.project.Project.class);
        jump.setAccessible(true);
        return (boolean) jump.invoke(row, getProject());
    }

    private List<String> warnings() {
        return myFixture.doHighlighting().stream().map(h -> h.getDescription()).filter(Objects::nonNull).toList();
    }

    public void testLocalWarnings() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        myFixture.getEditor().getCaretModel().moveToOffset(file.getText().indexOf("@R.Class.V@") + 2);
        var messages = warnings();
        var fixes = myFixture.filterAvailableIntentions("Explain grammar path and impact");
        result("Local flag, cycle and unreachable entry diagnostics offer an explanation",
                messages.stream().anyMatch(m -> m.contains("Flags reject") && m.contains("Class is N"))
                && messages.stream().anyMatch(m -> m.contains("Dead end at 'Loop'"))
                && messages.stream().anyMatch(m -> m.contains("unreachable") && m.contains("2 entries"))
                && !fixes.isEmpty(), messages);
    }

    public void testUnsavedRepair() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        var doc = myFixture.getEditor().getDocument();
        assertTrue(warnings().stream().anyMatch(s -> s.contains("Flags reject")));
        String fixed = file.getText().replace("@R.Class.V@", "@R.Class.N@").replace("Loop ;", "Loop ; # ;");
        WriteCommandAction.runWriteCommandAction(getProject(), () -> doc.setText(fixed));
        PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
        var messages = warnings();
        result("Unsaved edits clear dead end and flag warnings",
                messages.stream().noneMatch(s -> s.contains("Flags reject") || s.contains("Dead end"))
                && messages.stream().anyMatch(s -> s.contains("unreachable")), messages);
    }

    public void testFlagSourceJump() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        var data = prepareReport(file.getVirtualFile(), file.getText().indexOf("@R.Class.V@"));
        var rows = (List<?>) member(data, "rows");
        assertTrue(rows.toString(), rows.getFirst().toString().contains("cat@P.Class.N@"));
        boolean opened = navigate(rows.getFirst());
        var selected = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(getProject()).getSelectedTextEditor();
        assertNotNull(selected);
        result("Flag explanation opens the setter in another file", opened
                && selected.getDocument().getText().indexOf("cat@") == selected.getCaretModel().getOffset(), rows);
    }

    public void testStaleExplanation() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        var data = prepareReport(file.getVirtualFile(), file.getText().indexOf("@R.Class.V@"));
        var rows = (List<?>) member(data, "rows");
        var doc = FileDocumentManager.getInstance().getDocument(root.findChild("root.lexc"));
        WriteCommandAction.runWriteCommandAction(getProject(), () -> doc.insertString(0, "! change\n"));
        result("Stale path refuses to jump to shifted text", !navigate(rows.getFirst()), rows.getFirst());
    }

    public void testTwolcExplanation() throws Exception {
        use("flow");
        var file = open("suffix.twolc");
        var messages = warnings();
        var data = prepareReport(file.getVirtualFile(), file.getText().indexOf("x:x"));
        var rows = (List<?>) member(data, "rows");
        assertEquals(2, rows.size());
        boolean opened = navigate(rows.getLast());
        result("TWOLC diagnostics and link to the first conflicting rule",
                messages.stream().filter(s -> s.contains("TWOL conflict")).count()==2
                && messages.stream().anyMatch(s -> s.contains("Impossible context")) && opened
                && myFixture.getEditor().getCaretModel().getOffset()==file.getText().indexOf("x:y"), messages);
    }

    public void testImpactViews() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        var data = prepareReport(file.getVirtualFile(), file.getText().indexOf("Inflect"));
        var type = ActionManager.getInstance().getAction("Morphingbird.ExplainGrammar").getClass();
        var project = com.intellij.openapi.project.Project.class;
        var popupMethod = type.getDeclaredMethod("popup", project, com.intellij.openapi.editor.Editor.class,
                VirtualFile.class, data.getClass());
        popupMethod.setAccessible(true);
        var popup = (com.intellij.openapi.ui.popup.JBPopup)popupMethod.invoke(null, getProject(),
                myFixture.getEditor(), file.getVirtualFile(), data);
        try {
            assertNotNull(popup.getContent());
        } finally {
            com.intellij.openapi.util.Disposer.dispose(popup);
        }
        var make = type.getDeclaredMethod("usages", project, VirtualFile.class, data.getClass());
        make.setAccessible(true);
        var hits = (com.intellij.usages.Usage[])make.invoke(null, getProject(), file.getVirtualFile(), data);
        var display = type.getDeclaredMethod("display", project, data.getClass(), com.intellij.usages.Usage[].class);
        display.setAccessible(true);
        var view = (com.intellij.usages.UsageView)display.invoke(null, getProject(), data, hits);
        try {
            PlatformTestUtil.waitWithEventsDispatching("No upstream result", () -> view.getUsagesCount() == 1, 10);
            result("Native path popup and upstream Find window", view.getUsagesCount() == 1, view.getUsagesCount());
        } finally { view.close(); }
    }

    public void testExplainImpact() throws Exception {
        use("flow");
        var file = open("parts.lexc");
        var data = prepareReport(file.getVirtualFile(), file.getText().indexOf("Inflect"));
        var rows = (List<?>) member(data, "rows");
        var action = ActionManager.getInstance().getAction("Morphingbird.ExplainGrammar");
        var method = action.getClass().getDeclaredMethod("usages", com.intellij.openapi.project.Project.class,
                VirtualFile.class, data.getClass());
        method.setAccessible(true);
        var hits = (com.intellij.usages.Usage[]) method.invoke(null, getProject(), file.getVirtualFile(), data);
        assertEquals(1, hits.length);
        assertTrue(hits[0].canNavigate());
        result("Impact includes the dependent stem and excludes other branches",
                rows.stream().anyMatch(r -> r.toString().startsWith("Upstream") && r.toString().contains("cat@"))
                && !rows.toString().contains("dog"), rows);
    }
}
