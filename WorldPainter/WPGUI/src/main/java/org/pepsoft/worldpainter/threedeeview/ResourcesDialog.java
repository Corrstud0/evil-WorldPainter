package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.worldpainter.WorldPainterDialog;
import org.pepsoft.worldpainter.sync.ServerResourcePack;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static java.util.stream.Collectors.toList;
import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.util.swing.MessageUtils.showInfo;

/**
 * Lets the user choose the mods and resource packs that are used in the 3D view.
 */
final class ResourcesDialog extends WorldPainterDialog {
    ResourcesDialog(Window parent, List<File> resources) {
        super(parent);
        setTitle("Mods and Resource Packs");
        resources.forEach(model::addElement);

        final JLabel explanation = new JLabel("<html>Show blocks from mods, and the textures of resource packs, in the 3D view.<br>"
                + "If something is in more than one of them, the highest one in the list is used.</html>");
        list.setCellRenderer(new Renderer<>(MinecraftInstances::getName, ResourcesDialog::getDescription));
        // Otherwise it can't be seen when it is empty
        list.setBackground(UIManager.getColor("TextField.background"));
        list.setVisibleRowCount(8);
        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        list.addListSelectionListener(event -> setControlStates());
        final JScrollPane scrollPane = new JScrollPane(list);
        scrollPane.setPreferredSize(new java.awt.Dimension(scale(420), scale(230)));

        final JPanel buttons = new JPanel(new GridLayout(0, 1, 0, scale(4)));
        addButton(buttons, "Add from Minecraft...", "Use the mods and active resource packs of one of your copies of Minecraft", this::addInstances);
        addButton(buttons, "Add from server", "Get the resource pack that your server sends to players. Click this again when the pack has changed", this::addServerPack);
        addButton(buttons, "Add files...", "Add mods (.jar) and resource packs (.zip)", () -> addFiles(false));
        addButton(buttons, "Add folder...", "Add an unpacked resource pack, or a folder with mods or resource packs", () -> addFiles(true));
        buttons.add(new JLabel());
        removeButton = addButton(buttons, "Remove", "Remove what is selected from the list. The files themselves stay", this::remove);
        upButton = addButton(buttons, "Move up", null, () -> move(-1));
        downButton = addButton(buttons, "Move down", null, () -> move(1));
        final JPanel buttonColumn = new JPanel(new BorderLayout());
        buttonColumn.add(buttons, BorderLayout.NORTH);

        final JButton okButton = new JButton("OK"), cancelButton = new JButton("Cancel");
        okButton.addActionListener(event -> ok());
        cancelButton.addActionListener(event -> cancel());
        final JPanel bottom = new JPanel(new FlowLayout(FlowLayout.TRAILING, scale(6), 0));
        bottom.add(okButton);
        bottom.add(cancelButton);

        final JPanel content = new JPanel(new BorderLayout(scale(8), scale(8)));
        content.setBorder(BorderFactory.createEmptyBorder(scale(10), scale(10), scale(10), scale(10)));
        content.add(explanation, BorderLayout.NORTH);
        content.add(scrollPane, BorderLayout.CENTER);
        content.add(buttonColumn, BorderLayout.EAST);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(okButton);
        setControlStates();
        pack();
        setLocationRelativeTo(parent);
    }

    List<File> getResources() {
        return Collections.list(model.elements());
    }

    /** Whether the contents of a file have been changed, so that everything has to be loaded again even if the list is the same. */
    boolean isContentsChanged() {
        return contentsChanged;
    }

    private void addServerPack() {
        if (! ServerResourcePack.isServerKnown()) {
            beepAndShowError(this, "WorldPainter doesn't know your server yet.\nConnect to it first with File > Pull from server.", "No Server");
            return;
        }
        final ServerResourcePack.Download download = ServerResourcePack.download(this);
        if (download == null) {
            return;
        }
        contentsChanged |= download.changed;
        if (! model.contains(download.file)) {
            add(Collections.singletonList(download.file));
        } else {
            list.setSelectedValue(download.file, true);
            showInfo(this, download.changed ? "The new version of the resource pack has been downloaded." : "You already have the latest version of the resource pack.", "Resource Pack of the Server");
        }
    }

