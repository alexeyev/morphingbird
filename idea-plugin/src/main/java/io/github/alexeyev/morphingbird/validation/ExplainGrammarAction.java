package io.github.alexeyev.morphingbird.validation;

import com.intellij.codeInsight.hint.HintManager;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.*;
import io.github.alexeyev.morphingbird.core.SymbolIndex;
import com.intellij.util.concurrency.AppExecutorUtil;
import io.github.alexeyev.morphingbird.core.GrammarReport;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Set;

/** Read-only source walks. Neither action updates nor popup callbacks build an index. */
public final class ExplainGrammarAction extends AnAction {
    private static final Set<String> EXTENSIONS = Set.of("lexc", "twol", "twolc", "twoc");

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

    @Override public void update(@NotNull AnActionEvent e) {
        var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        e.getPresentation().setEnabledAndVisible(e.getProject() != null && e.getData(CommonDataKeys.EDITOR) != null
                && file != null && file.getExtension() != null && EXTENSIONS.contains(file.getExtension()));
    }

    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        var editor = e.getData(CommonDataKeys.EDITOR);
        if (editor != null && e.getProject() != null)
            show(e.getProject(), editor, editor.getCaretModel().getOffset());
    }

    /** Avoid retaining an old graph in editor highlighters. */
    static final class Explain implements IntentionAction {
        private final int offset;
        Explain(int offset) { this.offset = offset; }
        @Override public @NotNull String getText() { return "Explain grammar path and impact"; }
        @Override public @NotNull String getFamilyName() { return "Morphingbird"; }
        @Override public boolean startInWriteAction() { return false; }
        @Override public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
            return editor != null && !editor.isDisposed() && offset < editor.getDocument().getTextLength();
        }
        @Override public void invoke(@NotNull Project project, Editor editor, PsiFile file) {
            if (isAvailable(project, editor, file)) show(project, editor, offset);
        }
    }

    private record Row(String label, VirtualFile file, Document document, long stamp, int offset) {
        @Override public String toString() { return label; }

        boolean navigate(Project project) {
            if (project.isDisposed() || !file.isValid() || stamp != document.getModificationStamp()
                    || !file.equals(FileDocumentManager.getInstance().getFile(document))) return false;
            new OpenFileDescriptor(project, file, offset).navigate(true);
            return true;
        }
    }

    private record Result(GrammarReport report, List<Row> rows, SymbolIndex snapshot) {}

    private static Result prepare(Project project, VirtualFile source, int offset) {
        var service = MorphingbirdIndexService.getInstance(project);
        var index = service.getIndex(source);
        var report = service.currentAndComplete(source, index)
                ? index.explain(source.getPath(), offset, ProgressManager::checkCanceled)
                : GrammarReport.unavailable("Some project sources are missing or only partially loaded.");
        var rows = new ArrayList<Row>();
        for (var step : report.steps()) {
            ProgressManager.checkCanceled();
            var loc = step.location();
            var file = LocalFileSystem.getInstance().findFileByPath(loc.file);
            if (file == null) continue;
            var doc = FileDocumentManager.getInstance().getDocument(file);
            if (doc == null || loc.start < 0 || loc.end > doc.getTextLength()) continue;
            int line = doc.getLineNumber(loc.start);
            int end = Math.min(doc.getLineEndOffset(line), loc.start + 70);
            var text = doc.getImmutableCharSequence().subSequence(loc.start, end).toString().strip();
            String label = step.label() + "    " + text + "    ·    " + file.getName() + ":" + (line + 1);
            rows.add(new Row(label, file, doc, doc.getModificationStamp(), loc.start));
        }
        if (!report.upstream().isEmpty()) {
            var doc = FileDocumentManager.getInstance().getDocument(source);
            if (doc != null) rows.add(Math.min(rows.size(), 5), new Row(
                    "Find all " + report.upstream().size() + " upstream entries…",
                    source, doc, doc.getModificationStamp(), -1));
        }
        return new Result(report, rows, index);
    }

    // Allocate PSI pointers only after an explicit request for the full list.
    private static Usage[] usages(Project project, VirtualFile source, Result result) {
        if (!MorphingbirdIndexService.getInstance(project).currentAndComplete(source, result.snapshot))
            return null;
        var files = new HashMap<String, PsiFile>();
        var manager = PsiManager.getInstance(project);
        var hits = new ArrayList<Usage>(result.report.upstream().size());
        for (var ref : result.report.upstream()) {
            ProgressManager.checkCanceled();
            var file = files.computeIfAbsent(ref.file, path -> {
                var vf = LocalFileSystem.getInstance().findFileByPath(path);
                return vf == null ? null : manager.findFile(vf);
            });
            if (file == null || ref.end > file.getTextLength()) return null;
            hits.add(new UsageInfo2UsageAdapter(new UsageInfo(file, ref.start, ref.end)));
        }
        return hits.toArray(Usage[]::new);
    }

    private static void showUpstream(Project project, Editor editor, VirtualFile source, Result result) {
        ReadAction.nonBlocking(() -> usages(project, source, result))
                .withDocumentsCommitted(project)
                .expireWith(project)
                .expireWhen(editor::isDisposed)
                .coalesceBy(ExplainGrammarAction.class, editor, "upstream")
                .finishOnUiThread(ModalityState.defaultModalityState(), hits -> {
                    if (project.isDisposed() || editor.isDisposed()) return;
                    if (hits == null) {
                        HintManager.getInstance().showInformationHint(editor, "Source changed. Run Explain Grammar again.");
                        return;
                    }
                    display(project, result, hits);
                }).submit(AppExecutorUtil.getAppExecutorService());
    }

    private static void show(Project project, Editor editor, int offset) {
        Document doc = editor.getDocument();
        VirtualFile source = FileDocumentManager.getInstance().getFile(doc);
        if (source == null) return;
        long stamp = doc.getModificationStamp();
        ReadAction.nonBlocking(() -> prepare(project, source, offset))
                .withDocumentsCommitted(project)
                .expireWith(project)
                .expireWhen(() -> editor.isDisposed() || !source.isValid() || doc.getModificationStamp() != stamp)
                .coalesceBy(ExplainGrammarAction.class, editor)
                .finishOnUiThread(ModalityState.defaultModalityState(), result -> {
                    if (editor.isDisposed() || project.isDisposed()) return;
                    if (result.rows.isEmpty()) {
                        HintManager.getInstance().showInformationHint(editor, result.report.summary());
                        return;
                    }
                    popup(project, editor, source, result).showInBestPositionFor(editor);
                })
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private static UsageView display(Project project, Result result, Usage[] hits) {
        var presentation = new UsageViewPresentation();
        presentation.setTabName("Morphingbird — Upstream entries");
        presentation.setTabText(result.report.title());
        presentation.setCodeUsagesString("upstream entries");
        presentation.setScopeText("Structural paths");
        return UsageViewManager.getInstance(project).showUsages(UsageTarget.EMPTY_ARRAY, hits, presentation);
    }

    private static JBPopup popup(Project project, Editor editor, VirtualFile source, Result result) {
        return JBPopupFactory.getInstance().createPopupChooserBuilder(result.rows)
                .setTitle(result.report.title())
                .setAdText(result.report.summary())
                .setNamerForFiltering(Row::label)
                .setResizable(true)
                .setVisibleRowCount(14)
                .setItemChosenCallback(row -> {
                    if (row.offset < 0) showUpstream(project, editor, source, result);
                    else if (!row.navigate(project) && !editor.isDisposed())
                        HintManager.getInstance().showInformationHint(editor,
                                "Source changed. Run Explain Grammar again.");
                })
                .createPopup();
    }
}
