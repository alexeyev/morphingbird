package io.github.alexeyev.morphingbird.refs;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.*;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.psi.PsiDocumentManager;
import io.github.alexeyev.morphingbird.core.*;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import io.github.alexeyev.morphingbird.lexc.LexcTokenTypes;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/** Plan a rename against one snapshot, then verify every edit before writing any. */
public final class MorphingbirdRenameLexiconAction extends AnAction {
    private record Target(Project project, VirtualFile source, SymbolIndex index, String name) {}
    private record Changes(VirtualFile file, Document doc, long stamp, List<SymbolIndex.Loc> sites) {
        boolean ready(String name) {
            if (!file.isValid() || !file.isWritable() || !doc.isWritable()
                    || doc.getModificationStamp() != stamp) return false;
            var text = doc.getImmutableCharSequence();
            int limit = text.length();
            for (var site : sites) {
                if (site.start < 0 || site.end > limit || site.end - site.start != name.length()
                        || !name.contentEquals(text.subSequence(site.start, site.end))
                        || doc.getRangeGuard(site.start, site.end) != null) return false;
                limit = site.start;
            }
            return true;
        }
    }

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

    @Override public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(target(e) != null);
    }

    private static Target target(AnActionEvent e) {
        var project = e.getProject();
        var editor = e.getData(CommonDataKeys.EDITOR);
        var file = e.getData(CommonDataKeys.PSI_FILE);
        if (project == null || editor == null || file == null || file.getVirtualFile() == null) return null;
        var source = file.getVirtualFile();
        if (!source.equals(FileDocumentManager.getInstance().getFile(editor.getDocument()))) return null;
        var el = file.findElementAt(editor.getCaretModel().getOffset());
        if (el == null || el.getNode() == null || el.getNode().getElementType() != LexcTokenTypes.IDENTIFIER)
            return null;
        String name = el.getText();
        if ("Root".equals(name)) return null;
        SymbolIndex index = MorphingbirdIndexService.getInstance(project).getIndex(source);
        if (!index.isLexiconSite(name, source.getPath(), el.getTextOffset())
                || index.lexiconDefinition(name, source.getPath()) == null) return null;
        return new Target(project, source, index, name);
    }

    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        Target t = target(e);
        if (t == null) return;
        var service = MorphingbirdIndexService.getInstance(t.project);
        var sites = t.index.lexiconRenameSites(t.name, t.source.getPath());
        if (sites.isEmpty() || !service.currentAndComplete(t.source, t.index)) {
            aborted(t.project);
            return;
        }
        var validator = new NameValidator(t.index);
        String replacement = Messages.showInputDialog(t.project, "New name for LEXICON " + t.name
                        + " (" + sites.size() + (sites.size() == 1 ? " file)" : " files)"), "Rename Apertium Lexicon",
                Messages.getQuestionIcon(), t.name, validator);
        if (replacement == null || replacement.equals(t.name)) return;
        if (!validator.checkInput(replacement)) {
            StatusBar.Info.set("Choose a single unused lexc identifier.", t.project);
            return;
        }
        List<Changes> plan = new ArrayList<>();
        var manager = FileDocumentManager.getInstance();
        for (var entry : sites.entrySet()) {
            var vf = LocalFileSystem.getInstance().findFileByPath(entry.getKey());
            var doc = vf == null ? null : manager.getDocument(vf);
            if (doc == null || manager.isPartialPreviewOfALargeFile(doc)) {
                aborted(t.project);
                return;
            }
            plan.add(new Changes(vf, doc, doc.getModificationStamp(), entry.getValue()));
        }
        if (ReadonlyStatusHandler.getInstance(t.project).ensureFilesWritable(
                plan.stream().map(Changes::file).toList()).hasReadonlyFiles()) return;
        WriteCommandAction.runWriteCommandAction(t.project, "Rename Apertium Lexicon", null, () -> {
            if (!service.currentAndComplete(t.source, t.index)
                    || plan.stream().anyMatch(change -> !change.ready(t.name))) {
                aborted(t.project);
                return;
            }
            for (var change : plan) {
                for (var site : change.sites) change.doc.replaceString(site.start, site.end, replacement);
            }
            var psi = PsiDocumentManager.getInstance(t.project);
            plan.forEach(change -> psi.commitDocument(change.doc));
        });
    }

    private static void aborted(Project project) {
        StatusBar.Info.set("Rename cancelled. Check for ambiguous, changed or read-only files.", project);
    }

    private record NameValidator(SymbolIndex index) implements InputValidator {
        @Override public boolean checkInput(String name) {
            if (name == null || !name.matches("[\\p{L}\\p{N}\\p{M}_.+\\-]+") || name.equals("Root"))
                return false;
            var token = new LexcScanner(name).next();
            return token.kind == LexcToken.Kind.IDENTIFIER && token.end == name.length()
                    && index.lexiconDefinitions(name).isEmpty() && index.lexiconUsages(name).isEmpty();
        }
        @Override public boolean canClose(String name) { return checkInput(name); }
    }
}
