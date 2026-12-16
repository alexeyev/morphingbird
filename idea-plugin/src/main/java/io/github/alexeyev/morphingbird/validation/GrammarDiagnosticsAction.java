package io.github.alexeyev.morphingbird.validation;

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
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import io.github.alexeyev.morphingbird.core.FileDiagnostics;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.*;

/** Access every occurrence, including those outside the editor's large-file preview. */
public final class GrammarDiagnosticsAction extends AnAction {
    private static final String TITLE = "Grammar Diagnostics";
    private static final Set<String> EXTENSIONS = Set.of("lexc", "twol", "twoc", "twolc", "rlx",
            "lexd", "udx", "dix", "lsx", "metadix");

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

    @Override public void update(@NotNull AnActionEvent e) {
        var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        e.getPresentation().setEnabledAndVisible(e.getProject() != null && file != null && !file.isDirectory()
                && file.getExtension() != null && EXTENSIONS.contains(file.getExtension()));
    }

    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        var source = e.getData(CommonDataKeys.VIRTUAL_FILE);
        if (e.getProject() != null && source != null) show(e.getProject(), source);
    }

    static final class Browse implements IntentionAction {
        @Override public @NotNull String getText() { return "Browse all grammar diagnostics"; }
        @Override public @NotNull String getFamilyName() { return "Morphingbird"; }
        @Override public boolean startInWriteAction() { return false; }
        @Override public boolean isAvailable(@NotNull Project p, Editor e, PsiFile file) {
            return file != null && file.getVirtualFile() != null;
        }
        @Override public void invoke(@NotNull Project project, Editor editor, PsiFile file) {
            if (isAvailable(project, editor, file)) show(project, file.getVirtualFile());
        }
    }

    record Place(int offset, String label) {
        @Override public String toString() { return label; }
    }
    record Row(String label, List<Place> places) {
        @Override public String toString() { return label; }
    }
    record Report(List<Row> rows, String note, Document document, long stamp, long fileStamp) {
        boolean current(VirtualFile source) {
            var manager = FileDocumentManager.getInstance();
            var doc = manager.getCachedDocument(source);
            return source.isValid() && source.getModificationStamp() == fileStamp
                    && (document == null ? doc == null || !manager.isDocumentUnsaved(doc)
                        : doc == document && doc.getModificationStamp() == stamp);
        }
    }

    static Report prepare(Project project, VirtualFile source) {
        var manager = FileDocumentManager.getInstance();
        var doc = manager.getCachedDocument(source);
        var service = MorphingbirdIndexService.getInstance(project);
        var index = service.getIndex(source);
        boolean complete = service.currentAndComplete(source, index);
        FileDiagnostics results = complete
                ? index.inspectFile(source.getPath(), ProgressManager::checkCanceled)
                : new FileDiagnostics(List.of(), 0, "Incomplete index. Checks skipped until all sources are readable.");
        String note = results.coverage();
        var rows = new ArrayList<Row>();
        if (results.total() > 0) {
            try {
                CharSequence text = doc == null || manager.isPartialPreviewOfALargeFile(doc)
                        ? VfsUtilCore.loadText(source) : doc.getImmutableCharSequence();
                rows.addAll(locations(results, text));
                String totals = results.total() == 1 ? "One finding."
                        : results.total() + " occurrences in " + (rows.size() == 1 ? "one group." : rows.size() + " groups.");
                note = totals + " " + note;
            } catch (IOException e) {
                note = "Could not read the complete file.";
            }
        } else if (complete) {
            note = "No findings from completed checks. " + note;
        }
        return new Report(List.copyOf(rows), note.strip(), doc, doc == null ? -1 : doc.getModificationStamp(),
                source.getModificationStamp());
    }

    // One forward pass over the source. Keep only short excerpts for the popup.
    private static List<Row> locations(FileDiagnostics report, CharSequence text) {
        var places = new TreeMap<Integer, Place>();
        for (var g : report.groups()) {
            ProgressManager.checkCanceled();
            for (var d : g.occurrences()) {
                if ((places.size() & 1023) == 0) ProgressManager.checkCanceled();
                places.put(d.loc.start, null);
            }
        }
        int cursor = 0, line = 1, start = 0;
        for (var entry : places.entrySet()) {
            int offset = entry.getKey();
            while (cursor < offset && cursor < text.length()) {
                if ((cursor & 16383) == 0) ProgressManager.checkCanceled();
                if (text.charAt(cursor++) == '\n') { line++; start = cursor; }
            }
            int a = Math.max(start, offset - 55), b = cursor;
            while (b < text.length() && b < offset + 95 && text.charAt(b) != '\n') b++;
            String excerpt = text.subSequence(Math.min(a, b), b).toString().strip();
            entry.setValue(new Place(offset, line + ":" + (offset - start + 1) + "  " + excerpt));
        }
        var rows = new ArrayList<Row>();
        for (var group : report.groups()) {
            ProgressManager.checkCanceled();
            var items = group.occurrences().stream().map(d -> places.get(d.loc.start)).toList();
            rows.add(new Row((items.size() > 1 ? items.size() + "×  " : "") + group.first().message, items));
        }
        return rows;
    }

    private static void show(Project project, VirtualFile source) {
        ReadAction.nonBlocking(() -> prepare(project, source))
                .withDocumentsCommitted(project).expireWith(project).expireWhen(() -> !source.isValid())
                .coalesceBy(GrammarDiagnosticsAction.class, project, source)
                .finishOnUiThread(ModalityState.defaultModalityState(), result -> {
                    if (project.isDisposed()) return;
                    if (result.rows.isEmpty()) {
                        Messages.showInfoMessage(project, result.note, TITLE);
                        return;
                    }
                    JBPopupFactory.getInstance().createPopupChooserBuilder(result.rows)
                            .setTitle(TITLE + " — " + source.getName()).setAdText(result.note)
                            .setNamerForFiltering(Row::label).setResizable(true).setVisibleRowCount(14)
                            .setItemChosenCallback(row -> {
                                if (row.places.size() == 1) visit(project, source, result, row.places.getFirst());
                                else JBPopupFactory.getInstance().createPopupChooserBuilder(row.places)
                                        .setTitle(row.label).setNamerForFiltering(Place::label)
                                        .setResizable(true).setVisibleRowCount(14)
                                        .setItemChosenCallback(place -> visit(project, source, result, place))
                                        .createPopup().showCenteredInCurrentWindow(project);
                            }).createPopup().showCenteredInCurrentWindow(project);
                }).submit(AppExecutorUtil.getAppExecutorService());
    }

    private static void visit(Project p, VirtualFile source, Report report, Place place) {
        if (p.isDisposed()) return;
        if (!report.current(source)) {
            Messages.showInfoMessage(p, "Source changed. Run Grammar Diagnostics again.", TITLE);
            return;
        }
        var manager = FileDocumentManager.getInstance();
        Document doc = manager.getDocument(source);
        if (doc == null || place.offset >= doc.getTextLength()) {
            Messages.showInfoMessage(p, "Outside the editor preview\n" + place.label, TITLE);
            return;
        }
        new OpenFileDescriptor(p, source, place.offset).navigate(true);
    }
}
