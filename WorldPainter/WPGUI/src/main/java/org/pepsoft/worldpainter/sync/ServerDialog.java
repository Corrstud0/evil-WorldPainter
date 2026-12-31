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
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

import static javax.swing.JOptionPane.*;
import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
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

        final int gap = Math.round(5 * getUIScale());
        panel.setBorder(BorderFactory.createEmptyBorder(gap * 2, gap * 2, gap * 2, gap * 2));
        final JPanel serverPanel = new JPanel();
        serverPanel.setLayout(new BoxLayout(serverPanel, BoxLayout.LINE_AXIS));
        labelStatus.setIconTextGap(gap);
        serverPanel.add(labelServer);
        labelServer.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, gap * 2));
        serverPanel.add(labelStatus);
        serverPanel.add(Box.createHorizontalStrut(gap * 4));
        serverPanel.add(Box.createHorizontalGlue());
        serverPanel.add(buttonChange);
        addOption(serverPanel, true);
        labelProblem.setForeground(StatusDot.PROBLEM);
        labelProblem.setVisible(false);
        addOption(labelProblem);
        addRow("Server address:", fieldAddress, true);
        addRow("Key:", fieldKey, true);
        addRow("", buttonConnect, true);
        addRow("World on server:", comboBoxWorld, false);
        addOption(checkBoxArea);
        if (note != null) {
            addOption(new JLabel("<html>" + note + "</html>"));
        }

        fieldAddress.setToolTipText("The address of your Minecraft server, followed by : and the port if it is not " + SyncClient.DEFAULT_PORT);
        fieldKey.setToolTipText("Type \"wpsync key\" on the server console to see the key");
        final DocumentListener listener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                serverChanged();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                serverChanged();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                // Do nothing
            }
        };
        fieldAddress.getDocument().addDocumentListener(listener);
        fieldKey.getDocument().addDocumentListener(listener);
        buttonChange.setToolTipText("Use another server, or another key");
        buttonChange.addActionListener(e -> {
            showServerSettings(true);
            fieldAddress.requestFocusInWindow();
        });
        buttonConnect.addActionListener(e -> {
            edited = false;
            hideSettings = true;
            status = null;
            check();
        });
        buttonAction = new JButton(action);
        buttonAction.addActionListener(e -> {
            // Don't change what is displayed while the user is answering questions about it
            busy = true;
            try {
                performAction();
            } finally {
                busy = false;
            }
        });
        final JButton buttonCancel = new JButton("Cancel");
        buttonCancel.addActionListener(e -> cancel());
        final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, gap, gap));
        buttons.add(buttonAction);
        buttons.add(buttonCancel);

        getContentPane().add(panel, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);
        checkBoxArea.setToolTipText("<html>To select an area, type <b>/wpsync wand</b> in the game,<br>and click two corners with the golden axe. It is shown here a few seconds later.</html>");
        checkBoxArea.addActionListener(e -> areaChoices.put(shownArea, checkBoxArea.isSelected()));
        comboBoxWorld.addActionListener(e -> setControlStates());
        timer.setRepeats(false);
        final boolean known = (! fieldAddress.getText().trim().isEmpty()) && (fieldKey.getPassword().length > 0);
        edited = ! known;
        showServerSettings(! known);
        showStatus();
        setControlStates();
        pack();
        setLocationRelativeTo(parent);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                if (known) {
                    check();
                }
            }
        });
    }

    @Override
    public void dispose() {
        closed = true;
        timer.stop();
        super.dispose();
    }

    private void performAction() {
        // Connecting updates what is displayed
        final String seenArea = shownArea;
        final Properties status = connect();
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
    }

    /**
     * Ask the server how it is doing in the background, and keep doing that while the dialog is open. That also shows an area
     * that is selected in the game in the meantime.
     */
    private void check() {
        timer.stop();
        if (closed || edited) {
            return;
        } else if (busy) {
            timer.restart();
            return;
        }
        showStatus();
        final int number = ++checkNumber;
        final String address = fieldAddress.getText().trim(), key = new String(fieldKey.getPassword()).trim();
        final Thread thread = new Thread(() -> {
            final ServerStatus newStatus = ServerStatus.check(address, key);
            SwingUtilities.invokeLater(() -> {
                if (closed || edited || (number != checkNumber)) {
                    return;
                } else if ((! busy) && (! isHiccup(newStatus))) {
                    statusReceived(newStatus);
                }
                if ((status == null) || (! status.isWrongServer())) {
                    timer.restart();
                }
            });
        }, "Server Status Checker");
        thread.setDaemon(true);
        thread.start();
    }

    /** Make sure that a server is really gone before saying so. */
    private boolean isHiccup(ServerStatus newStatus) {
        doubtful = (status != null) && status.isOnline() && newStatus.isTemporaryProblem() && (! doubtful);
        return doubtful;
    }

    private void statusReceived(ServerStatus newStatus) {
        final boolean first = status == null;
        status = newStatus;
        if (newStatus.isOnline()) {
            lastStatus = newStatus.getProperties();
            if (hideSettings) {
                hideSettings = false;
                saveSettings();
                showServerSettings(false);
            }
            updateWorlds();
            if (first) {
                getRootPane().setDefaultButton(buttonAction);
                comboBoxWorld.requestFocusInWindow();
            }
        } else {
            lastStatus = null;
            worldProblem = null;
            if (newStatus.isWrongServer()) {
                showServerSettings(true);
            }
            showStatus();
            setControlStates();
        }
    }

    /** The user is typing another address or key. */
    private void serverChanged() {
        edited = true;
        checkNumber++;
        timer.stop();
        status = null;
        lastStatus = null;
        worldProblem = null;
        getRootPane().setDefaultButton(buttonConnect);
        showStatus();
        setControlStates();
    }

    private void showServerSettings(boolean show) {
        serverSettings.forEach(component -> component.setVisible(show));
        buttonChange.setVisible(! show);
        labelServer.setVisible(! show);
        if (show && ((status == null) || (! status.isOnline()))) {
            getRootPane().setDefaultButton(buttonConnect);
        }
        pack();
    }

    private void showStatus() {
        labelServer.setText(fieldAddress.getText().trim());
        labelStatus.setIcon(new StatusDot(status));
        labelStatus.setText(edited ? "Not connected yet" : ((status == null) ? "Checking..." : status.getText()));
        final String problem = ((status != null) && (! status.isOnline())) ? status.getDescription() : worldProblem;
        final String text = (problem != null) ? ("<html>" + problem.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>") + "</html>") : null;
        if (! Objects.equals(text, labelProblem.getText())) {
            labelProblem.setText(text);
            labelProblem.setVisible(text != null);
            pack();
        }
    }

    /**
     * Update the list of worlds after something that {@link #getWorlds(Properties)} depends on has changed.
     */
    final void updateWorlds() {
        worldProblem = null;
        if (lastStatus != null) {
            try {
                setWorlds(getWorlds(lastStatus));
            } catch (SyncException e) {
                worldProblem = e.getMessage();
                setControlStates();
            }
        }
        showStatus();
    }

    /**
     * Get the worlds from which the user can choose.
     *
     * @throws SyncException If there are none, with the reason.
     */
    abstract List<String> getWorlds(Properties status) throws SyncException;

    /**
     * Get the world that should be selected at first, if the server has it. May be {@code null}.
     */
    abstract String getPreferredWorld();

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
        addOption(component, false);
    }

    private void addOption(JComponent component, boolean fill) {
        final GridBagConstraints constraints = createConstraints(0, panel.getComponentCount(), Math.round(5 * getUIScale()));
        constraints.gridwidth = 2;
        constraints.fill = fill ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
        panel.add(component, constraints);
    }

    /**
     * Set the worlds from which the user can choose, keeping the current choice if possible.
     */
    final void setWorlds(List<String> worlds) {
        if (! worlds.equals(shownWorlds)) {
            final Object selectedWorld = comboBoxWorld.getSelectedItem(), preferredWorld = worlds.contains(selectedWorld) ? selectedWorld : getPreferredWorld();
            shownWorlds = new ArrayList<>(worlds);
            comboBoxWorld.removeAllItems();
            worlds.forEach(comboBoxWorld::addItem);
            if (worlds.contains(preferredWorld)) {
                comboBoxWorld.setSelectedItem(preferredWorld);
            }
        }
        setControlStates();
    }

    /**
     * Get what the server told the last time, or {@code null} if it is not connected.
     */
    final Properties getLastStatus() {
        return lastStatus;
    }

    /**
     * @param serverSetting Whether it is only needed to connect to a server.
     */
    private void addRow(String text, JComponent component, boolean serverSetting) {
        final int gap = Math.round(5 * getUIScale()), row = panel.getComponentCount();
        final JLabel label = new JLabel(text);
        panel.add(label, createConstraints(0, row, gap));
        final GridBagConstraints constraints = createConstraints(1, row, gap);
        constraints.fill = (component instanceof JButton) ? GridBagConstraints.NONE : GridBagConstraints.HORIZONTAL;
        constraints.weightx = 1.0;
        panel.add(component, constraints);
        if (serverSetting) {
            serverSettings.add(label);
            serverSettings.add(component);
        }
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
        buttonAction.setEnabled((serverWorld != null) && (lastStatus != null) && (worldProblem == null));
        comboBoxWorld.setEnabled(lastStatus != null);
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
    private Properties connect() {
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
        final Object selectedWorld = comboBoxWorld.getSelectedItem();
        updateWorlds();
        if (worldProblem != null) {
            beepAndShowError(this, worldProblem, getTitle());
            return null;
        } else if (! shownWorlds.contains(selectedWorld)) {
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
            // Don't beep; on Linux with Wayland that can crash the display server when a window has just been closed
            JOptionPane.showMessageDialog(parent, result.error, title, JOptionPane.ERROR_MESSAGE);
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
    private final JLabel labelServer = new JLabel(), labelStatus = new JLabel(), labelProblem = new JLabel();
    private final JButton buttonChange = new JButton("Change server"), buttonConnect = new JButton("Connect"), buttonAction;
    /** What is only needed to connect to a server, and is otherwise hidden. */
    private final List<JComponent> serverSettings = new ArrayList<>();
    private final Timer timer = new Timer(CHECK_INTERVAL, e -> check());
    /** The status that is displayed, or {@code null} if it is not known yet. */
    private ServerStatus status;
    private Properties lastStatus;
    /** Why no world can be chosen although the server is online, or {@code null} if there is no problem. */
    private String worldProblem;
    private List<String> shownWorlds = Collections.emptyList();
    /** Whether the address or key has been changed since the last attempt to connect. */
    private boolean edited;
    private boolean hideSettings, busy, closed, doubtful;
    private int checkNumber;
    /** The world and area that are displayed, or {@code null} if there is no area. */
    private String shownArea;
    /** Per world and area whether the user wants to use only that area. */
    private final Map<String, Boolean> areaChoices = new HashMap<>();

    /** In milliseconds. */
    private static final int CHECK_INTERVAL = 5000;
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
