package io.github.alexeyev.morphingbird.nav;

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler;
import com.intellij.openapi.editor.Editor;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import io.github.alexeyev.morphingbird.refs.SymbolTokenType.SymbolLeaf;
import org.jetbrains.annotations.Nullable;
import io.github.alexeyev.morphingbird.run.ModuleFiles;

public final class MorphingbirdGotoDeclarationHandler implements GotoDeclarationHandler {
    @Override public PsiElement @Nullable [] getGotoDeclarationTargets(@Nullable PsiElement source,
                                                                        int offset, Editor editor) {
        var ref = source instanceof SymbolLeaf symbol ? symbol.reference(true) : null;
        if (ref == null) {
            if (source == null || editor == null || source.getContainingFile() == null) return null;
            var file = source.getContainingFile().getVirtualFile();
            if (file == null) return null;
            if ("lexc".equals(file.getExtension())) {
                var index = MorphingbirdIndexService.getInstance(source.getProject()).getIndex(file);
                var hit = index.classForEntry(file.getPath(), offset, editor.getDocument().getCharsSequence());
                if (hit == null) return null;
                var target = LocalFileSystem.getInstance().findFileByPath(hit.file);
                var psi = target == null ? null : PsiManager.getInstance(source.getProject()).findFile(target);
                var leaf = psi == null ? null : psi.findElementAt(hit.start);
                return leaf == null ? null : new PsiElement[]{leaf};
            }
            if (!source.getContainingFile().getName().endsWith(".txt")) return null;
            var doc = editor.getDocument();
            if (offset < 0 || offset >= doc.getTextLength()) return null;
            int line = doc.getLineNumber(offset);
            int first = doc.getLineStartOffset(line), last = doc.getLineEndOffset(line);
            if (last - first > 1024) return null;
            String input = doc.getCharsSequence().subSequence(first, last).toString().strip();
            if (input.isEmpty() || input.startsWith("#")) return null;
            var hits = ModuleFiles.testTargets(source.getContainingFile(), input);
            return hits.isEmpty() ? null : hits.toArray(PsiElement.EMPTY_ARRAY);
        }
        var targets = ref.targets(true);
        return targets.isEmpty() ? null : targets.toArray(PsiElement.EMPTY_ARRAY);
    }
}
