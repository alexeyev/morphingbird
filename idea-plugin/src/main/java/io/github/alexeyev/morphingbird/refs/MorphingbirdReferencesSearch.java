package io.github.alexeyev.morphingbird.refs;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import com.intellij.psi.search.PsiSearchScopeUtil;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.util.Processor;
import com.intellij.util.QueryExecutor;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import io.github.alexeyev.morphingbird.refs.SymbolTokenType.SymbolLeaf;
import org.jetbrains.annotations.NotNull;

/** The default word index cannot equate %<nom%>, <nom>, and nom. */
public final class MorphingbirdReferencesSearch implements QueryExecutor<PsiReference, ReferencesSearch.SearchParameters> {
    @Override public boolean execute(@NotNull ReferencesSearch.SearchParameters params,
                                     @NotNull Processor<? super PsiReference> consumer) {
        return ApplicationManager.getApplication().runReadAction((Computable<Boolean>) () -> {
            if (!(params.getElementToSearch() instanceof SymbolLeaf symbol) || !symbol.isValid()) return true;
            var source = symbol.getContainingFile().getVirtualFile();
            if (source == null) return true;
            var project = symbol.getProject();
            var index = MorphingbirdIndexService.getInstance(project).getIndex(source);
            String key = symbol.key();
            if (!symbol.declaration(index, source.getPath(), key)) return true;
            var locations = switch (symbol.kind()) {
                case CONTINUATION -> index.lexiconUsages(key, index.lexiconDefinition(key, source.getPath()));
                case TAG -> index.tagUsages(key);
                case ARCHIPHONEME -> index.archiphonemeUsages(key);
                case NAMED -> index.namedUsages(key);
            };
            var scope = params.getEffectiveSearchScope();
            var psi = PsiManager.getInstance(project);
            for (var loc : locations) {
                ProgressManager.checkCanceled();
                var file = LocalFileSystem.getInstance().findFileByPath(loc.file);
                if (file == null || !scope.contains(file)) continue;
                var f = psi.findFile(file);
                if (f == null) continue;
                var leaf = f.findElementAt(loc.start);
                if (leaf == null || !PsiSearchScopeUtil.isInScope(scope, leaf)) continue;
                var ref = leaf instanceof SymbolLeaf s ? s.getReference() : f.findReferenceAt(loc.start);
                if (ref != null && ref.isReferenceTo(symbol) && !consumer.process(ref)) return false;
            }
            return true;
        });
    }
}
