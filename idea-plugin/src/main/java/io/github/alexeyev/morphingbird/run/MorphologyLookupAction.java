package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import io.github.alexeyev.morphingbird.core.MorphologyLookup;
import io.github.alexeyev.morphingbird.core.MorphologyLookup.*;
import io.github.alexeyev.morphingbird.core.SourceTrace;
import io.github.alexeyev.morphingbird.core.LexcExamples;
import io.github.alexeyev.morphingbird.core.LexcTestForms;
import io.github.alexeyev.morphingbird.core.LexcExamples.Example;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Session-local comparison. The dialog can stay open while a dictionary is rebuilt. */
public final class MorphologyLookupAction extends AnAction {
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
    @Override public void update(@NotNull AnActionEvent e) { e.getPresentation().setEnabled(e.getProject() != null); }
    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;
        var selected = e.getData(CommonDataKeys.VIRTUAL_FILE);
        var editor = e.getData(CommonDataKeys.EDITOR);
        var selection = editor == null ? null : editor.getSelectionModel().getSelectedText();
        com.intellij.openapi.application.ReadAction.nonBlocking(() -> defaults(project, selected))
                .expireWith(project)
                .finishOnUiThread(com.intellij.openapi.application.ModalityState.defaultModalityState(), files -> {
                    var dialog = new Workbench(project, selected);
                    dialog.applyDefaults(files);
                    if (selection != null && selection.length() <= 4096) dialog.inputs.setText(selection.strip());
                    dialog.show();
                }).submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
    }

    private static java.util.Map<String,String> defaults(Project project, VirtualFile selected) {
        var root = ModuleFiles.resolve(project, selected, false);
        var result = new java.util.HashMap<String,String>();
        if (root == null) return result;
        var src = ModuleFiles.sourceFor(root, ".lexc", null);
        var tw = ModuleFiles.sourceFor(root, ".twol", null);
        if (src != null) result.put("lexc", src.getPath());
        if (tw != null) result.put("twol", tw.getPath());
        for (String suffix : List.of(".automorf.hfst", ".autogen.hfst")) {
            var binary = ModuleFiles.unique(root, suffix);
            if (binary != null) result.put(suffix.contains("gen") ? "generator" : "analyzer", binary.getPath());
        }
        var compiled = ModuleFiles.unique(root.findChild(".deps"), ".twol.hfst");
        if (compiled != null) result.put("rules", compiled.getPath());
        return result;
    }

    private record Reading(String analysis, String form, boolean lost) {
        @Override public String toString() { return (lost ? "[Lost] " : "") + form + "   ↔   " + analysis; }
    }

    private static final class Workbench extends DialogWrapper {
        private final Project project;
        private final TextFieldWithBrowseButton analyzer = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton generator = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton lexc = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton twol = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton rules = new TextFieldWithBrowseButton();
        private final JComboBox<String> mode = new JComboBox<>(new String[]{"Analyze", "Generate"});
        private final JComboBox<Reading> readings = new JComboBox<>();
        private final JBTextArea inputs = new JBTextArea(8, 22);
        private final JBTextArea output = new JBTextArea();
        private final JBTextArea trace = new JBTextArea();
        private final JLabel status = new JLabel("Choose a compiled analyzer or generator. Enter one input per line.");
        private final JButton run = new JButton("Run");
        private final JButton pin = new JButton("Pin results");
        private final JButton reset = new JButton("Clear baseline");
        private final JButton explain = new JButton("Trace reading");
        private final JTabbedPane tabs = new JTabbedPane();
        private Snapshot current, pinned;
        private String currentWarning = "", pinnedWarning = "";
        private boolean running;
        private final String[] buffers = {"", ""};
        private int activeMode;

        private final JButton examples = new JButton("Find a model entry");
        private final JButton search = new JButton("Search");
        private final JButton jump = new JButton("Go to entry");
        private final JButton jumpClass = new JButton("Go to class");
        private final JTextField word = new JTextField(), model = new JTextField(), group = new JTextField();
        private final JList<Example> matches = new com.intellij.ui.components.JBList<>();
        private final JBTextArea draft = new JBTextArea(2, 20);
        private final JTextField testSurface = new JTextField(), testAnalysis = new JTextField();
        private final JButton trySurface = new JButton("Analyze form"), tryAnalysis = new JButton("Generate form");
        private String matchSource = "";
        private String matchPath = "";

        private final JTextField lemma = new JTextField();
        private final JCheckBox includeForms = new JCheckBox("Include surfaces using the selected HFST generator");
        private final JButton suggest = new JButton("Suggest tests");
        private final JButton remember = new JButton("Remember sample"), forget = new JButton("Forget earlier sample");
        private final JButton addReadings = new JButton("Add readings to Generate");
        private final JButton addForms = new JButton("Add surfaces to Analyze");
        private final JLabel origin = new JLabel("Choose a lemma and suggest tests before editing its class.");
        private final JList<TestRow> suggestions = new com.intellij.ui.components.JBList<>();
        private TestSample earlier, latest;
        private record TestSample(LexcTestForms.Sample sample, Snapshot outputs, String warning) {
            String label() {
                var classes = sample.classes().stream().limit(4).toList();
                return sample.lemma() + " via " + (classes.isEmpty() ? "no literal entry" : String.join(", ", classes))
                        + (sample.classes().size() > 4 ? "…" : "") + (sample.limited() ? " (limited)" : "")
                        + (warning.isEmpty() ? "" : " (build warning)");
            }
            String surface(String reading, java.util.Set<String> forms) {
                if (outputs == null) return "";
                var found = outputs.readings().getOrDefault(reading, java.util.Set.of());
                forms.addAll(found);
                return found.isEmpty() ? "no output" : String.join(" / ", found);
            }
        }
        private record TestRow(String reading, List<String> forms, String description) {
            @Override public String toString() { return description; }
        }

        private JComponent suggestionsPanel() {
            var panel = new JPanel(new BorderLayout(0, 6));
            var top = new JPanel(new BorderLayout());
            top.add(fields("Lemma", lemma), BorderLayout.NORTH);
            var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
            for (var c : List.of(suggest, remember, forget)) actions.add(c);
            top.add(actions);
            top.add(includeForms, BorderLayout.SOUTH);
            panel.add(top, BorderLayout.NORTH);
            var list = new JPanel(new BorderLayout(0, 4));
            list.add(origin, BorderLayout.NORTH);
            list.add(new JBScrollPane(suggestions));
            panel.add(list);
            var bottom = new JPanel(new BorderLayout());
            bottom.add(new JLabel("Samples follow short, literal tag paths. Missing rows alone cannot prove a lost reading."));
            var send = new JPanel(new FlowLayout(FlowLayout.LEADING));
            send.add(addReadings);
            send.add(addForms);
            bottom.add(send, BorderLayout.SOUTH);
            panel.add(bottom, BorderLayout.SOUTH);
            suggest.addActionListener(e -> propose());
            lemma.addActionListener(e -> suggest.doClick());
            remember.addActionListener(e -> {
                earlier = latest;
                displayTests();
                status.setText("Sample kept in this dialog. Edit the source or choose another file, then suggest tests again.");
            });
            forget.addActionListener(e -> { earlier = null; displayTests(); });
            suggestions.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) controls(); });
            addReadings.addActionListener(e -> addInput(String.join("\n", suggestions.getSelectedValuesList()
                    .stream().map(TestRow::reading).toList()), 1));
            addForms.addActionListener(e -> addInput(String.join("\n", suggestions.getSelectedValuesList()
                    .stream().flatMap(r -> r.forms.stream()).distinct().toList()), 0));
            return panel;
        }

        private void propose() {
            String path = lexc.getText().strip(), key = LexcExamples.lemma(lemma.getText());
            String binary = generator.getText().strip();
            boolean generate = includeForms.isSelected();
            if (path.isEmpty() || key.isEmpty()) {
                status.setText("Select a lexc source and enter one lemma.");
                return;
            }
            if (earlier != null && !earlier.sample.lemma().equals(key)) {
                status.setText("Forget the earlier sample before changing lemma.");
                return;
            }
            if (generate && binary.isEmpty()) {
                status.setText("Select a generator in Lookup and comparison, or turn off surfaces.");
                return;
            }
            background("Collecting test readings", () -> {
                var sample = LexcTestForms.suggest(source(path), key, this::cancel);
                if (!generate || sample.readings().isEmpty()) return new TestSample(sample, null, "");
                var outputs = MorphologyLookup.lookup(Path.of(binary), Direction.GENERATE,
                        String.join("\n", sample.readings()), this::cancel);
                return new TestSample(sample, outputs, BuildStatus.lookup(Path.of(binary), path));
            }, result -> { latest = result; displayTests(); });
        }

        private void displayTests() {
            if (latest == null) return;
            var previous = earlier == null ? List.<String>of() : earlier.sample.readings();
            var current = latest.sample.readings();
            var keys = new java.util.LinkedHashSet<>(previous);
            keys.addAll(current);
            var distinct = new java.util.ArrayList<TestRow>();
            var common = new java.util.ArrayList<TestRow>();
            for (var key : keys) {
                boolean before = previous.contains(key), now = current.contains(key);
                var forms = new java.util.LinkedHashSet<String>();
                String a = before ? earlier.surface(key, forms) : "";
                String b = now ? latest.surface(key, forms) : "";
                String label = before && now ? "Both" : before ? "Earlier" : "Current";
                String spellings = a.isEmpty() ? b : b.isEmpty() || a.equals(b) ? a : a + " → " + b;
                if (before && now && a.isEmpty() != b.isEmpty())
                    spellings += a.isEmpty() ? " (current generator)" : " (earlier generator)";
                String text = label + "    " + key + (spellings.isEmpty() ? "" : "    ·    " + spellings);
                var row = new TestRow(key, List.copyOf(forms), text);
                (before && now && a.equals(b) ? common : distinct).add(row);
            }
            distinct.addAll(common);
            suggestions.setListData(distinct.toArray(TestRow[]::new));
            if (!distinct.isEmpty()) suggestions.setSelectedIndex(0);
            origin.setText((earlier == null ? "" : "Earlier   " + earlier.label() + "     ") + "Current   " + latest.label());
            String warning = (earlier == null ? "" : earlier.warning) + latest.warning;
            origin.setToolTipText(warning.isEmpty() ? null : warning);
            status.setText((warning.isEmpty() ? "" : "Build warning. Check the generator. ")
                    + (distinct.isEmpty() ? "No literal examples found. Check the lemma, source and continuation."
                    : pinned != null ? "Clear the pinned lookup before adding test inputs."
                    : distinct.size() + " candidate readings. Select one or more to add to the lookup inputs."));
            controls();
        }

        private JComponent examplesPanel() {
            var panel = new JPanel(new BorderLayout(0, 6));
            var filter = new JPanel(new BorderLayout());
            filter.add(fields("New lemma", word, "Model word", model, "Lexicon or class", group));
            filter.add(search, BorderLayout.EAST);
            filter.add(new JLabel("Search by spelling, or enter a known model and optional class. Check the grammar before using a draft."),
                    BorderLayout.NORTH);
            panel.add(filter, BorderLayout.NORTH);
            matches.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            matches.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) selectExample(); });
            panel.add(new JBScrollPane(matches));
            var lower = new JPanel(new BorderLayout());
            var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
            buttons.add(jump);
            buttons.add(jumpClass);
            buttons.add(new JLabel("Draft only. Copy reviewed text into the source."));
            lower.add(buttons, BorderLayout.NORTH);
            var notes = new JPanel(new BorderLayout());
            draft.setLineWrap(true);
            draft.setWrapStyleWord(true);
            notes.add(fields("Entry draft", new JBScrollPane(draft), "Test surface", testSurface,
                    "Test reading", testAnalysis), BorderLayout.CENTER);
            var send = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
            send.add(trySurface);
            send.add(tryAnalysis);
            send.add(new JLabel("Adds one input to the workbench. Clear a pinned baseline first."));
            notes.add(send, BorderLayout.SOUTH);
            lower.add(notes);
            panel.add(lower, BorderLayout.SOUTH);
            search.addActionListener(e -> findExamples());
            for (var f : List.of(word, model, group)) f.addActionListener(e -> findExamples());
            word.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { selectExample(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { selectExample(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) {}
            });
            jump.addActionListener(e -> navigate(false));
            jumpClass.addActionListener(e -> navigate(true));
            trySurface.addActionListener(e -> addInput(testSurface.getText(), 0));
            tryAnalysis.addActionListener(e -> addInput(testAnalysis.getText(), 1));
            return panel;
        }

        private void addInput(String text, int index) {
            text = text.strip();
            if (text.isEmpty() || pinned != null) return;
            mode.setSelectedIndex(index);
            var all = new java.util.LinkedHashSet<String>();
            for (var line : List.of(inputs.getText(), text)) {
                line.lines().map(String::strip).filter(t -> !t.isEmpty()).forEach(all::add);
            }
            inputs.setText(String.join("\n", all));
            tabs.setSelectedIndex(0);
            status.setText("Review the inputs and run against a rebuilt binary.");
        }

        private void openExamples() {
            String selected = inputs.getSelectedText();
            String key = selected != null ? selected.strip() : "";
            if (key.isEmpty() && current != null)
                key = current.readings().entrySet().stream().filter(e -> e.getValue().isEmpty())
                        .map(java.util.Map.Entry::getKey).findFirst().orElse("");
            if (key.isEmpty()) key = inputs.getText().lines().filter(s -> !s.isBlank()).findFirst().orElse("");
            String lemma = LexcExamples.lemma(key);
            word.setText(lemma);
            model.setText(lemma);
            group.setText("");
            tabs.setSelectedIndex(2);
            if (!lemma.isEmpty()) findExamples();
            else status.setText("Enter a lemma or a known model word and choose Search.");
        }

        private record ExampleResults(String text, List<Example> items) {}
        private void findExamples() {
            String path = lexc.getText().strip();
            String query = model.getText().isBlank() ? word.getText() : model.getText();
            String section = group.getText();
            if (path.isEmpty()) {
                matches.setListData(new Example[0]);
                status.setText("Choose a lexc source above, then click Search.");
                return;
            }
            background("Finding literal stems", () -> {
                String src = source(path);
                return new ExampleResults(src, LexcExamples.search(src, query, section, this::cancel));
            }, result -> {
                matchSource = result.text;
                matchPath = path;
                matches.setListData(result.items.toArray(Example[]::new));
                if (!result.items.isEmpty()) matches.setSelectedIndex(0);
                else selectExample();
                status.setText(result.items.isEmpty() ? "No literal entries found. Try a different model, class or source."
                        : "Showing up to 30 examples by spelling. Choose an entry with the intended grammar.");
            });
        }

        private void selectExample() {
            var item = matches.getSelectedValue();
            String lemma = word.getText().strip();
            draft.setText(item == null ? "" : item.draft(lemma));
            testSurface.setText(lemma);
            String reading = lemma;
            if (item != null && current != null && current.direction() == Direction.ANALYZE) {
                var known = current.readings().getOrDefault(item.surface(), java.util.Set.of());
                String template = known.stream().filter(s -> s.startsWith(item.lemma() + "<") && !s.contains("+"))
                        .min(java.util.Comparator.comparingInt(String::length)).orElse("");
                if (!template.isEmpty()) reading += template.substring(item.lemma().length());
            }
            testAnalysis.setText(reading);
            controls();
        }

        private void navigate(boolean definition) {
            var hit = matches.getSelectedValue();
            if (hit == null) return;
            String path = matchPath;
            String text = matchSource;
            if (!path.equals(lexc.getText().strip())) {
                status.setText("The selected source changed. Search again.");
                return;
            }
            background("Checking source location", () -> {
                if (!text.equals(source(path))) return null;
                return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(path).toAbsolutePath());
            }, file -> {
                if (file == null || !file.isValid()) {
                    status.setText("The source has changed. Search again.");
                    return;
                }
                int offset = definition ? hit.declaration() : hit.offset();
                VirtualFile dest = file;
                if (definition && offset < 0) {
                    var loc = io.github.alexeyev.morphingbird.index.MorphingbirdIndexService.getInstance(project)
                            .getIndex(file).lexiconDefinition(hit.continuation(), file.getPath());
                    if (loc == null) {
                        status.setText("No unique class definition found in this module.");
                        return;
                    }
                    dest = LocalFileSystem.getInstance().findFileByPath(loc.file);
                    offset = loc.start;
                }
                if (dest != null) new com.intellij.openapi.fileEditor.OpenFileDescriptor(project, dest, offset).navigate(true);
                status.setText("Selected " + hit);
            });
        }

        private void applyDefaults(java.util.Map<String,String> files) {
            if (!lexc.getText().isBlank() && !lexc.getText().equals(files.get("lexc"))) return;
            if (!twol.getText().isBlank() && !twol.getText().equals(files.get("twol"))) return;
            java.util.Map.of("lexc", lexc, "twol", twol, "analyzer", analyzer,
                    "generator", generator, "rules", rules).forEach((id, f) -> {
                if (f.getText().isBlank() && files.containsKey(id)) f.setText(files.get(id));
            });
        }

        Workbench(Project project, VirtualFile selected) {
            super(project);
            this.project = project;
            setTitle("Morphingbird — Analyze and Compare");
            setModal(false);
            for (var field : List.of(analyzer, generator, lexc, twol, rules)) {
                field.addBrowseFolderListener(project, FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor());
            }
            if (selected != null && !selected.isDirectory() && selected.isInLocalFileSystem()) {
                var name = selected.getName();
                if (name.endsWith(".lexc")) lexc.setText(selected.getPath());
                else if (name.endsWith(".twol") || name.endsWith(".twoc") || name.endsWith(".twolc")) twol.setText(selected.getPath());
                else if (name.endsWith(".twol.hfst")) rules.setText(selected.getPath());
                else if (name.endsWith(".hfst") || name.endsWith(".hfstol")) {
                    if (name.contains("autogen") || name.contains("gen.")) {
                        generator.setText(selected.getPath());
                        mode.setSelectedIndex(1);
                    } else analyzer.setText(selected.getPath());
                }
            }
            activeMode = mode.getSelectedIndex();
            mode.addActionListener(e -> {
                if (pinned == null && activeMode != mode.getSelectedIndex()) {
                    buffers[activeMode] = inputs.getText();
                    activeMode = mode.getSelectedIndex();
                    inputs.setText(buffers[activeMode]);
                    current = null;
                    readings.removeAllItems();
                    output.setText("");
                    trace.setText("");
                    status.setText("Enter inputs for the selected direction, then click Run.");
                    controls();
                }
            });
            examples.addActionListener(e -> openExamples());
            run.addActionListener(e -> lookup());
            pin.addActionListener(e -> {
                pinned = current;
                pinnedWarning = currentWarning;
                updateReadings();
                inputs.setText(String.join("\n", pinned.readings().keySet()));
                mode.setSelectedIndex(pinned.direction().ordinal());
                output.setText(currentWarning + MorphologyLookup.describe(current, null));
                output.setCaretPosition(0);
                status.setText("Pinned " + pinned.readings().size() + " inputs. Rebuild or select a new binary, then compare.");
                controls();
            });
            reset.addActionListener(e -> {
                pinned = null;
                pinnedWarning = "";
                updateReadings();
                if (current != null) output.setText(currentWarning + MorphologyLookup.describe(current, null));
                output.setCaretPosition(0);
                status.setText("Baseline cleared.");
                controls();
            });
            explain.addActionListener(e -> traceReading());
            controls();
            init();
            setResizable(true);
        }

        @Override protected Action @NotNull [] createActions() { return new Action[]{getCancelAction()}; }
        @Override public JComponent getPreferredFocusedComponent() { return inputs; }

        private static JPanel fields(Object... items) {
            var panel = new JPanel(new GridBagLayout());
            for (int i = 0; i < items.length; i += 2) {
                GridBagConstraints c = new GridBagConstraints();
                c.gridy = i / 2;
                c.anchor = GridBagConstraints.WEST;
                c.insets = JBUI.insets(3, 4);
                var label = new JLabel(items[i].toString());
                label.setLabelFor((Component) items[i+1]);
                panel.add(label, c);
                c.weightx = 1;
                c.fill = GridBagConstraints.HORIZONTAL;
                panel.add((Component) items[i+1], c);
            }
            return panel;
        }

        @Override protected JComponent createCenterPanel() {
            var root = new JPanel(new BorderLayout(0, 8));
            root.setPreferredSize(JBUI.size(850, 570));
            root.add(fields("Lexc source", lexc), BorderLayout.NORTH);
            var lookup = new JPanel(new BorderLayout(0, 6));
            lookup.add(fields("Analyzer", analyzer, "Generator", generator), BorderLayout.NORTH);
            var inputPanel = new JPanel(new BorderLayout(0, 4));
            inputPanel.add(new JLabel("Inputs, one per line"), BorderLayout.NORTH);
            inputPanel.add(new JBScrollPane(inputs));
            var results = new JPanel(new BorderLayout(0, 4));
            results.add(new JLabel("Results and changes"), BorderLayout.NORTH);
            results.add(new JBScrollPane(output));
            var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputPanel, results);
            split.setResizeWeight(0.3);
            split.setDividerLocation(JBUI.scale(225));
            lookup.add(split);
            var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
            for (var item : List.of(mode, run, pin, reset, examples)) actions.add(item);
            lookup.add(actions, BorderLayout.SOUTH);
            tabs.addTab("Lookup and comparison", lookup);

            var context = new JPanel(new BorderLayout(0, 6));
            readings.setPrototypeDisplayValue(new Reading("lemma<n><sg><nom>", "sample", true));
            context.add(fields("Reading", readings, "TWOL source (optional)", twol,
                    "Compiled TWOL rules (optional)", rules), BorderLayout.NORTH);
            for (var area : List.of(output, trace)) {
                area.setEditable(false);
                area.setLineWrap(true);
                area.setWrapStyleWord(true);
                area.setMargin(JBUI.insets(6));
            }
            trace.setText("Run a lookup, select a reading, then choose its lexc source. "
                    + "A TWOL source lists possible rule centres. A compiled rule file enables HFST verification.");
            context.add(new JBScrollPane(trace));
            var bottom = new JPanel(new FlowLayout(FlowLayout.LEADING));
            bottom.add(explain);
            context.add(bottom, BorderLayout.SOUTH);
            tabs.addTab("Source trace", context);
            tabs.addTab("Model entries", examplesPanel());
            tabs.addTab("Suggested tests", suggestionsPanel());
            tabs.addChangeListener(e -> {
                if (tabs.getSelectedIndex() != 3 || !lemma.getText().isBlank()) return;
                String selection = inputs.getSelectedText();
                if (selection == null && readings.getSelectedItem() instanceof Reading r) selection = r.analysis;
                if (selection == null) selection = inputs.getText().lines().findFirst().orElse("");
                lemma.setText(LexcExamples.lemma(selection));
            });
            root.add(tabs);
            root.add(status, BorderLayout.SOUTH);
            setCancelButtonText("Close");
            return root;
        }

        private void controls() {
            for (var f : List.of(analyzer, generator, lexc, twol, rules)) f.setEnabled(!running);
            run.setEnabled(!running);
            for (var c : List.of(examples, search, matches, model, word, group, draft, testSurface, testAnalysis))
                c.setEnabled(!running);
            for (var c : List.of(suggest, lemma, includeForms, suggestions)) c.setEnabled(!running);
            remember.setEnabled(!running && latest != null && !latest.sample.readings().isEmpty() && earlier == null);
            forget.setEnabled(!running && earlier != null);
            addReadings.setEnabled(!running && pinned == null && !suggestions.isSelectionEmpty());
            addForms.setEnabled(!running && pinned == null
                    && suggestions.getSelectedValuesList().stream().anyMatch(r -> !r.forms.isEmpty()));
            jump.setEnabled(!running && matches.getSelectedValue() != null);
            jumpClass.setEnabled(!running && matches.getSelectedValue() != null
                    && !"#".equals(matches.getSelectedValue().continuation()));
            trySurface.setEnabled(!running && pinned == null);
            tryAnalysis.setEnabled(!running && pinned == null);
            run.setText(pinned == null ? "Run" : "Compare");
            pin.setEnabled(!running && current != null);
            reset.setEnabled(!running && pinned != null);
            inputs.setEditable(!running && pinned == null);
            mode.setEnabled(!running && pinned == null);
            readings.setEnabled(!running);
            explain.setEnabled(!running && readings.getItemCount() > 0);
        }

        private void lookup() {
            Direction direction = Direction.values()[mode.getSelectedIndex()];
            String path = (direction == Direction.ANALYZE ? analyzer : generator).getText().strip();
            String list = inputs.getText();
            Snapshot baseline = pinned;
            String previous = pinnedWarning;
            String sourcePath = lexc.getText().strip();
            background("Looking up forms", () -> {
                var snapshot = MorphologyLookup.lookup(Path.of(path), direction, list, this::cancel);
                String warning = BuildStatus.lookup(Path.of(path), sourcePath);
                String prefix = previous.isEmpty() ? "" : "The pinned result carried a build warning.\n";
                return new LookupResult(snapshot, prefix + warning + MorphologyLookup.describe(snapshot, baseline), warning);
            }, result -> {
                current = result.snapshot;
                currentWarning = result.warning;
                boolean missing = current.readings().values().stream().anyMatch(java.util.Set::isEmpty);
                output.setText(result.text + (missing ? "\nNo result for a form? Select it in Inputs and choose Find a model entry." : ""));
                output.setCaretPosition(0);
                int count = updateReadings();
                status.setText((result.warning.isEmpty() ? "" : "Build warning. ") + current.readings().size() + " inputs, " + count + " current outputs. "
                        + (baseline == null ? "Pin results to compare a later build." : "Compared with the pinned results."));
            });
        }

        private int updateReadings() {
            var choices = new DefaultComboBoxModel<Reading>();
            boolean analyze = current.direction() == Direction.ANALYZE;
            current.readings().forEach((word, entries) -> {
                for (var entry : entries) choices.addElement(analyze
                        ? new Reading(entry, word, false) : new Reading(word, entry, false));
            });
            int count = choices.getSize();
            if (pinned != null && pinned != current) {
                pinned.readings().forEach((word, entries) -> {
                    for (var old : entries) if (!current.readings().get(word).contains(old))
                        choices.addElement(analyze ? new Reading(old, word, true) : new Reading(word, old, true));
                });
            }
            readings.setModel(choices);
            trace.setText(choices.getSize() == 0
                    ? "No reading to trace. Open Model entries to search the selected lexc source."
                    : "Choose the lexc source, then click Trace reading. Lost readings use the current sources.");
            return count;
        }
        private record LookupResult(Snapshot snapshot, String text, String warning) {}

        private void traceReading() {
            Reading item = (Reading) readings.getSelectedItem();
            if (item == null) return;
            String lex = lexc.getText().strip(), tw = twol.getText().strip(), compiled = rules.getText().strip();
            String binary = current.binary();
            background("Tracing the selected reading", () -> {
                if (lex.isEmpty()) throw new IOException("Choose the lexc source for this reading.");
                String stale = BuildStatus.lookup(Path.of(binary), lex);
                String staleRules = compiled.isEmpty() ? "" : BuildStatus.lookup(Path.of(compiled), tw);
                String note = staleRules.isEmpty() ? "" : "TWOL verification skipped.\n" + staleRules;
                return stale + note + SourceTrace.explain(item.analysis, item.form, source(lex), tw.isEmpty() ? "" : source(tw),
                        compiled.isEmpty() || !staleRules.isEmpty() ? null : Path.of(compiled),
                        BuildStatus.filters(lex, binary), this::cancel);
            }, text -> {
                trace.setText((item.lost ? "Lost since the pinned build. Checking the current sources.\n\n" : "") + text);
                trace.setCaretPosition(0);
                status.setText("Source paths are candidates. Verified correspondences come from HFST.");
            });
        }

        private static String source(String path) throws IOException {
            Path file = Path.of(path).toAbsolutePath().normalize();
            String live = ApplicationManager.getApplication().runReadAction((Computable<String>) () -> {
                var vf = LocalFileSystem.getInstance().findFileByNioFile(file);
                var doc = vf == null ? null : FileDocumentManager.getInstance().getCachedDocument(vf);
                return doc == null || FileDocumentManager.getInstance().isPartialPreviewOfALargeFile(doc)
                        ? null : doc.getText();
            });
            return live == null ? Files.readString(file).replace("\r\n", "\n") : live;
        }

        private void cancel() {
            ProgressManager.checkCanceled();
            if (isDisposed() || project.isDisposed()) throw new ProcessCanceledException();
        }

        private <T> void background(String title, Callable<T> operation, Consumer<T> display) {
            running = true;
            controls();
            status.setText(title + "…");
            new Task.Backgroundable(project, title, true) {
                T result;
                String failure;
                @Override public void run(@NotNull ProgressIndicator indicator) {
                    try { result = operation.call(); }
                    catch (ProcessCanceledException cancelled) { throw cancelled; }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        failure = "Operation interrupted.";
                    } catch (Exception e) { failure = e.getMessage() == null ? e.toString() : e.getMessage(); }
                }
                @Override public void onSuccess() {
                    if (isDisposed() || project.isDisposed()) return;
                    if (failure == null) display.accept(result);
                    else {
                        status.setText("Operation failed. Previous results are unchanged.");
                        com.intellij.openapi.ui.Messages.showErrorDialog(project, failure, "Morphingbird");
                    }
                }
                @Override public void onCancel() { if (!isDisposed()) status.setText("Cancelled."); }
                @Override public void onFinished() {
                    if (!isDisposed()) { running = false; controls(); }
                }
            }.queue();
        }
    }
}
