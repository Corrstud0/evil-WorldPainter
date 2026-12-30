package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.swing.ProgressDialog;
import org.pepsoft.util.swing.ProgressTask;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.WorldPainterDialog;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

import static javax.swing.JOptionPane.*;
import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.util.swing.MessageUtils.showInfo;
import static org.pepsoft.util.swing.ProgressDialog.NOT_CANCELABLE;

/**
 * A dialog which connects to a Minecraft server and does something with one of its worlds.
 */
abstract class ServerDialog extends WorldPainterDialog {
    /**
     * @param action The name of the button that performs the action.
     * @param note   An explanation of the consequences, in HTML, or {@code null} if there is none.
     */
    ServerDialog(Window parent, String title, String action, String note) {
        super(parent);
        setTitle(title);

        final Configuration config = Configuration.getInstance();
        fieldAddress.setText(config.getSyncServerAddress());
        fieldKey.setText(config.getSyncServerKey());
        if (config.getSyncServerWorld() != null) {
            comboBoxWorld.addItem(config.getSyncServerWorld());
        }

        final int gap = Math.round(5 * getUIScale());
        panel.setBorder(BorderFactory.createEmptyBorder(gap * 2, gap * 2, gap * 2, gap * 2));
        addRow(panel, 0, "Server address:", fieldAddress);
        addRow(panel, 1, "Key:", fieldKey);
        addRow(panel, 2, "World on server:", comboBoxWorld);
        addOption(checkBoxArea);
        if (note != null) {
            addOption(new JLabel("<html>" + note + "</html>"));
        }

        fieldAddress.setToolTipText("The address of your Minecraft server, followed by : and the port if it is not " + SyncClient.DEFAULT_PORT);
        fieldKey.setToolTipText("Type \"wpsync key\" on the server console to see the key");
        final JButton buttonConnect = new JButton("Connect");
        buttonConnect.setToolTipText("Test the connection and show the worlds");
        buttonConnect.addActionListener(e -> connect(true));
        buttonAction = new JButton(action);
        buttonAction.addActionListener(e -> {
            // Connecting updates what is displayed
            final String seenArea = shownArea;
            final Properties status = connect(false);
            if (status != null) {
                try {
                    final String serverWorld = (String) comboBoxWorld.getSelectedItem();
                    final MapArea area = SyncClient.getArea(status, serverWorld);
                    if ((area != null) && (! getAreaKey(serverWorld, area).equals(seenArea))) {
                        // The user can't have seen it yet
                        final int answer = showOptionDialog(this, "An area is selected in " + serverWorld + " on the server:\n" + area.getDescription() + "\n\nDo you want to use only that area?", getTitle(), YES_NO_CANCEL_OPTION, QUESTION_MESSAGE, null, new Object[] {"Only the area", "The whole map", "Cancel"}, "Only the area");
                        if ((answer != 0) && (answer != 1)) {
                            return;
                        }
                        checkBoxArea.setSelected(answer == 0);
                        areaChoices.put(shownArea, answer == 0);
                    }
                    perform(createClient(), serverWorld, ((area != null) && checkBoxArea.isSelected()) ? area : null, status);
                } catch (SyncException exception) {
                    beepAndShowError(this, exception.getMessage(), getTitle());
                }
            }
        });
        final JButton buttonCancel = new JButton("Cancel");
        buttonCancel.addActionListener(e -> cancel());
        final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, gap, gap));
        buttons.add(buttonConnect);
        buttons.add(buttonAction);
        buttons.add(buttonCancel);

        getContentPane().add(panel, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);
        getRootPane().setDefaultButton((comboBoxWorld.getItemCount() > 0) ? buttonAction : buttonConnect);
        checkBoxArea.setToolTipText("<html>Press Connect to see the area. To select one, type <b>/wpsync wand</b> in the game,<br>and click two corners with the golden axe.</html>");
        checkBoxArea.addActionListener(e -> areaChoices.put(shownArea, checkBoxArea.isSelected()));
        comboBoxWorld.addActionListener(e -> setControlStates());
        setControlStates();
        pack();
        setLocationRelativeTo(parent);
    }

    /**
     * Get the worlds from which the user can choose.
     *
     * @throws SyncException If there are none, with the reason.
     */
    abstract List<String> getWorlds(Properties status) throws SyncException;

    /**
     * Do whatever the dialog is for. Invoked on the event dispatch thread.
     *
     * @param area The part of the world to which the user wants to limit it, or {@code null} for all of it.
     */
    abstract void perform(SyncClient client, String serverWorld, MapArea area, Properties status) throws SyncException;

    /**
     * Add something over the whole width below what is already there.
     */
    final void addOption(JComponent component) {
        final GridBagConstraints constraints = createConstraints(0, panel.getComponentCount(), Math.round(5 * getUIScale()));
        constraints.gridwidth = 2;
        panel.add(component, constraints);
    }

    /**
     * Set the worlds from which the user can choose, keeping the current choice if possible.
     */
    final void setWorlds(List<String> worlds) {
        final Object selectedWorld = comboBoxWorld.getSelectedItem();
        comboBoxWorld.removeAllItems();
        worlds.forEach(comboBoxWorld::addItem);
        if (worlds.contains(selectedWorld)) {
            comboBoxWorld.setSelectedItem(selectedWorld);
        }
        setControlStates();
    }

    /**
     * Get the status of the server as of the last time that the user connected, or {@code null} if that did not happen.
     */
    final Properties getLastStatus() {
        return lastStatus;
    }

    private static void addRow(JPanel panel, int row, String label, JComponent component) {
        final int gap = Math.round(5 * getUIScale());
        panel.add(new JLabel(label), createConstraints(0, row, gap));
        final GridBagConstraints constraints = createConstraints(1, row, gap);
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.weightx = 1.0;
        panel.add(component, constraints);
    }

    private static GridBagConstraints createConstraints(int column, int row, int gap) {
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = column;
        constraints.gridy = row;
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.insets = new Insets(gap, gap, gap, gap);
        return constraints;
    }

    private void setControlStates() {
        final String serverWorld = (String) comboBoxWorld.getSelectedItem();
        buttonAction.setEnabled(serverWorld != null);
        final MapArea area = ((lastStatus != null) && (serverWorld != null)) ? SyncClient.getArea(lastStatus, serverWorld) : null;
        final String newArea = (area != null) ? getAreaKey(serverWorld, area) : null;
        checkBoxArea.setEnabled(area != null);
        checkBoxArea.setText((area != null)
                ? ("<html>Only the area selected on the server:<br>" + area.getDescription() + "</html>")
                : "Only the area selected on the server");
        if (! Objects.equals(newArea, shownArea)) {
            // If someone went to the trouble of selecting an area it is probably meant to be used, unless the user has
            // already decided otherwise. This is also invoked while the list of worlds is being replaced
            checkBoxArea.setSelected((area != null) && areaChoices.getOrDefault(newArea, true));
            shownArea = newArea;
            pack();
        }
    }

    private static String getAreaKey(String serverWorld, MapArea area) {
        return serverWorld + '|' + area;
    }

    /**
     * Get the status of the server, updating the list of worlds.
     *
     * @return The status, or {@code null} if it could not be obtained, in which case the user has been told why.
     */
    private Properties connect(boolean showSuccess) {
        final SyncClient client;
        try {
            client = createClient();
        } catch (SyncException e) {
            beepAndShowError(this, e.getMessage(), getTitle());
            return null;
        }
        final Result<Properties> result = execute("Connecting to the server", NOT_CANCELABLE, progressReceiver -> client.getStatus());
        if ((result == null) || (result.value == null)) {
            return null;
        }
        saveSettings();
        lastStatus = result.value;
        final List<String> worlds;
        try {
            worlds = getWorlds(result.value);
        } catch (SyncException e) {
            beepAndShowError(this, e.getMessage(), getTitle());
            return null;
        }
        final Object selectedWorld = comboBoxWorld.getSelectedItem();
        setWorlds(worlds);
        if (showSuccess) {
            getRootPane().setDefaultButton(buttonAction);
            showInfo(this, "Connected. The server runs Minecraft " + result.value.getProperty("minecraft") + ".", getTitle());
        } else if (! worlds.contains(selectedWorld)) {
            beepAndShowError(this, "The world " + selectedWorld + " is no longer available on the server.\nPlease select another world.", getTitle());
            return null;
        }
        return result.value;
    }

    /**
     * Perform a task in the background while showing its progress. If it fails the reason is shown.
     */
    final <T> Result<T> execute(String name, ProgressDialog.Option option, Task<T> task) {
        return execute(this, getTitle(), name, option, task);
    }

    /**
     * Perform a task in the background while showing its progress. If it fails the reason is shown.
     */
    static <T> Result<T> execute(Window parent, String title, String name, ProgressDialog.Option option, Task<T> task) {
        final ProgressTask<Result<T>> progressTask = new ProgressTask<Result<T>>() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public Result<T> execute(ProgressReceiver progressReceiver) throws OperationCancelled {
                try {
                    return new Result<>(task.execute(progressReceiver), null);
                } catch (SyncClient.Cancelled e) {
                    throw (OperationCancelled) e.getCause();
                } catch (SyncException e) {
                    logger.warn("{} failed: {}", name, e.getMessage());
                    return new Result<>(null, e.getMessage());
                } catch (IOException e) {
                    logger.error("I/O error while exchanging a world with a server", e);
                    return new Result<>(null, "Could not read or write the map (" + e.getMessage() + ").\nIs there enough free disk space?");
                }
            }
        };
        final Result<T> result = (option != null) ? ProgressDialog.executeTask(parent, progressTask, option) : ProgressDialog.executeTask(parent, progressTask);
        if ((result != null) && (result.error != null)) {
            beepAndShowError(parent, result.error, title);
        }
        return result;
    }

    private SyncClient createClient() throws SyncException {
        return new SyncClient(fieldAddress.getText(), new String(fieldKey.getPassword()));
    }

    void saveSettings() {
        final Configuration config = Configuration.getInstance();
        config.setSyncServerAddress(fieldAddress.getText().trim());
        config.setSyncServerKey(new String(fieldKey.getPassword()).trim());
        try {
            config.save();
        } catch (IOException e) {
            logger.error("I/O error while saving configuration", e);
        }
    }

    private final JPanel panel = new JPanel(new GridBagLayout());
    private final JTextField fieldAddress = new JTextField(28);
    private final JPasswordField fieldKey = new JPasswordField(28);
    private final JComboBox<String> comboBoxWorld = new JComboBox<>();
    private final JCheckBox checkBoxArea = new JCheckBox();
    private final JButton buttonAction;
    private Properties lastStatus;
    /** The world and area that are displayed, or {@code null} if there is no area. */
    private String shownArea;
    /** Per world and area whether the user wants to use only that area. */
    private final Map<String, Boolean> areaChoices = new HashMap<>();

    private static final Logger logger = LoggerFactory.getLogger(ServerDialog.class);
    private static final long serialVersionUID = 1L;

    static final class Result<T> {
        Result(T value, String error) {
            this.value = value;
            this.error = error;
        }

        final T value;
        final String error;
    }

    @FunctionalInterface
    interface Task<T> {
        T execute(ProgressReceiver progressReceiver) throws SyncException, IOException, OperationCancelled;
    }
}