    private void addInstances() {
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        final List<MinecraftInstances.Instance> instances;
        try {
            instances = MinecraftInstances.find();
        } finally {
            setCursor(null);
        }
        if (instances.isEmpty()) {
            beepAndShowError(this, "No copies of Minecraft with mods or active resource packs were found.\nUse \"Add folder...\" if you keep them somewhere else.", "Not Found");
            return;
        }
        final JList<MinecraftInstances.Instance> instanceList = new JList<>(instances.toArray(new MinecraftInstances.Instance[0]));
        instanceList.setCellRenderer(new Renderer<>(instance -> instance.name, instance -> instance.description));
        instanceList.setVisibleRowCount(10);
        final JScrollPane scrollPane = new JScrollPane(instanceList);
        scrollPane.setPreferredSize(new java.awt.Dimension(scale(400), scale(300)));
        if (JOptionPane.showConfirmDialog(this, new Object[] {"Use the mods and active resource packs of:", scrollPane}, "Add from Minecraft", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            add(instanceList.getSelectedValuesList().stream().map(instance -> instance.directory).collect(toList()));
        }
    }

    private void addFiles(boolean directories) {
        final JFileChooser fileChooser = new JFileChooser(lastDirectory);
        fileChooser.setDialogTitle(directories ? "Add Folder" : "Add Mods and Resource Packs");
        fileChooser.setMultiSelectionEnabled(! directories);
        fileChooser.setFileSelectionMode(directories ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
        if (! directories) {
            fileChooser.setFileFilter(new FileNameExtensionFilter("Mods and resource packs (*.jar, *.zip)", "jar", "zip"));
        }
        if (fileChooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastDirectory = fileChooser.getCurrentDirectory();
            final List<File> files = new ArrayList<>();
            Collections.addAll(files, directories ? new File[] {fileChooser.getSelectedFile()} : fileChooser.getSelectedFiles());
            for (File file: files) {
                if (ResourceFiles.expand(Collections.singletonList(file)).isEmpty()) {
                    beepAndShowError(this, "There are no mods or resource packs in " + file.getName() + ".", "Nothing Found");
                    return;
                }
            }
            add(files);
        }
    }

    /** Add something at the top. */
    private void add(List<File> files) {
        int index = 0;
        for (File file: files) {
            if (! model.contains(file)) {
                model.add(index++, file);
            }
        }
        if (index > 0) {
            list.setSelectionInterval(0, index - 1);
            list.ensureIndexIsVisible(0);
        }
    }

    private void remove() {
        final int first = list.getSelectedIndex();
        list.getSelectedValuesList().forEach(model::removeElement);
        if (! model.isEmpty()) {
            list.setSelectedIndex(Math.min(first, model.size() - 1));
        }
        setControlStates();
    }

    private void move(int distance) {
        final int index = list.getSelectedIndex();
        model.add(index + distance, model.remove(index));
        list.setSelectedIndex(index + distance);
        list.ensureIndexIsVisible(index + distance);
    }

    private void setControlStates() {
        final int[] selected = list.getSelectedIndices();
        removeButton.setEnabled(selected.length > 0);
        upButton.setEnabled((selected.length == 1) && (selected[0] > 0));
        downButton.setEnabled((selected.length == 1) && (selected[0] < model.size() - 1));
    }

    private static String getDescription(File file) {
        if (! file.exists()) {
            return "Not found: " + file.getPath();
        } else if (ResourceFiles.isGameDirectory(file)) {
            return MinecraftInstances.getDescription(file) + " in " + file.getPath();
        } else {
            return file.getPath();
        }
    }

    private static JButton addButton(JPanel panel, String name, String toolTip, Runnable action) {
        final JButton button = new JButton(name);
        button.setToolTipText(toolTip);
        button.addActionListener(event -> action.run());
        panel.add(button);
        return button;
    }

    private static int scale(int size) {
        return Math.round(size * getUIScale());
    }

    private final DefaultListModel<File> model = new DefaultListModel<>();
    private final JList<File> list = new JList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
            // The rest of long paths is in the tool tip
            return true;
        }
    };
    private boolean contentsChanged;
    private final JButton removeButton, upButton, downButton;

    private static File lastDirectory;
    private static final long serialVersionUID = 1L;

    /** Shows a name, with an explanation below it. */
    private static final class Renderer<T> extends JPanel implements ListCellRenderer<T> {
        Renderer(Function<T, String> name, Function<T, String> description) {
            super(new BorderLayout());
            this.name = name;
            this.description = description;
            setBorder(BorderFactory.createEmptyBorder(scale(3), scale(5), scale(3), scale(5)));
            nameLabel.putClientProperty("html.disable", true);
            descriptionLabel.putClientProperty("html.disable", true);
            descriptionLabel.setFont(descriptionLabel.getFont().deriveFont(descriptionLabel.getFont().getSize2D() * 0.85f));
            add(nameLabel, BorderLayout.NORTH);
            add(descriptionLabel, BorderLayout.SOUTH);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends T> list, T value, int index, boolean selected, boolean focused) {
            setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            nameLabel.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            final Color grey = UIManager.getColor("TitledBorder.titleColor");
            descriptionLabel.setForeground((selected || (grey == null)) ? nameLabel.getForeground() : grey);
            nameLabel.setText(name.apply(value));
            // Reading this every time the list is painted would be slow
            final String text = descriptions.computeIfAbsent(value, description);
            descriptionLabel.setText(text);
            setToolTipText(text);
            return this;
        }

        private final Function<T, String> name, description;
        private final java.util.Map<T, String> descriptions = new java.util.HashMap<>();
        private final JLabel nameLabel = new JLabel(), descriptionLabel = new JLabel();
        private static final long serialVersionUID = 1L;
    }
}
