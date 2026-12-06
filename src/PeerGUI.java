
import ceremony.RingAssignment;
import data.ResourceType;
import data.WonderBoard;
import data.WonderStage;
import game.DraftManager;
import game.GameManager;
import game.PlayerState;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import lobby.PeerInfo;
import session.PeerSession;

public class PeerGUI extends JFrame {

    // Palette — Midnight Navy, Antique Gold & Warm Ivory
    private static final Color NAVY_DARK = new Color(18, 28, 46);
    private static final Color NAVY_MID = new Color(30, 45, 72);
    private static final Color GOLD_ACCENT = new Color(212, 175, 55);
    private static final Color GOLD_SOFT = new Color(250, 243, 224);
    private static final Color BG_CANVAS = new Color(241, 244, 249);
    private static final Color CARD_SURFACE = Color.WHITE;
    private static final Color BORDER_SUBTLE = new Color(214, 221, 232);
    private static final Color TEXT_PRIMARY = new Color(24, 34, 52);
    private static final Color TEXT_MUTED = new Color(96, 108, 128);

    private static final Color BTN_EMERALD = new Color(22, 130, 88);
    private static final Color BTN_GOLD = new Color(184, 134, 11);
    private static final Color BTN_SLATE = new Color(75, 85, 99);
    private static final Color BTN_ROYAL = new Color(37, 99, 235);
    private static final Color BTN_CRIMSON = new Color(185, 28, 28);

    private static final Color CONSOLE_BG = new Color(15, 23, 42);
    private static final Color CONSOLE_FG = new Color(216, 243, 220);

    private final Peer peer;
    private final String roomCode;

    private JCheckBox verboseCheckBox;
    private JLabel headerTitleLabel;
    private JLabel headerPhaseBadge;

    private DefaultTableModel rosterTableModel;
    private DefaultTableModel sessionTableModel;
    private JTable sessionTable;

    private JLabel draftStatusLabel;
    private JLabel ringSeatsLabel;
    private JLabel wonderHeaderLabel;
    private JLabel wonderStagesLabel;
    private JLabel localStatsLabel;

    private DefaultListModel<String> handListModel;
    private JList<String> handList;
    private DefaultTableModel tableauTableModel;

    private JComboBox<String> chatTargetCombo;
    private JTextArea chatArea;
    private JTextField chatInputField;

    private JTextArea consoleLogArea;
    private Timer refreshTimer;

    public PeerGUI(Peer peer, String roomCode) {
        this.peer = peer;
        this.roomCode = roomCode;

        redirectConsoleToGui();
        setupWindow();

        this.peer.setChatListener(this::appendChatLine);
    }

