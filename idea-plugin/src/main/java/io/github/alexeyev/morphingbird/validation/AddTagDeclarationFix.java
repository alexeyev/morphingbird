package io.github.alexeyev.morphingbird.validation;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import io.github.alexeyev.morphingbird.core.SymbolIndex;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import org.jetbrains.annotations.NotNull;

import io.github.alexeyev.morphingbird.core.LexcParser;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;

/**
 * Quick-fix for an "undeclared tag" diagnostic: inserts the tag into a lexc
 * {@code Multichar_Symbols} block. The tag is written in lexc escaped form
 * ({@code %<nom%>}) at the end of the principal lexicon's symbol block, and that
 * file is opened so the user sees the change land.
 *
 * <p>If the principal lexc file differs from the one the squiggle is in (e.g.
 * the tag was flagged in a CG3 grammar), the fix still targets the lexc, since
 * {@code Multichar_Symbols} only lives there.</p>
 */
public final class AddTagDeclarationFix implements IntentionAction {

    private final String canonicalTag;   // e.g. "<nom>"

    public AddTagDeclarationFix(String canonicalTag) {
        this.canonicalTag = canonicalTag;
    }

    @Override
    public @NotNull String getText() {
        return "Declare tag " + canonicalTag + " in Multichar_Symbols";
    }

    @Override
    public @NotNull String getFamilyName() {
        return "Morphingbird";
    }

    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
        if (file == null || file.getVirtualFile() == null || !canonicalTag.matches("<[\\p{L}\\p{M}\\p{N}_.+\\-]+>")) return false;
        var source = file.getVirtualFile();
        var index = MorphingbirdIndexService.getInstance(project).getIndex(source);
        return index.tagDeclarations(canonicalTag).isEmpty() && index.multicharFileFor(source.getPath()) != null
                && index.tagUsages(canonicalTag).stream().anyMatch(l -> l.file.equals(source.getPath()));
    }

    @Override
    public void invoke(@NotNull Project project, Editor editor, PsiFile file) {
        if (!isAvailable(project, editor, file)) return;
        var service = MorphingbirdIndexService.getInstance(project);
        var source = file.getVirtualFile();
        SymbolIndex index = service.getIndex(source);
        String target = index.multicharFileFor(source.getPath());
        if (target == null) return;
        VirtualFile vf = LocalFileSystem.getInstance().findFileByPath(target);
        if (vf == null || !ReadonlyStatusHandler.ensureFilesWritable(project, vf)) return;
        var manager = FileDocumentManager.getInstance();
        Document doc = manager.getDocument(vf);
        if (doc == null || manager.isPartialPreviewOfALargeFile(doc)) return;
        int offset = index.multicharInsertOffset(target);
        if (offset < 0 || offset != LexcParser.parse(doc.getText()).multicharInsertOffset) return;
        // Keep an inline explanation on the symbol it originally followed.
        int lineEnd = doc.getLineEndOffset(doc.getLineNumber(offset));
        String tail = doc.getText().substring(offset, lineEnd).stripLeading();
        int at = tail.startsWith("!") || tail.isBlank() ? lineEnd : offset;
        long stamp = doc.getModificationStamp();
        String insertion = "\n%<" + canonicalTag.substring(1, canonicalTag.length() - 1) + "%>";
        boolean[] written = {false};
        WriteCommandAction.runWriteCommandAction(project, getText(), getFamilyName(), () -> {
            // The IDE can refresh the VFS during write preparation. A new
            // snapshot is fine only if it still describes exactly this insertion.
            var live = service.getIndex(source);
            if (!service.currentAndComplete(source, live) || !source.isValid() || !vf.isValid()
                    || !target.equals(vf.getPath()) || !target.equals(live.multicharFileFor(source.getPath()))
                    || !live.tagDeclarations(canonicalTag).isEmpty()
                    || live.tagUsages(canonicalTag).stream().noneMatch(l -> l.file.equals(source.getPath()))
                    || live.multicharInsertOffset(target) != offset || doc.getModificationStamp() != stamp
                    || !vf.isWritable() || !doc.isWritable() || doc.getOffsetGuard(at) != null) return;
            doc.insertString(at, insertion);
            PsiDocumentManager.getInstance(project).commitDocument(doc);
            written[0] = true;
        });
        if (written[0]) new OpenFileDescriptor(project, vf, at + 1).navigate(true);
    }

    @Override
    public boolean startInWriteAction() {
        // We manage our own write action (and navigate afterwards).
        return false;
    }
}
