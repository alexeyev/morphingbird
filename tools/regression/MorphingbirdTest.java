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
                    tabs.getTabCount()==2 && field.getText().endsWith("sample.lexc"), tabs.getTitleAt(1));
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
            ((javax.swing.JButton)member(dialog,"reset")).doClick(0);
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
        var messages = myFixture.doHighlighting().stream().filter(h -> h.getDescription()!=null
                && h.getDescription().contains("hfst-twolc")).toList();
        result("Real hfst-twolc error highlighted on line 8",
                messages.stream().anyMatch(h -> doc.getLineNumber(h.getStartOffset())==7), messages);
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
}