    private void setupWindow() {
        setTitle("7 Wonders Duel P2P — " + peer.getDisplayName() + " [" + roomCode + "]");
        setSize(1220, 760);
        setMinimumSize(new Dimension(1040, 660));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        getContentPane().setBackground(BG_CANVAS);
        setLayout(new BorderLayout(10, 10));

        // 1. Gradient Top Header Bar
        JPanel topPanel = new JPanel(new BorderLayout(12, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                GradientPaint gp = new GradientPaint(0, 0, NAVY_DARK, getWidth(), 0, NAVY_MID);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(GOLD_ACCENT);
                g2.fillRect(0, getHeight() - 3, getWidth(), 3);
                g2.dispose();
            }
        };
        topPanel.setBorder(new EmptyBorder(12, 16, 14, 16));

        JPanel titleCluster = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        titleCluster.setOpaque(false);

        JLabel emblemLabel = new JLabel("🏛 7 WONDERS DUEL");
        emblemLabel.setForeground(GOLD_ACCENT);
        emblemLabel.setFont(new Font("SansSerif", Font.BOLD, 16));

        headerTitleLabel = new JLabel("Peer: " + peer.getDisplayName()
                + "  •  Room: " + roomCode
                + "  •  UDP :" + peer.getGamePort());
        headerTitleLabel.setForeground(Color.WHITE);
        headerTitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 13));

        headerPhaseBadge = new JLabel(" LOBBY ");
        headerPhaseBadge.setOpaque(true);
        headerPhaseBadge.setBackground(GOLD_ACCENT);
        headerPhaseBadge.setForeground(NAVY_DARK);
        headerPhaseBadge.setFont(new Font("SansSerif", Font.BOLD, 12));
        headerPhaseBadge.setBorder(new EmptyBorder(3, 8, 3, 8));

        titleCluster.add(emblemLabel);
        titleCluster.add(headerTitleLabel);
        titleCluster.add(headerPhaseBadge);
        topPanel.add(titleCluster, BorderLayout.WEST);

        JPanel topControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        topControls.setOpaque(false);

        verboseCheckBox = new JCheckBox("Verbose Logs", peer.isVerbose());
        verboseCheckBox.setForeground(Color.WHITE);
        verboseCheckBox.setFont(new Font("SansSerif", Font.PLAIN, 12));
        verboseCheckBox.setOpaque(false);
        verboseCheckBox.addActionListener(e -> peer.setVerbose(verboseCheckBox.isSelected()));

        JButton startVoteBtn = createStyledButton("Start Game Vote", BTN_GOLD, Color.WHITE);
        startVoteBtn.addActionListener(e -> peer.broadcastLobbyStartVote());

        JButton quitBtn = createStyledButton("Quit", BTN_CRIMSON, Color.WHITE);
        quitBtn.addActionListener(e -> {
            if (refreshTimer != null) {
                refreshTimer.stop();
            }
            peer.stop();
            dispose();
            System.exit(0);
        });

        topControls.add(verboseCheckBox);
        topControls.add(startVoteBtn);
        topControls.add(quitBtn);
        topPanel.add(topControls, BorderLayout.EAST);

        add(topPanel, BorderLayout.NORTH);

        // 2. Left Sidebar: Lobby Roster + Mesh Sessions & Item 5 Controls
        JPanel leftPanel = new JPanel(new GridLayout(2, 1, 10, 10));
        leftPanel.setPreferredSize(new Dimension(410, 0));
        leftPanel.setOpaque(false);
        leftPanel.setBorder(new EmptyBorder(0, 10, 10, 0));

        // Top-left: Lobby Roster
        JPanel rosterPanel = createCardPanel("Lobby Discovery Roster");
        rosterTableModel = new DefaultTableModel(new String[]{"Player", "Lobby ID", "Endpoint"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        JTable rosterTable = new JTable(rosterTableModel);
        styleTable(rosterTable);
        rosterPanel.add(wrapScrollPane(rosterTable), BorderLayout.CENTER);

        // Bottom-left: Active Mesh Sessions & Item 5 Disconnection Consensus
        JPanel sessionPanel = createCardPanel("Mesh Ring & Disconnection Consensus");
        sessionTableModel = new DefaultTableModel(new String[]{"ID", "Player", "Seat", "Wonder", "Status"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        sessionTable = new JTable(sessionTableModel);
        styleTable(sessionTable);
        sessionTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sessionTable.getColumnModel().getColumn(0).setMaxWidth(42);
        sessionTable.getColumnModel().getColumn(2).setMaxWidth(48);
        sessionTable.getColumnModel().getColumn(4).setCellRenderer(new StatusBadgeRenderer());
        sessionPanel.add(wrapScrollPane(sessionTable), BorderLayout.CENTER);

        JPanel item5Buttons = new JPanel(new GridLayout(1, 2, 8, 0));
        item5Buttons.setOpaque(false);
        item5Buttons.setBorder(new EmptyBorder(6, 0, 0, 0));

        JButton pingCheckBtn = createStyledButton("Check Timeout (PING)", NAVY_MID, Color.WHITE);
        pingCheckBtn.addActionListener(e -> triggerTimeoutCheck());

        JButton sendErrorBtn = createStyledButton("Broadcast ERROR", BTN_SLATE, Color.WHITE);
        sendErrorBtn.addActionListener(e -> triggerProtocolError());

        item5Buttons.add(pingCheckBtn);
        item5Buttons.add(sendErrorBtn);
        sessionPanel.add(item5Buttons, BorderLayout.SOUTH);

        leftPanel.add(rosterPanel);
        leftPanel.add(sessionPanel);
        add(leftPanel, BorderLayout.WEST);

        // 3. Center Tabbed Workspace
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(new Font("SansSerif", Font.BOLD, 13));
        tabs.setBorder(new EmptyBorder(0, 0, 10, 10));
        tabs.addTab("  Draft & Game Board  ", buildGameTab());
        tabs.addTab("  Chat (DM & Group)  ", buildChatTab());
        tabs.addTab("  Protocol / Verbose Log  ", buildLogTab());

        add(tabs, BorderLayout.CENTER);
    }

    private JPanel buildGameTab() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBackground(BG_CANVAS);
        panel.setBorder(new EmptyBorder(10, 10, 10, 10));

        // Top Banner: Turn Progress + Wonder Board Showcase
        JPanel topCards = new JPanel(new GridLayout(1, 2, 10, 0));
        topCards.setOpaque(false);

        // Left Card: Turn & Ring Status
        JPanel turnCard = createCardPanel("Draft Turn & Ring Neighbors");
        JPanel turnBody = new JPanel();
        turnBody.setOpaque(false);
        turnBody.setLayout(new BoxLayout(turnBody, BoxLayout.Y_AXIS));

        draftStatusLabel = new JLabel("Age: -  •  Turn: -  •  Phase: IDLE");
        draftStatusLabel.setFont(new Font("SansSerif", Font.BOLD, 14));
        draftStatusLabel.setForeground(TEXT_PRIMARY);

        ringSeatsLabel = new JLabel("Waiting for Randomness Ceremony & Seat Assignment...");
        ringSeatsLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        ringSeatsLabel.setForeground(TEXT_MUTED);

        localStatsLabel = new JLabel("Coins: 3   |   Military VP: 0   |   Wonder Stages: 0");
        localStatsLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        localStatsLabel.setForeground(NAVY_MID);

        turnBody.add(draftStatusLabel);
        turnBody.add(Box.createVerticalStrut(4));
        turnBody.add(ringSeatsLabel);
        turnBody.add(Box.createVerticalStrut(6));
        turnBody.add(localStatsLabel);

        JButton startTurnBtn = createStyledButton("Start Age I Turn 1", BTN_ROYAL, Color.WHITE);
        startTurnBtn.addActionListener(e -> peer.guiStartDraftTurn());

        turnCard.add(turnBody, BorderLayout.CENTER);
        turnCard.add(startTurnBtn, BorderLayout.EAST);

        // Right Card: Wonder Board Showcase
        JPanel wonderCard = createCardPanel("Your Assigned Wonder Board");
        wonderCard.setBackground(GOLD_SOFT);
        JPanel wonderBody = new JPanel();
        wonderBody.setOpaque(false);
        wonderBody.setLayout(new BoxLayout(wonderBody, BoxLayout.Y_AXIS));

        wonderHeaderLabel = new JLabel("Not assigned yet (Complete Lobby Start Vote)");
        wonderHeaderLabel.setFont(new Font("SansSerif", Font.BOLD, 13));
        wonderHeaderLabel.setForeground(NAVY_DARK);

        wonderStagesLabel = new JLabel("Stages will appear once the Randomness Ceremony finishes.");
        wonderStagesLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        wonderStagesLabel.setForeground(TEXT_MUTED);

        wonderBody.add(wonderHeaderLabel);
        wonderBody.add(Box.createVerticalStrut(5));
        wonderBody.add(wonderStagesLabel);
        wonderCard.add(wonderBody, BorderLayout.CENTER);

        topCards.add(turnCard);
        topCards.add(wonderCard);
        panel.add(topCards, BorderLayout.NORTH);

        // Center Split: Private Hand + Public Tableaux
        JPanel centerSplit = new JPanel(new GridLayout(2, 1, 10, 10));
        centerSplit.setOpaque(false);

        // Private Hand Panel
        JPanel handPanel = createCardPanel("Your Private Hand — Select a Card & Commit Your Action");
        handListModel = new DefaultListModel<>();
        handList = new JList<>(handListModel);
        handList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        handList.setFixedCellHeight(30);
        handList.setCellRenderer(new CardHandRenderer());
        handPanel.add(wrapScrollPane(handList), BorderLayout.CENTER);

        JPanel actionBar = new JPanel(new BorderLayout());
        actionBar.setOpaque(false);
        actionBar.setBorder(new EmptyBorder(6, 0, 0, 0));

        JLabel hintLabel = new JLabel("Tip: Card colors are shown on the left edge. Commits are sealed with SHA-256.");
        hintLabel.setFont(new Font("SansSerif", Font.ITALIC, 11));
        hintLabel.setForeground(TEXT_MUTED);
        actionBar.add(hintLabel, BorderLayout.WEST);

        JPanel actionButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionButtons.setOpaque(false);

        JButton buildBtn = createStyledButton("BUILD Card", BTN_EMERALD, Color.WHITE);
        buildBtn.addActionListener(e -> submitDraftChoice("BUILD"));

        JButton wonderBtn = createStyledButton("Build WONDER STAGE", BTN_GOLD, Color.WHITE);
        wonderBtn.addActionListener(e -> submitDraftChoice("WONDER_STAGE"));

        JButton discardBtn = createStyledButton("DISCARD (+3 Coins)", BTN_SLATE, Color.WHITE);
        discardBtn.addActionListener(e -> submitDraftChoice("DISCARD"));

        actionButtons.add(buildBtn);
        actionButtons.add(wonderBtn);
        actionButtons.add(discardBtn);
        actionBar.add(actionButtons, BorderLayout.EAST);
        handPanel.add(actionBar, BorderLayout.SOUTH);

        // Public Tableaux & Live Scoreboard Panel
        JPanel tableauPanel = createCardPanel("Public Player Tableaux & Live Scoreboard");
        tableauTableModel = new DefaultTableModel(
                new String[]{"Player", "Coins", "Military VP", "Stages", "Est. Total VP", "Built Structures"}, 0
        ) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        JTable tableauTable = new JTable(tableauTableModel);
        styleTable(tableauTable);
        tableauTable.getColumnModel().getColumn(0).setPreferredWidth(130);
        tableauTable.getColumnModel().getColumn(1).setMaxWidth(65);
        tableauTable.getColumnModel().getColumn(2).setMaxWidth(85);
        tableauTable.getColumnModel().getColumn(3).setMaxWidth(65);
        tableauTable.getColumnModel().getColumn(4).setMaxWidth(95);
        tableauPanel.add(wrapScrollPane(tableauTable), BorderLayout.CENTER);

        centerSplit.add(handPanel);
        centerSplit.add(tableauPanel);
        panel.add(centerSplit, BorderLayout.CENTER);

        return panel;
    }

    private JPanel buildChatTab() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBackground(BG_CANVAS);
        panel.setBorder(new EmptyBorder(10, 10, 10, 10));

        JPanel chatCard = createCardPanel("Encrypted-Session Peer Chat (Direct & Group Broadcast)");
        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setFont(new Font("SansSerif", Font.PLAIN, 13));
        chatArea.setBackground(new Color(250, 251, 253));
        chatArea.setBorder(new EmptyBorder(8, 8, 8, 8));
        chatCard.add(wrapScrollPane(chatArea), BorderLayout.CENTER);

        JPanel inputBar = new JPanel(new BorderLayout(8, 0));
        inputBar.setOpaque(false);
        inputBar.setBorder(new EmptyBorder(8, 0, 0, 0));

        chatTargetCombo = new JComboBox<>(new String[]{"All Peers (Group Chat)"});
        chatTargetCombo.setFont(new Font("SansSerif", Font.PLAIN, 12));

        chatInputField = new JTextField();
        chatInputField.setFont(new Font("SansSerif", Font.PLAIN, 13));

        JButton sendBtn = createStyledButton("Send Message", BTN_ROYAL, Color.WHITE);
        sendBtn.addActionListener(e -> sendChat());
        chatInputField.addActionListener(e -> sendChat());

        inputBar.add(chatTargetCombo, BorderLayout.WEST);
        inputBar.add(chatInputField, BorderLayout.CENTER);
        inputBar.add(sendBtn, BorderLayout.EAST);

        chatCard.add(inputBar, BorderLayout.SOUTH);
        panel.add(chatCard, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildLogTab() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBackground(BG_CANVAS);
        panel.setBorder(new EmptyBorder(10, 10, 10, 10));

        JPanel logCard = createCardPanel("Live UDP Packet & Protocol Trace (0x01 – 0x19)");
        consoleLogArea = new JTextArea();
        consoleLogArea.setEditable(false);
        consoleLogArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        consoleLogArea.setBackground(CONSOLE_BG);
        consoleLogArea.setForeground(CONSOLE_FG);
        consoleLogArea.setCaretColor(Color.WHITE);
        consoleLogArea.setBorder(new EmptyBorder(8, 10, 8, 10));
        logCard.add(wrapScrollPane(consoleLogArea), BorderLayout.CENTER);

        JPanel bottomBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));
        bottomBar.setOpaque(false);
        JButton clearBtn = createStyledButton("Clear Console", BTN_SLATE, Color.WHITE);
        clearBtn.addActionListener(e -> consoleLogArea.setText(""));
        bottomBar.add(clearBtn);
        logCard.add(bottomBar, BorderLayout.SOUTH);

        panel.add(logCard, BorderLayout.CENTER);
        return panel;
    }

    public void start() throws Exception {
        peer.start();
        refreshTimer = new Timer(650, e -> refreshUiState());
        refreshTimer.start();
    }

    private void submitDraftChoice(String action) {
        int idx = handList.getSelectedIndex();
        if (idx < 0) {
            JOptionPane.showMessageDialog(this,
                    "Please select a card from your private hand first.",
                    "No Card Selected", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        peer.guiChooseAndCommit(idx + 1, action);
        refreshUiState();
    }

    private void triggerTimeoutCheck() {
        Integer targetId = getSelectedSessionPeerId();
        if (targetId == null) {
            JOptionPane.showMessageDialog(this,
                    "Select a peer row in the Mesh Ring table first.",
                    "Select Target Peer", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        peer.reportPeerTimeout(targetId, "GUI manual timeout check");
    }

    private void triggerProtocolError() {
        Integer targetId = getSelectedSessionPeerId();
        if (targetId == null) {
            JOptionPane.showMessageDialog(this,
                    "Select a peer row in the Mesh Ring table first.",
                    "Select Target Peer", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String detail = JOptionPane.showInputDialog(this,
                "Enter error detail for Peer " + targetId + ":",
                "Protocol violation");
        if (detail != null && !detail.isBlank()) {
            peer.sendProtocolError(targetId, "OUT_OF_PHASE", detail.trim());
        }
    }

    private void sendChat() {
        String text = chatInputField.getText().trim();
        if (text.isEmpty()) {
            return;
        }

        String target = (String) chatTargetCombo.getSelectedItem();
        if (target == null || target.startsWith("All Peers")) {
            peer.sendGroupMessage(text);
            appendChatLine("[You → Group] " + text);
        } else {
            String peerIdStr = target.split(" ")[1];
            peer.sendDirectMessage(peerIdStr, text);
            appendChatLine("[You → Peer " + peerIdStr + "] " + text);
        }
        chatInputField.setText("");
    }

    private Integer getSelectedSessionPeerId() {
        int row = sessionTable.getSelectedRow();
        if (row < 0) {
            return null;
        }
        return (Integer) sessionTableModel.getValueAt(row, 0);
    }

    private void refreshUiState() {
        int localId = peer.getLocalManifestPeerId();
        RingAssignment ring = peer.getRingAssignment();
        DraftManager draft = peer.getDraftManager();

        // Top Header & Phase Badge
        String phaseText = (localId < 0)
                ? "LOBBY"
                : ("AGE " + peer.getCurrentAge() + " • " + draft.getPhase());
        headerTitleLabel.setText("Peer: " + peer.getDisplayName()
                + (localId > 0 ? " (ID #" + localId + ")" : "")
                + "  •  Room: " + roomCode
                + "  •  UDP :" + peer.getGamePort());
        headerPhaseBadge.setText(" " + phaseText + " ");

        // Lobby Roster
        rosterTableModel.setRowCount(0);
        for (PeerInfo info : peer.getLobbyManager().getAllPeers()) {
            String shortId = info.getLobbyPeerId().substring(0, Math.min(8, info.getLobbyPeerId().length()));
            rosterTableModel.addRow(new Object[]{
                info.getDisplayName(),
                shortId + "...",
                info.getAddress().getHostAddress() + ":" + info.getPort()
            });
        }

        // Mesh Sessions
        Integer selectedId = getSelectedSessionPeerId();
        String selectedChat = (String) chatTargetCombo.getSelectedItem();

        sessionTableModel.setRowCount(0);
        DefaultComboBoxModel<String> chatModel = new DefaultComboBoxModel<>();
        chatModel.addElement("All Peers (Group Chat)");

        int rowToSelect = -1;
        int rowIdx = 0;
        for (PeerSession s : peer.getSessionManager().getAllSessions()) {
            String wonder = (s.getWonderBoard() != null)
                    ? s.getWonderBoard() + " (" + s.getWonderSide() + ")"
                    : "Pending...";
            String status = s.isDisconnected()
                    ? "DISCONNECTED"
                    : (s.isHandshakeComplete() ? "CONNECTED" : "HANDSHAKE");

            sessionTableModel.addRow(new Object[]{
                s.getManifestPeerId(),
                s.getDisplayName(),
                s.getSeat() >= 0 ? s.getSeat() : "-",
                wonder,
                status
            });

            if (!s.isDisconnected()) {
                chatModel.addElement("Peer " + s.getManifestPeerId() + " (" + s.getDisplayName() + ")");
            }
            if (selectedId != null && selectedId == s.getManifestPeerId()) {
                rowToSelect = rowIdx;
            }
            rowIdx++;
        }

        if (rowToSelect >= 0) {
            sessionTable.setRowSelectionInterval(rowToSelect, rowToSelect);
        }
        // Only replace the dropdown model when the available peers change.
// Replacing it every refresh causes the popup to close repeatedly.
        boolean chatTargetsChanged =
                chatTargetCombo.getItemCount() != chatModel.getSize();

        if (!chatTargetsChanged) {
            for (int i = 0; i < chatModel.getSize(); i++) {
                if (!chatTargetCombo.getItemAt(i).equals(chatModel.getElementAt(i))) {
                    chatTargetsChanged = true;
                    break;
                }
            }
        }

        if (chatTargetsChanged) {
            chatTargetCombo.setModel(chatModel);

            // Preserve the selected recipient if it is still available.
            boolean previousTargetExists = false;

            if (selectedChat != null) {
                for (int i = 0; i < chatModel.getSize(); i++) {
                    if (selectedChat.equals(chatModel.getElementAt(i))) {
                        previousTargetExists = true;
                        break;
                    }
                }
            }

            if (previousTargetExists) {
                chatTargetCombo.setSelectedItem(selectedChat);
            } else {
                chatTargetCombo.setSelectedIndex(0);
            }
        }

        // Turn & Ring Status
        draftStatusLabel.setText("Age " + peer.getCurrentAge()
                + "  •  Turn " + draft.getCurrentTurn()
                + "  •  State: " + draft.getPhase());

        if (ring != null) {
            ringSeatsLabel.setText("Seat #" + ring.getLocalSeat()
                    + "   |   Left Neighbor: Peer #" + ring.getLeftNeighborPeerId()
                    + "   |   Right Neighbor: Peer #" + ring.getRightNeighborPeerId());
        }

        // Wonder Showcase & Local Player Stats
        WonderBoard myWonder = peer.getLocalWonderBoard();
        PlayerState myState = (localId > 0) ? peer.getGameManager().getPlayerState(localId) : null;
        int completedStages = (myState != null) ? myState.getCompletedWonderStages() : 0;

        if (myWonder != null) {
            wonderHeaderLabel.setText("🏛 " + myWonder.getBoardName()
                    + " (Side " + myWonder.getSide() + ")  —  Produces: "
                    + myWonder.getStartingResource());

            StringBuilder stagesSummary = new StringBuilder("<html>");
            for (WonderStage st : myWonder.getStages()) {
                boolean done = st.getStageIndex() <= completedStages;
                stagesSummary.append(done ? "<font color='#168258'><b>[✔ Stage " : "<font color='#4B5563'>[Stage ")
                        .append(st.getStageIndex())
                        .append(": ")
                        .append(formatCost(st.getResourceCost()))
                        .append(" → ")
                        .append(st.getEffectText())
                        .append(done ? "]</b></font>  " : "]</font>  ");
            }
            stagesSummary.append("</html>");
            wonderStagesLabel.setText(stagesSummary.toString());
        }

        if (myState != null) {
            localStatsLabel.setText("Coins: " + myState.getCoins()
                    + "   |   Military VP: " + myState.getMilitaryScore()
                    + "   |   Wonder Stages: " + myState.getCompletedWonderStages());
        }

        // Hand list (preserve selection if contents unchanged)
        List<String> hand = peer.getCurrentHand();
        if (handListModel.size() != hand.size()) {
            handListModel.clear();
            for (int i = 0; i < hand.size(); i++) {
                handListModel.addElement((i + 1) + ". " + peer.describeCard(hand.get(i)));
            }
        } else {
            for (int i = 0; i < hand.size(); i++) {
                String expected = (i + 1) + ". " + peer.describeCard(hand.get(i));
                if (!expected.equals(handListModel.get(i))) {
                    handListModel.set(i, expected);
                }
            }
        }

        // Public Tableaux + Live VP Estimate
        tableauTableModel.setRowCount(0);
        for (Map.Entry<Integer, PlayerState> entry : peer.getGameManager().getAllPlayerStates().entrySet()) {
            PlayerState ps = entry.getValue();
            WonderBoard boardForPeer = peer.getWonderBoardForPeer(ps.getPeerId());
            GameManager.ScoreBreakdown sb = peer.getGameManager().computeScoreBreakdown(ps.getPeerId(), boardForPeer);

            tableauTableModel.addRow(new Object[]{
                "Peer #" + ps.getPeerId() + (ps.getPeerId() == localId ? " (You)" : ""),
                ps.getCoins(),
                ps.getMilitaryScore(),
                ps.getCompletedWonderStages(),
                sb.total() + " VP",
                ps.getBuiltCards().isEmpty() ? "None yet" : String.join(", ", ps.getBuiltCards())
            });
        }
    }

    private String formatCost(Map<ResourceType, Integer> cost) {
        if (cost == null || cost.isEmpty()) {
            return "Free";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<ResourceType, Integer> e : cost.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getValue()).append(" ").append(e.getKey());
        }
        return sb.toString();
    }

    // --- UI Styling Helpers ---
    private JPanel createCardPanel(String title) {
        JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setBackground(CARD_SURFACE);
        TitledBorder tb = BorderFactory.createTitledBorder(
                new LineBorder(BORDER_SUBTLE, 1, true),
                " " + title + " "
        );
        tb.setTitleFont(new Font("SansSerif", Font.BOLD, 12));
        tb.setTitleColor(NAVY_DARK);
        panel.setBorder(BorderFactory.createCompoundBorder(tb, new EmptyBorder(6, 8, 8, 8)));
        return panel;
    }

    private JScrollPane wrapScrollPane(Component comp) {
        JScrollPane sp = new JScrollPane(comp);
        sp.setBorder(new LineBorder(BORDER_SUBTLE, 1));
        return sp;
    }

    private void styleTable(JTable table) {
        table.setRowHeight(25);
        table.setFont(new Font("SansSerif", Font.PLAIN, 12));
        table.setGridColor(new Color(234, 238, 244));
        table.setSelectionBackground(new Color(219, 234, 254));
        table.setSelectionForeground(NAVY_DARK);
        JTableHeader header = table.getTableHeader();
        header.setFont(new Font("SansSerif", Font.BOLD, 12));
        header.setBackground(new Color(241, 245, 249));
        header.setForeground(NAVY_DARK);
    }

    private JButton createStyledButton(String text, Color bg, Color fg) {
        JButton btn = new JButton(text);
        btn.setFont(new Font("SansSerif", Font.BOLD, 12));
        btn.setBackground(bg);
        btn.setForeground(fg);
        btn.setFocusPainted(false);
        btn.setOpaque(true);
        btn.setBorderPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setBorder(new EmptyBorder(7, 14, 7, 14));

        Color hover = bg.darker();
        btn.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                btn.setBackground(hover);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                btn.setBackground(bg);
            }
        });
        return btn;
    }

    /**
     * Renders each card in the player's hand with a color-coded left stripe
     * matching its 7WD card color.
     */
    private static class CardHandRenderer extends DefaultListCellRenderer {

        @Override
        public Component getListCellRendererComponent(
                JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, value, index, isSelected, cellHasFocus);
            String text = String.valueOf(value);
            Color stripe = resolveCardColor(text);

            label.setFont(new Font("SansSerif", isSelected ? Font.BOLD : Font.PLAIN, 13));
            label.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 7, 1, 0, stripe),
                    new EmptyBorder(4, 10, 4, 8)
            ));
            if (!isSelected) {
                label.setBackground(index % 2 == 0 ? Color.WHITE : new Color(248, 250, 252));
                label.setForeground(TEXT_PRIMARY);
            } else {
                label.setBackground(new Color(219, 234, 254));
                label.setForeground(NAVY_DARK);
            }
            return label;
        }

        private Color resolveCardColor(String text) {
            String upper = text.toUpperCase();
            if (upper.contains("BROWN")) {
                return new Color(133, 77, 39);
            }
            if (upper.contains("GREY")) {
                return new Color(120, 130, 145);
            }
            if (upper.contains("BLUE")) {
                return new Color(37, 99, 235);
            }
            if (upper.contains("YELLOW")) {
                return new Color(217, 155, 16);
            }
            if (upper.contains("RED")) {
                return new Color(200, 35, 51);
            }
            if (upper.contains("GREEN")) {
                return new Color(22, 145, 85);
            }
            if (upper.contains("PURPLE")) {
                return new Color(126, 58, 210);
            }
            return GOLD_ACCENT;
        }
    }

    /**
     * Renders CONNECTED / HANDSHAKE / DISCONNECTED status badges in the Mesh
     * Ring table.
     */
    private static class StatusBadgeRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            JLabel label = (JLabel) super.getTableCellRendererComponent(
                    table, value, isSelected, hasFocus, row, column);
            String status = String.valueOf(value);
            label.setHorizontalAlignment(SwingConstants.CENTER);
            label.setFont(new Font("SansSerif", Font.BOLD, 11));

            if ("CONNECTED".equals(status)) {
                label.setForeground(new Color(22, 130, 88));
            } else if ("DISCONNECTED".equals(status)) {
                label.setForeground(new Color(185, 28, 28));
            } else {
                label.setForeground(new Color(180, 110, 10));
            }
            return label;
        }
    }

    private void appendChatLine(String line) {
        SwingUtilities.invokeLater(() -> {
            chatArea.append(line + "\n");
            chatArea.setCaretPosition(chatArea.getDocument().getLength());
        });
    }

    private void redirectConsoleToGui() {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        OutputStream guiStream = new OutputStream() {
            private final StringBuilder buffer = new StringBuilder();

            @Override
            public void write(int b) {
                originalOut.write(b);
                if (b == '\n') {
                    String line = buffer.toString();
                    buffer.setLength(0);
                    SwingUtilities.invokeLater(() -> {
                        if (consoleLogArea != null) {
                            consoleLogArea.append(line + "\n");
                            consoleLogArea.setCaretPosition(consoleLogArea.getDocument().getLength());
                        }
                    });
                } else if (b != '\r') {
                    buffer.append((char) b);
                }
            }

            @Override
            public void write(byte[] b, int off, int len) {
                String text = new String(b, off, len, StandardCharsets.UTF_8);
                for (int i = 0; i < text.length(); i++) {
                    write(text.charAt(i));
                }
            }
        };

        PrintStream combined = new PrintStream(guiStream, true, StandardCharsets.UTF_8);
        System.setOut(combined);
        System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                originalErr.write(b);
                combined.write(b);
            }
        }, true, StandardCharsets.UTF_8));
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }

        SwingUtilities.invokeLater(() -> {
            try {
                String name;
                String roomCode;
                int gamePort;
                int lobbyPort;
                boolean verbose = true;
                boolean bothSides = false;
                String resourcesDir = "resources";

                if (args.length >= 4) {
                    name = args[0];
                    roomCode = args[1];
                    gamePort = Integer.parseInt(args[2]);
                    lobbyPort = Integer.parseInt(args[3]);
                    for (int i = 4; i < args.length; i++) {
                        if ("--verbose".equalsIgnoreCase(args[i])) {
                            verbose = true; 
                        }else if ("--both-sides".equalsIgnoreCase(args[i])) {
                            bothSides = true; 
                        }else if ("--resources".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                            resourcesDir = args[++i];
                        }
                    }
                } else {
                    JTextField nameField = new JTextField("Alice");
                    JTextField roomField = new JTextField("cs-netwk-7wd");
                    JTextField gamePortField = new JTextField("6001");
                    JTextField lobbyPortField = new JTextField("7777");
                    JTextField resField = new JTextField("resources");
                    JCheckBox verboseBox = new JCheckBox("Enable Verbose Protocol Logs", true);
                    JCheckBox bothSidesBox = new JCheckBox("Include Both Wonder Sides (A & B)", false);

                    JPanel wrapper = new JPanel(new BorderLayout(0, 10));
                    JLabel banner = new JLabel("  🏛 7 Wonders Duel P2P — Node Launcher");
                    banner.setOpaque(true);
                    banner.setBackground(NAVY_DARK);
                    banner.setForeground(GOLD_ACCENT);
                    banner.setFont(new Font("SansSerif", Font.BOLD, 14));
                    banner.setPreferredSize(new Dimension(380, 36));
                    wrapper.add(banner, BorderLayout.NORTH);

                    JPanel form = new JPanel(new GridLayout(7, 2, 8, 8));
                    form.add(new JLabel("Display Name:"));
                    form.add(nameField);
                    form.add(new JLabel("Room Code:"));
                    form.add(roomField);
                    form.add(new JLabel("Game UDP Port:"));
                    form.add(gamePortField);
                    form.add(new JLabel("Lobby UDP Port:"));
                    form.add(lobbyPortField);
                    form.add(new JLabel("Resources Folder:"));
                    form.add(resField);
                    form.add(new JLabel("Diagnostics:"));
                    form.add(verboseBox);
                    form.add(new JLabel("Wonder Pool:"));
                    form.add(bothSidesBox);
                    wrapper.add(form, BorderLayout.CENTER);

                    int choice = JOptionPane.showConfirmDialog(
                            null, wrapper, "7WD P2P Node Configuration",
                            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE
                    );
                    if (choice != JOptionPane.OK_OPTION) {
                        System.exit(0);
                        return;
                    }
                    name = nameField.getText().trim();
                    roomCode = roomField.getText().trim();
                    gamePort = Integer.parseInt(gamePortField.getText().trim());
                    lobbyPort = Integer.parseInt(lobbyPortField.getText().trim());
                    resourcesDir = resField.getText().trim();
                    verbose = verboseBox.isSelected();
                    bothSides = bothSidesBox.isSelected();
                }

                Peer peer = new Peer(name, roomCode, gamePort, lobbyPort, verbose, bothSides, resourcesDir);
                PeerGUI gui = new PeerGUI(peer, roomCode);
                gui.start();
                gui.setVisible(true);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null,
                        "Startup error: " + e.getMessage(),
                        "7WD Startup Failed", JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
