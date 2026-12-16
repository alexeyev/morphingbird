package io.github.alexeyev.morphingbird.index;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootModificationTracker;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.openapi.vfs.*;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.psi.util.*;
import io.github.alexeyev.morphingbird.core.*;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Document offsets throughout. Access under an IDE read or write action. */
@Service(Service.Level.PROJECT)
public final class MorphingbirdIndexService implements Disposable {
    private static final Logger LOG = Logger.getInstance(MorphingbirdIndexService.class);
    private static final Set<String> TYPES = Set.of("lexc", "twol", "twoc", "twolc", "rlx",
            "dix", "lsx", "metadix", "lexd", "udx");
    private final Project project;
    private final Map<VirtualFile, Part> parts = new ConcurrentHashMap<>();
    private final CachedValue<Catalog> catalog;
    private final SimpleModificationTracker changed = new SimpleModificationTracker();
    private final CachedValue<Map<String, Snapshot>> graphs;
    private record Part(String path, long stamp, SymbolIndex symbols) {}
    private record Catalog(Map<VirtualFile, String> scopes, Map<String, List<VirtualFile>> files) {}
    private record Snapshot(SymbolIndex index, boolean complete) {}

    public MorphingbirdIndexService(Project project) {
        this.project = project;
        var manager = CachedValuesManager.getManager(project);
        var roots = ProjectRootModificationTracker.getInstance(project);
        var structure = VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS;
        catalog = manager.createCachedValue(() ->
                CachedValueProvider.Result.create(discover(), roots, structure), false);
        graphs = manager.createCachedValue(() ->
                CachedValueProvider.Result.create(new ConcurrentHashMap<>(), roots, structure, changed), false);

        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override public void documentChanged(@NotNull DocumentEvent e) {
                invalidate(FileDocumentManager.getInstance().getFile(e.getDocument()));
            }
        }, this);
        project.getMessageBus().connect(this).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
                for (var e : events) invalidate(e.getFile());
            }
        });
    }

    private void invalidate(VirtualFile file) {
        if (file != null && parts.remove(file) != null) changed.incModificationCount();
    }

    private static boolean buildFile(VirtualFile file) {
        return file.getName().equals("Makefile.am") || (file.getName().equals("Makefile")
                && file.getParent().findChild("Makefile.am") == null);
    }

    private Catalog discover() {
        Map<VirtualFile, String> scopes = new HashMap<>();
        Map<String, List<VirtualFile>> files = new TreeMap<>();
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        index.iterateContent(file -> {
            ProgressManager.checkCanceled();
            if (file.isDirectory() || (!buildFile(file)
                    && (file.getExtension() == null || !TYPES.contains(file.getExtension())))) return true;
            VirtualFile root = index.getContentRootForFile(file);
            if (root == null) return true;
            VirtualFile dir = file.getParent();
            while (dir != null && !dir.equals(root)) {
                if (dir.findChild("modes.xml") != null || dir.findChild("Makefile.am") != null
                        || dir.findChild("Makefile") != null) break;
                dir = dir.getParent();
            }
            String scope = (dir == null ? root : dir).getPath();
            scopes.put(file, scope);
            files.computeIfAbsent(scope, k -> new ArrayList<>()).add(file);
            return true;
        });
        files.values().forEach(list -> list.sort(Comparator.comparing(VirtualFile::getPath)));
        parts.keySet().retainAll(scopes.keySet());
        return new Catalog(scopes, files);
    }

    private Part read(VirtualFile file) {
        var documents = FileDocumentManager.getInstance();
        var doc = documents.getCachedDocument(file);
        // A read-only preview is a prefix. Index the complete VFS text, never
        // the prefix. No full PSI tree or change to IDE size limits is needed.
        if (doc != null && documents.isPartialPreviewOfALargeFile(doc)) {
            if (documents.isDocumentUnsaved(doc)) return null;
            doc = null;
        }
        long stamp = doc == null ? file.getModificationStamp() : doc.getModificationStamp();
        String id = file.getPath();
        var cached = parts.get(file);
        if (cached != null && cached.stamp == stamp && cached.path.equals(id)) return cached;
        String text;
        try {
            // VfsUtilCore decodes the file with the platform charset and normalizes CRLF.
            text = doc == null ? VfsUtilCore.loadText(file) : doc.getImmutableCharSequence().toString();
        } catch (IOException e) {
            LOG.warn("Could not read " + id, e);
            return null;
        }
        var index = new SymbolIndex();
        if (buildFile(file)) index.addMakefile(file.getParent().getPath(), text);
        else switch (Objects.toString(file.getExtension(), "")) {
            case "lexc" -> index.addLexc(id, LexcParser.parse(text, ProgressManager::checkCanceled));
            case "twol", "twoc", "twolc" -> index.addTwol(id, TwolModel.parse(text, ProgressManager::checkCanceled));
            case "rlx" -> index.addCg3(id, Cg3Model.parse(text, ProgressManager::checkCanceled));
            case "lexd" -> index.addLexd(id, LexdModel.parse(text));
            case "udx" -> index.addUdx(id, UdxModel.parse(text));
            case "dix", "lsx", "metadix" -> index.addDix(id, DixModel.parse(text, ProgressManager::checkCanceled));
        }
        var result = new Part(id, stamp, index);
        parts.put(file, result);
        return result;
    }

    private Snapshot snapshot(VirtualFile source) {
        Catalog c = catalog.getValue();
        String scope = source == null ? "" : c.scopes.get(source);
        if (scope == null) return new Snapshot(new SymbolIndex(), false);
        return graphs.getValue().computeIfAbsent(scope, key -> {
            List<SymbolIndex> contributions = new ArrayList<>();
            boolean complete = true;
            for (var entry : c.files.entrySet()) {
                if (!key.isEmpty() && !key.equals(entry.getKey())) continue;
                for (var vf : entry.getValue()) {
                    ProgressManager.checkCanceled();
                    var p = read(vf);
                    if (p == null) complete = false;
                    else contributions.add(p.symbols);
                }
            }
            return new Snapshot(SymbolIndex.join(contributions), complete);
        });
    }

    public static MorphingbirdIndexService getInstance(Project project) {
        return project.getService(MorphingbirdIndexService.class);
    }

    /** Global symbol picker and project reports only. */
    public SymbolIndex getIndex() { return snapshot(null).index; }
    public SymbolIndex getIndex(VirtualFile file) { return snapshot(file).index; }

    public boolean currentAndComplete(VirtualFile file, SymbolIndex expected) {
        Snapshot s = snapshot(file);
        return s.complete && s.index == expected;
    }

    @Override public void dispose() { parts.clear(); }
}
