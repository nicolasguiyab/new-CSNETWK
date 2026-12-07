
import ceremony.RingAssignment;
import data.ResourceType;
import data.WonderBoard;
import data.WonderStage;
import game.DraftManager;
import game.GameManager;
import game.PlayerState;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.EnumMap;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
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
import javax.swing.plaf.basic.BasicTableHeaderUI;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import lobby.PeerInfo;
import scoring.ScoringManager;
import session.PeerSession;
import data.Card;
import data.ResourceProduction;

public class PeerGUI extends JFrame {

    // Rustic Tavern & Ancient Wonders Palette
    private static final Color WOOD_DARKEST = new Color(26, 16, 10);
    private static final Color WOOD_DARK = new Color(46, 28, 16);
    private static final Color WOOD_MEDIUM = new Color(76, 47, 26);
    private static final Color WOOD_LIGHT = new Color(112, 72, 40);

    private static final Color TABLE_SURFACE_LIGHT = new Color(118, 92, 62);
    private static final Color TABLE_SURFACE_DARK = new Color(72, 54, 34);

    private static final Color PARCHMENT_LIGHT = new Color(250, 243, 228);
    private static final Color PARCHMENT_MID = new Color(241, 230, 206);
    private static final Color PARCHMENT_DARK = new Color(228, 213, 184);

    private static final Color GOLD_BRIGHT = new Color(235, 193, 82);
    private static final Color GOLD_ANTIQUE = new Color(184, 134, 42);
    private static final Color BRONZE_TRIM = new Color(132, 92, 44);

    private static final Color INK_PRIMARY = new Color(36, 23, 12);
    private static final Color INK_MUTED = new Color(98, 76, 52);

    private static final Color BTN_EMERALD = new Color(32, 118, 66);
    private static final Color BTN_GOLD = new Color(176, 114, 20);
    private static final Color BTN_CRIMSON = new Color(158, 42, 36);
    private static final Color BTN_IRON = new Color(82, 70, 58);
    private static final Color BTN_ROYAL = new Color(38, 86, 142);

    private static final Color CONSOLE_BG = new Color(22, 16, 12);
    private static final Color CONSOLE_FG = new Color(228, 214, 182);

    private final Peer peer;
    private final String roomCode;

    private JCheckBox verboseCheckBox;
    private JLabel headerPlayerLabel;
    private JLabel headerPhaseBadge;
    private JLabel headerCoinsPill;
    private JLabel headerMilitaryPill;
    private JLabel headerStagesPill;
    private JButton victoryScreenBtn;

    private TabletopArenaPanel tabletopPanel;

    private DefaultTableModel rosterTableModel;
    private DefaultTableModel sessionTableModel;
    private JTable sessionTable;

    private JLabel draftStatusLabel;
    private JLabel ringSeatsLabel;
    private JLabel wonderHeaderLabel;
    private JLabel wonderStagesLabel;
    private JLabel handHintLabel;

    private DefaultListModel<String> handListModel;
    private JList<String> handList;
    private DefaultTableModel tableauTableModel;

    private JComboBox<String> chatTargetCombo;
    private JTextArea chatArea;
    private JTextField chatInputField;

    private JTextArea consoleLogArea;
    private Timer refreshTimer;
    private boolean winnerDialogShown = false;

    // Player Resources window
    private JDialog resourcesDialog;
    private DefaultTableModel resourcesTableModel;
    private JTable resourcesTable;

    public PeerGUI(Peer peer, String roomCode) {
        this.peer = peer;
        this.roomCode = roomCode;

        redirectConsoleToGui();
        setupWindow();

        this.peer.setChatListener(this::appendChatLine);
    }

    private void setupWindow() {
        setTitle("7 Wonders Duel P2P - " + peer.getDisplayName() + " [" + roomCode + "]");
        setSize(1280, 815);
        setMinimumSize(new Dimension(1080, 700));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        getContentPane().setBackground(WOOD_DARKEST);
        setLayout(new BorderLayout(0, 0));

        // 1. Top Rustic Ornamental Header Bar
        add(buildTopHeaderBar(), BorderLayout.NORTH);

        // 2. Center Oval Tabletop Arena with Seated Players, Wonder Scroll & Private Hand
        tabletopPanel = new TabletopArenaPanel();
        add(tabletopPanel, BorderLayout.CENTER);

        // 3. Bottom Three-Column Rustic Dock
        add(buildBottomDock(), BorderLayout.SOUTH);
    }

    private JPanel buildTopHeaderBar() {
        JPanel topPanel = new JPanel(new BorderLayout(12, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                GradientPaint gp = new GradientPaint(0, 0, WOOD_DARKEST, 0, getHeight(), WOOD_DARK);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());

                g2.setColor(BRONZE_TRIM);
                g2.fillRect(0, getHeight() - 4, getWidth(), 2);
                g2.setColor(GOLD_BRIGHT);
                g2.fillRect(0, getHeight() - 2, getWidth(), 2);
                g2.dispose();
            }
        };
        topPanel.setBorder(new EmptyBorder(9, 14, 11, 14));

        // Left: Carved Emblem + Local Player PFP & Name
        JPanel leftCluster = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        leftCluster.setOpaque(false);

        JLabel emblemLabel = new JLabel("\u2655 7 WONDERS DUEL");
        emblemLabel.setForeground(GOLD_BRIGHT);
        emblemLabel.setFont(new Font("Serif", Font.BOLD, 18));

        headerPlayerLabel = new JLabel(peer.getDisplayName() + "  \u2022  Room: " + roomCode + "  \u2022  :" + peer.getGamePort());
        headerPlayerLabel.setIcon(new PlayerAvatarIcon(peer.getDisplayName(), 28, true));
        headerPlayerLabel.setIconTextGap(8);
        headerPlayerLabel.setForeground(PARCHMENT_LIGHT);
        headerPlayerLabel.setFont(new Font("SansSerif", Font.BOLD, 12));

        leftCluster.add(emblemLabel);
        leftCluster.add(createVerticalDivider());
        leftCluster.add(headerPlayerLabel);
        topPanel.add(leftCluster, BorderLayout.WEST);

        // Center: Currency / Stat Capsules & Phase Badge
        JPanel centerStats = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 2));
        centerStats.setOpaque(false);

        headerCoinsPill = createStatCapsule("\u25C6 3 Coins", GOLD_BRIGHT);
        headerMilitaryPill = createStatCapsule("\u2694 0 Mil VP", new Color(242, 130, 115));
        headerStagesPill = createStatCapsule("\u25B2 0 Stages", new Color(138, 214, 165));

        headerPhaseBadge = new JLabel(" LOBBY ");
        headerPhaseBadge.setOpaque(true);
        headerPhaseBadge.setBackground(GOLD_BRIGHT);
        headerPhaseBadge.setForeground(WOOD_DARKEST);
        headerPhaseBadge.setFont(new Font("Serif", Font.BOLD, 12));
        headerPhaseBadge.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(BRONZE_TRIM, 1, true),
                new EmptyBorder(3, 10, 3, 10)
        ));

        centerStats.add(headerCoinsPill);
        centerStats.add(headerMilitaryPill);
        centerStats.add(headerStagesPill);
        centerStats.add(headerPhaseBadge);
        topPanel.add(centerStats, BorderLayout.CENTER);

        // Right: Lobby & Game Controls
        JPanel rightControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 7, 0));
        rightControls.setOpaque(false);

        verboseCheckBox = new JCheckBox("Verbose", peer.isVerbose());
        verboseCheckBox.setForeground(PARCHMENT_MID);
        verboseCheckBox.setFont(new Font("SansSerif", Font.PLAIN, 12));
        verboseCheckBox.setOpaque(false);
        verboseCheckBox.addActionListener(e -> peer.setVerbose(verboseCheckBox.isSelected()));

        JButton startVoteBtn = createRusticButton("Start Vote", BTN_GOLD, Color.WHITE, 12);
        startVoteBtn.addActionListener(e -> peer.broadcastLobbyStartVote());

        victoryScreenBtn = createRusticButton("\u2605 Standings", BTN_ROYAL, Color.WHITE, 12);
        victoryScreenBtn.setToolTipText("View Final Standings & Winner Screen");
        victoryScreenBtn.addActionListener(e -> showWinnerDialog(true));

        JButton quitBtn = createRusticButton("Quit", BTN_CRIMSON, Color.WHITE, 12);
        quitBtn.addActionListener(e -> {
            if (refreshTimer != null) {
                refreshTimer.stop();
            }
            peer.stop();
            dispose();
            System.exit(0);
        });

        rightControls.add(verboseCheckBox);
        rightControls.add(startVoteBtn);
        rightControls.add(victoryScreenBtn);
        rightControls.add(quitBtn);
        topPanel.add(rightControls, BorderLayout.EAST);

        return topPanel;
    }

    private JPanel buildBottomDock() {
        JPanel dock = new JPanel(new BorderLayout(10, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                GradientPaint gp = new GradientPaint(0, 0, WOOD_DARK, 0, getHeight(), WOOD_DARKEST);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(GOLD_ANTIQUE);
                g2.fillRect(0, 0, getWidth(), 2);
                g2.dispose();
            }
        };
        dock.setPreferredSize(new Dimension(0, 228));
        dock.setBorder(new EmptyBorder(9, 12, 10, 12));

        // 1. Left Dock: Tabbed Scoreboard / Lobby & Mesh / Protocol Log
        JTabbedPane leftTabs = new JTabbedPane();
        leftTabs.setPreferredSize(new Dimension(430, 0));
        leftTabs.setFont(new Font("SansSerif", Font.BOLD, 11));
        leftTabs.setBackground(WOOD_MEDIUM);
        leftTabs.setForeground(INK_PRIMARY);

        leftTabs.addTab("Scoreboard", buildTableauDockTab());
        leftTabs.addTab("Lobby & Ring", buildNetworkDockTab());
        leftTabs.addTab("Protocol Log", buildLogDockTab());

        // 2. Center Dock: Tactile Action Buttons (BUILD / WONDER STAGE / DISCARD)
        JPanel centerActions = buildActionDockPanel();

        // 3. Right Dock: Direct & Group Peer Chat
        JPanel rightChat = buildChatDockPanel();
        rightChat.setPreferredSize(new Dimension(350, 0));

        dock.add(leftTabs, BorderLayout.WEST);
        dock.add(centerActions, BorderLayout.CENTER);
        dock.add(rightChat, BorderLayout.EAST);

        return dock;
    }

    private JPanel buildTableauDockTab() {
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBackground(PARCHMENT_LIGHT);
        panel.setBorder(new EmptyBorder(4, 4, 4, 4));

        tableauTableModel = new DefaultTableModel(
                new String[]{"Player", "Coins", "Mil", "Stg", "VP", "Built Structures"}, 0
        ) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        JTable tableauTable = new JTable(tableauTableModel);
        styleRusticTable(tableauTable);
        tableauTable.getColumnModel().getColumn(0).setCellRenderer(new PlayerCellRenderer());
        tableauTable.getColumnModel().getColumn(0).setPreferredWidth(115);
        tableauTable.getColumnModel().getColumn(1).setMaxWidth(45);
        tableauTable.getColumnModel().getColumn(2).setMaxWidth(38);
        tableauTable.getColumnModel().getColumn(3).setMaxWidth(36);
        tableauTable.getColumnModel().getColumn(4).setMaxWidth(48);

        panel.add(wrapRusticScrollPane(tableauTable), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildNetworkDockTab() {
        JPanel wrapper = new JPanel(new BorderLayout(4, 4));
        wrapper.setBackground(PARCHMENT_LIGHT);
        wrapper.setBorder(new EmptyBorder(4, 4, 4, 4));

        JTabbedPane subTabs = new JTabbedPane();
        subTabs.setFont(new Font("SansSerif", Font.BOLD, 11));

        // Sub-tab A: Mesh Ring & Consensus
        JPanel meshPanel = new JPanel(new BorderLayout(4, 4));
        meshPanel.setBackground(PARCHMENT_LIGHT);

        sessionTableModel = new DefaultTableModel(new String[]{"ID", "Player", "Seat", "Wonder", "Status"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        sessionTable = new JTable(sessionTableModel);
        styleRusticTable(sessionTable);
        sessionTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sessionTable.getColumnModel().getColumn(0).setMaxWidth(34);
        sessionTable.getColumnModel().getColumn(1).setCellRenderer(new PlayerCellRenderer());
        sessionTable.getColumnModel().getColumn(2).setMaxWidth(40);
        sessionTable.getColumnModel().getColumn(4).setCellRenderer(new StatusBadgeRenderer());
        meshPanel.add(wrapRusticScrollPane(sessionTable), BorderLayout.CENTER);

        JPanel item5Bar = new JPanel(new GridLayout(1, 2, 6, 0));
        item5Bar.setOpaque(false);
        JButton pingCheckBtn = createRusticButton(
                "Check Reachability (PING)",
                new Color(30, 45, 72),
                Color.WHITE,
                11
        );
        pingCheckBtn.addActionListener(e -> triggerTimeoutCheck());
        JButton sendErrorBtn = createRusticButton("Broadcast ERROR", BTN_IRON, PARCHMENT_LIGHT, 11);
        sendErrorBtn.addActionListener(e -> triggerProtocolError());
        item5Bar.add(pingCheckBtn);
        item5Bar.add(sendErrorBtn);
        meshPanel.add(item5Bar, BorderLayout.SOUTH);

        // Sub-tab B: Lobby Discovery Roster
        JPanel rosterPanel = new JPanel(new BorderLayout());
        rosterPanel.setBackground(PARCHMENT_LIGHT);
        rosterTableModel = new DefaultTableModel(new String[]{"Player", "Lobby ID", "Endpoint"}, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
        JTable rosterTable = new JTable(rosterTableModel);
        styleRusticTable(rosterTable);
        rosterTable.getColumnModel().getColumn(0).setCellRenderer(new PlayerCellRenderer());
        rosterPanel.add(wrapRusticScrollPane(rosterTable), BorderLayout.CENTER);

        subTabs.addTab("Mesh Ring", meshPanel);
        subTabs.addTab("Lobby Roster", rosterPanel);
        wrapper.add(subTabs, BorderLayout.CENTER);
        return wrapper;
    }

    private JPanel buildLogDockTab() {
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBackground(WOOD_DARK);
        panel.setBorder(new EmptyBorder(4, 4, 4, 4));

        consoleLogArea = new JTextArea();
        consoleLogArea.setEditable(false);
        consoleLogArea.setFont(new Font("Monospaced", Font.PLAIN, 11));
        consoleLogArea.setBackground(CONSOLE_BG);
        consoleLogArea.setForeground(CONSOLE_FG);
        consoleLogArea.setCaretColor(GOLD_BRIGHT);
        consoleLogArea.setBorder(new EmptyBorder(6, 8, 6, 8));

        JButton clearBtn = createRusticButton("Clear Log", BTN_IRON, PARCHMENT_LIGHT, 11);
        clearBtn.addActionListener(e -> consoleLogArea.setText(""));

        JPanel topRow = new JPanel(new BorderLayout());
        topRow.setOpaque(false);
        JLabel lbl = new JLabel(" Live UDP Protocol Trace (0x01 - 0x19)");
        lbl.setForeground(GOLD_BRIGHT);
        lbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        topRow.add(lbl, BorderLayout.WEST);
        topRow.add(clearBtn, BorderLayout.EAST);

        panel.add(topRow, BorderLayout.NORTH);
        panel.add(wrapRusticScrollPane(consoleLogArea), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildActionDockPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(34, 21, 13));
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.setColor(BRONZE_TRIM);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.dispose();
            }
        };
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(10, 12, 10, 12));

        // Top info strip inside action dock
        JPanel topStrip = new JPanel(new BorderLayout(8, 0));
        topStrip.setOpaque(false);

        ringSeatsLabel = new JLabel("Awaiting Ceremony & Seats...");
        ringSeatsLabel.setForeground(GOLD_BRIGHT);
        ringSeatsLabel.setFont(new Font("SansSerif", Font.BOLD, 12));

        // Resources button
        JButton resourcesBtn = createRusticButton(
                "\u25A6 Resources",
                BTN_GOLD,
                Color.WHITE,
                11
        );

        resourcesBtn.setToolTipText(
                "View every player's resource production"
        );

        resourcesBtn.addActionListener(e -> showResourcesDialog());

// Start turn button
        JButton startTurnBtn = createRusticButton(
                "\u25B6 Start Age I Turn 1",
                BTN_ROYAL,
                Color.WHITE,
                11
        );

        startTurnBtn.addActionListener(e -> peer.guiStartDraftTurn());

// Group the two controls
        JPanel turnControls = new JPanel(
                new FlowLayout(FlowLayout.RIGHT, 6, 0)
        );

        turnControls.setOpaque(false);
        turnControls.add(resourcesBtn);
        turnControls.add(startTurnBtn);

        topStrip.add(ringSeatsLabel, BorderLayout.CENTER);
        topStrip.add(turnControls, BorderLayout.EAST);
        panel.add(topStrip, BorderLayout.NORTH);

        // Center 3 Big Tactile Tabletop Action Buttons
        JPanel buttonGrid = new JPanel(new GridLayout(1, 3, 10, 0));
        buttonGrid.setOpaque(false);

        JButton buildBtn = createBigActionButton("\u25B2 BUILD CARD", "Construct selected card", BTN_EMERALD);
        buildBtn.addActionListener(e -> submitDraftChoice("BUILD"));

        JButton wonderBtn = createBigActionButton("\u2726 WONDER STAGE", "Tuck card under Wonder", BTN_GOLD);
        wonderBtn.addActionListener(e -> submitDraftChoice("WONDER_STAGE"));

        JButton discardBtn = createBigActionButton("\u25C6 DISCARD", "Gain +3 Treasury Coins", BTN_CRIMSON);
        discardBtn.addActionListener(e -> submitDraftChoice("DISCARD"));

        buttonGrid.add(buildBtn);
        buttonGrid.add(wonderBtn);
        buttonGrid.add(discardBtn);
        panel.add(buttonGrid, BorderLayout.CENTER);

        // Bottom hint strip
        handHintLabel = new JLabel("Select a card from your hand above, then commit your sealed move.");
        handHintLabel.setForeground(PARCHMENT_DARK);
        handHintLabel.setFont(new Font("SansSerif", Font.ITALIC, 11));
        handHintLabel.setHorizontalAlignment(SwingConstants.CENTER);
        panel.add(handHintLabel, BorderLayout.SOUTH);

        return panel;
    }

    private JPanel buildChatDockPanel() {
        JPanel panel = new JPanel(new BorderLayout(5, 5)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(34, 21, 13));
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.setColor(BRONZE_TRIM);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.dispose();
            }
        };
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(8, 10, 8, 10));

        JPanel headerRow = new JPanel(new BorderLayout(6, 0));
        headerRow.setOpaque(false);
        JLabel chatTitle = new JLabel("\u2709 Tavern Chat");
        chatTitle.setForeground(GOLD_BRIGHT);
        chatTitle.setFont(new Font("Serif", Font.BOLD, 13));

        chatTargetCombo = new JComboBox<>(new String[]{"All Peers (Group Chat)"});
        chatTargetCombo.setFont(new Font("SansSerif", Font.PLAIN, 11));
        chatTargetCombo.setBackground(PARCHMENT_LIGHT);
        chatTargetCombo.setForeground(INK_PRIMARY);

        headerRow.add(chatTitle, BorderLayout.WEST);
        headerRow.add(chatTargetCombo, BorderLayout.EAST);
        panel.add(headerRow, BorderLayout.NORTH);

        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setFont(new Font("SansSerif", Font.PLAIN, 12));
        chatArea.setBackground(PARCHMENT_LIGHT);
        chatArea.setForeground(INK_PRIMARY);
        chatArea.setBorder(new EmptyBorder(5, 7, 5, 7));
        panel.add(wrapRusticScrollPane(chatArea), BorderLayout.CENTER);

        JPanel inputRow = new JPanel(new BorderLayout(6, 0));
        inputRow.setOpaque(false);

        chatInputField = new JTextField();
        chatInputField.setFont(new Font("SansSerif", Font.PLAIN, 12));
        chatInputField.setBackground(PARCHMENT_LIGHT);
        chatInputField.setForeground(INK_PRIMARY);
        chatInputField.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(BRONZE_TRIM, 1),
                new EmptyBorder(4, 7, 4, 7)
        ));
        chatInputField.addActionListener(e -> sendChat());

        JButton sendBtn = createRusticButton("Send", BTN_GOLD, Color.WHITE, 11);
        sendBtn.addActionListener(e -> sendChat());

        inputRow.add(chatInputField, BorderLayout.CENTER);
        inputRow.add(sendBtn, BorderLayout.EAST);
        panel.add(inputRow, BorderLayout.SOUTH);

        return panel;
    }


    /**
     * Opens the player resources window.
     */
    private void showResourcesDialog() {

        // Reuse the existing window if it is already open.
        if (resourcesDialog != null
                && resourcesDialog.isDisplayable()) {

            refreshResourcesTable();
            resourcesDialog.setVisible(true);
            resourcesDialog.toFront();
            return;
        }

        resourcesDialog = new JDialog(
                this,
                "7WD - Player Resources",
                false
        );

        resourcesDialog.setDefaultCloseOperation(
                JDialog.DISPOSE_ON_CLOSE
        );

        resourcesDialog.setSize(1120, 440);
        resourcesDialog.setMinimumSize(
                new Dimension(900, 340)
        );

        resourcesDialog.setLocationRelativeTo(this);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBackground(WOOD_DARK);
        root.setBorder(new EmptyBorder(12, 14, 12, 14));

        JLabel heading = new JLabel(
                "Player Resource Production & Trading Availability"
        );

        heading.setForeground(GOLD_BRIGHT);
        heading.setFont(new Font("Serif", Font.BOLD, 17));

        root.add(heading, BorderLayout.NORTH);

        String[] columns = {
                "Player",
                "Wood (fixed / trade)",
                "Stone (fixed / trade)",
                "Clay (fixed / trade)",
                "Ore (fixed / trade)",
                "Glass (fixed / trade)",
                "Papyrus (fixed / trade)",
                "Textile (fixed / trade)",
                "Flexible Production"
        };

        resourcesTableModel = new DefaultTableModel(
                columns, 0
        ) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        resourcesTable = new JTable(resourcesTableModel);

        styleRusticTable(resourcesTable);

        resourcesTable.setFillsViewportHeight(true);
        resourcesTable.setAutoResizeMode(
                JTable.AUTO_RESIZE_ALL_COLUMNS
        );

        resourcesTable.getTableHeader()
                .setReorderingAllowed(false);

        resourcesTable.setRowHeight(30);

        resourcesTable.getColumnModel()
                .getColumn(0).setPreferredWidth(130);

        for (int column = 1; column <= 7; column++) {
            resourcesTable.getColumnModel()
                    .getColumn(column)
                    .setPreferredWidth(112);
        }

        resourcesTable.getColumnModel()
                .getColumn(8).setPreferredWidth(220);

        JPanel tablePanel = new JPanel(new BorderLayout());
        tablePanel.setBackground(PARCHMENT_LIGHT);
        tablePanel.setBorder(
                new LineBorder(GOLD_ANTIQUE, 2)
        );

        tablePanel.add(
                wrapRusticScrollPane(resourcesTable),
                BorderLayout.CENTER
        );

        root.add(tablePanel, BorderLayout.CENTER);

        JLabel explanation = new JLabel(
                "Fixed = guaranteed production per turn  |  "
                        + "Trade = currently offerable to neighbors  |  "
                        + "Flexible = choose one listed resource when paying a cost"
        );

        explanation.setForeground(PARCHMENT_MID);
        explanation.setFont(
                new Font("SansSerif", Font.PLAIN, 11)
        );

        root.add(explanation, BorderLayout.SOUTH);

        resourcesDialog.setContentPane(root);
        resourcesDialog.setVisible(true);

        refreshResourcesTable();
    }


    /**
     * Refreshes resource data for every player.
     */
    private void refreshResourcesTable() {

        if (resourcesDialog == null
                || !resourcesDialog.isDisplayable()
                || resourcesTableModel == null
                || !resourcesDialog.isVisible()) {
            return;
        }

        resourcesTableModel.setRowCount(0);

        GameManager gameManager = peer.getGameManager();

        if (gameManager == null
                || gameManager.getAllPlayerStates().isEmpty()) {

            resourcesTableModel.addRow(
                    new Object[]{
                            "Waiting for game session",
                            "-", "-", "-", "-", "-", "-", "-", "-"
                    }
            );

            return;
        }

        List<Integer> playerIds = new ArrayList<>(
                gameManager.getAllPlayerStates().keySet()
        );

        // Display players in seating order.
        RingAssignment ring = peer.getRingAssignment();

        if (ring != null) {
            playerIds.sort(Comparator.comparingInt(id -> {
                int seat = ring.getSeatForPeer(id);

                return seat >= 0
                        ? seat
                        : Integer.MAX_VALUE;
            }));
        } else {
            playerIds.sort(Integer::compareTo);
        }

        ResourceType[] resources = {
                ResourceType.WOOD,
                ResourceType.STONE,
                ResourceType.CLAY,
                ResourceType.ORE,
                ResourceType.GLASS,
                ResourceType.PAPYRUS,
                ResourceType.TEXTILE
        };

        for (int peerId : playerIds) {

            PlayerState playerState =
                    gameManager.getPlayerState(peerId);

            if (playerState == null) {
                continue;
            }

            WonderBoard board =
                    peer.getWonderBoardForPeer(peerId);

            Map<ResourceType, Integer> fixedProduction =
                    playerState.getFixedProduction(null, board);

            Map<ResourceType, Integer> tradeableProduction =
                    calculateTradeableProduction(
                            playerState, board
                    );

            Object[] row = new Object[9];

            row[0] = resolvePlayerDisplayName(peerId);

            for (int i = 0; i < resources.length; i++) {

                ResourceType resource = resources[i];

                int fixed = fixedProduction.getOrDefault(
                        resource, 0
                );

                int tradeable = tradeableProduction.getOrDefault(
                        resource, 0
                );

                row[i + 1] = fixed + " / " + tradeable;
            }

            row[8] = formatFlexibleProduction(playerState);

            resourcesTableModel.addRow(row);
        }
    }


    /**
     * Calculates how many resources each player can offer
     * to their neighbors.
     */
    private Map<ResourceType, Integer> calculateTradeableProduction(
            PlayerState playerState,
            WonderBoard wonderBoard) {

        Map<ResourceType, Integer> tradeable =
                new EnumMap<>(ResourceType.class);

        for (ResourceType resource : ResourceType.values()) {
            tradeable.put(resource, 0);
        }

        // Wonder starting resource.
        if (wonderBoard != null
                && wonderBoard.getStartingResource() != null) {

            tradeable.merge(
                    wonderBoard.getStartingResource(),
                    1,
                    Integer::sum
            );
        }

        // Production from built cards.
        for (Card card : playerState.getBuiltCardDetails()) {

            ResourceProduction production =
                    card.getResourceProduction();

            if (!production.isTradable()) {
                continue;
            }

            // Fixed production.
            for (Map.Entry<ResourceType, Integer> entry
                    : production.getFixedProduction().entrySet()) {

                tradeable.merge(
                        entry.getKey(),
                        entry.getValue(),
                        Integer::sum
                );
            }

            // Flexible production options.
            for (ResourceType option
                    : production.getFlexibleProduction()) {

                tradeable.merge(
                        option,
                        1,
                        Integer::sum
                );
            }
        }

        return tradeable;
    }


    /**
     * Displays flexible production choices.
     */
    private String formatFlexibleProduction(
            PlayerState playerState) {

        List<Set<ResourceType>> options =
                playerState.getFlexibleProduction(null);

        if (options.isEmpty()) {
            return "None";
        }

        StringBuilder result = new StringBuilder();

        for (Set<ResourceType> optionSet : options) {

            if (result.length() > 0) {
                result.append(" | ");
            }

            boolean first = true;

            for (ResourceType resource : ResourceType.values()) {

                if (optionSet.contains(resource)) {

                    if (!first) {
                        result.append(" / ");
                    }

                    result.append(resource.name());
                    first = false;
                }
            }
        }

        return result.length() == 0
                ? "None"
                : result.toString();
    }


    /**
     * Custom rustic gaming tabletop arena with aged oak planks, oval
     * stone/parchment board, seated players with circular initial avatars +
     * nameplates, Wonder banner, and the player's private hand.
     */
    private class TabletopArenaPanel extends JPanel {

        private final JPanel centerParchmentWorkspace;
        private final List<SeatVisual> currentSeats = new ArrayList<>();

        public TabletopArenaPanel() {
            setLayout(null);
            setOpaque(true);

            // Center Parchment Workspace (Wonder Board + Private Hand)
            centerParchmentWorkspace = new JPanel(new BorderLayout(6, 6)) {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    GradientPaint gp = new GradientPaint(0, 0, PARCHMENT_LIGHT, 0, getHeight(), PARCHMENT_MID);
                    g2.setPaint(gp);
                    g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);

                    g2.setStroke(new BasicStroke(2f));
                    g2.setColor(GOLD_ANTIQUE);
                    g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 16, 16);
                    g2.dispose();
                }
            };
            centerParchmentWorkspace.setOpaque(false);
            centerParchmentWorkspace.setBorder(new EmptyBorder(8, 12, 8, 12));

            // Top of center scroll: Turn Status + Wonder Board
            JPanel scrollHeader = new JPanel(new BorderLayout(8, 4));
            scrollHeader.setOpaque(false);
            scrollHeader.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BRONZE_TRIM));

            JPanel wonderTextStack = new JPanel();
            wonderTextStack.setOpaque(false);
            wonderTextStack.setLayout(new BoxLayout(wonderTextStack, BoxLayout.Y_AXIS));

            wonderHeaderLabel = new JLabel("\u2655 Wonder: Pending Randomness Ceremony (Click 'Start Vote' in Lobby)");
            wonderHeaderLabel.setFont(new Font("Serif", Font.BOLD, 14));
            wonderHeaderLabel.setForeground(INK_PRIMARY);

            wonderStagesLabel = new JLabel("Stages and starting resource will appear once seats are dealt.");
            wonderStagesLabel.setFont(new Font("SansSerif", Font.PLAIN, 11));
            wonderStagesLabel.setForeground(INK_MUTED);

            wonderTextStack.add(wonderHeaderLabel);
            wonderTextStack.add(Box.createVerticalStrut(2));
            wonderTextStack.add(wonderStagesLabel);
            wonderTextStack.add(Box.createVerticalStrut(4));

            draftStatusLabel = new JLabel("Age: -  \u2022  Turn: -  \u2022  Phase: LOBBY");
            draftStatusLabel.setFont(new Font("Serif", Font.BOLD, 13));
            draftStatusLabel.setForeground(new Color(128, 64, 18));
            draftStatusLabel.setHorizontalAlignment(SwingConstants.RIGHT);

            scrollHeader.add(wonderTextStack, BorderLayout.CENTER);
            scrollHeader.add(draftStatusLabel, BorderLayout.EAST);
            centerParchmentWorkspace.add(scrollHeader, BorderLayout.NORTH);

            // Center of scroll: Private Hand List
            handListModel = new DefaultListModel<>();
            handList = new JList<>(handListModel);
            handList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            handList.setFixedCellHeight(29);
            handList.setOpaque(false);
            handList.setBackground(PARCHMENT_LIGHT);
            handList.setCellRenderer(new RusticCardHandRenderer());

            JScrollPane handScroll = new JScrollPane(handList);
            handScroll.setBorder(new LineBorder(BRONZE_TRIM, 1));
            handScroll.getViewport().setBackground(PARCHMENT_LIGHT);
            centerParchmentWorkspace.add(handScroll, BorderLayout.CENTER);

            add(centerParchmentWorkspace);

            // Allow clicking a player seat around the table to select them in Mesh Ring / Chat
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    for (SeatVisual sv : currentSeats) {
                        if (sv.hitBounds != null && sv.hitBounds.contains(e.getPoint()) && !sv.isLocal) {
                            selectPeerInTablesAndChat(sv.peerId, sv.displayName);
                            break;
                        }
                    }
                }
            });
        }

        public void updateSeats(List<SeatVisual> seats) {
            currentSeats.clear();
            currentSeats.addAll(seats);
            repaint();
        }

        @Override
        public void doLayout() {
            int w = getWidth();
            int h = getHeight();
            int sideMargin = Math.max(185, (int) (w * 0.16));
            int topMargin = 104;
            int bottomMargin = 108;

            int cw = Math.max(420, w - sideMargin * 2);
            int ch = Math.max(150, h - topMargin - bottomMargin);
            centerParchmentWorkspace.setBounds(sideMargin, topMargin, cw, ch);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();

            // 1. Aged Wood Plank Background
            g2.setColor(WOOD_DARKEST);
            g2.fillRect(0, 0, w, h);

            int plankHeight = 36;
            for (int y = 0; y < h; y += plankHeight) {
                Color c1 = ((y / plankHeight) % 2 == 0) ? new Color(34, 21, 12) : new Color(40, 25, 14);
                g2.setColor(c1);
                g2.fillRect(0, y, w, plankHeight - 1);
                g2.setColor(new Color(18, 10, 6));
                g2.drawLine(0, y + plankHeight - 1, w, y + plankHeight - 1);
            }

            // Warm tavern lantern glow
            RadialGradientPaint lanternGlow = new RadialGradientPaint(
                    new Point2D.Float(w / 2f, h / 2f),
                    Math.max(w, h) * 0.55f,
                    new float[]{0f, 0.7f, 1f},
                    new Color[]{new Color(120, 78, 36, 95), new Color(46, 28, 16, 40), new Color(15, 9, 5, 160)}
            );
            g2.setPaint(lanternGlow);
            g2.fillRect(0, 0, w, h);

            // 2. Oval Rustic Gaming Table
            int tableMarginX = Math.max(95, (int) (w * 0.08));
            int tableMarginY = 38;
            int tableW = w - tableMarginX * 2;
            int tableH = h - tableMarginY * 2;

            g2.setColor(new Color(10, 6, 3, 170));
            g2.fill(new RoundRectangle2D.Double(tableMarginX + 4, tableMarginY + 8, tableW, tableH, tableH * 0.75, tableH * 0.75));

            GradientPaint rimPaint = new GradientPaint(0, tableMarginY, WOOD_LIGHT, 0, tableMarginY + tableH, WOOD_DARK);
            g2.setPaint(rimPaint);
            g2.fill(new RoundRectangle2D.Double(tableMarginX, tableMarginY, tableW, tableH, tableH * 0.75, tableH * 0.75));

            g2.setStroke(new BasicStroke(3f));
            g2.setColor(GOLD_ANTIQUE);
            g2.draw(new RoundRectangle2D.Double(tableMarginX, tableMarginY, tableW, tableH, tableH * 0.75, tableH * 0.75));

            int rimThickness = 18;
            int innerX = tableMarginX + rimThickness;
            int innerY = tableMarginY + rimThickness;
            int innerW = tableW - rimThickness * 2;
            int innerH = tableH - rimThickness * 2;

            RadialGradientPaint feltPaint = new RadialGradientPaint(
                    new Point2D.Float(w / 2f, h / 2f),
                    Math.max(innerW, innerH) * 0.55f,
                    new float[]{0f, 1f},
                    new Color[]{TABLE_SURFACE_LIGHT, TABLE_SURFACE_DARK}
            );
            g2.setPaint(feltPaint);
            g2.fill(new RoundRectangle2D.Double(innerX, innerY, innerW, innerH, innerH * 0.72, innerH * 0.72));

            g2.setStroke(new BasicStroke(1.5f));
            g2.setColor(new Color(214, 174, 86, 110));
            g2.draw(new RoundRectangle2D.Double(innerX + 4, innerY + 4, innerW - 8, innerH - 8, innerH * 0.7, innerH * 0.7));

            // 3. Draw Seated Players Around the Oval Table
            drawSeatedPlayers(g2, w, h, tableMarginX, tableMarginY, tableW, tableH);

            g2.dispose();
        }

        private void drawSeatedPlayers(Graphics2D g2, int w, int h, int tx, int ty, int tw, int th) {
            if (currentSeats.isEmpty()) {
                return;
            }

            double cx = w / 2.0;
            double cy = h / 2.0;
            double rx = (tw / 2.0) - 18;
            double ry = (th / 2.0) - 8;

            int count = currentSeats.size();
            for (int i = 0; i < count; i++) {
                SeatVisual seat = currentSeats.get(i);
                double angleRad;

                if (i == 0) {
                    angleRad = Math.PI / 2.0;
                } else {
                    double startDeg = 168.0;
                    double endDeg = 372.0;
                    double t = (count == 2) ? 0.5 : (double) (i - 1) / (count - 2);
                    double deg = startDeg + t * (endDeg - startDeg);
                    angleRad = Math.toRadians(deg);
                }

                int seatX = (int) Math.round(cx + rx * Math.cos(angleRad));
                int seatY = (int) Math.round(cy + ry * Math.sin(angleRad));

                seatX = Math.max(92, Math.min(w - 92, seatX));
                seatY = Math.max(46, Math.min(h - 54, seatY));

                paintSinglePlayerSeat(g2, seat, seatX, seatY);
            }
        }

        private void paintSinglePlayerSeat(Graphics2D g2, SeatVisual seat, int centerX, int centerY) {
            int avatarSize = seat.isLocal ? 56 : 50;
            int avatarX = centerX - avatarSize / 2;
            int avatarY = centerY - avatarSize / 2 - 10;

            if (seat.isLocal) {
                g2.setColor(new Color(235, 193, 82, 95));
                g2.fillOval(avatarX - 5, avatarY - 5, avatarSize + 10, avatarSize + 10);
            } else if (!seat.disconnected) {
                g2.setColor(new Color(46, 160, 96, 70));
                g2.fillOval(avatarX - 3, avatarY - 3, avatarSize + 6, avatarSize + 6);
            }

            PlayerAvatarIcon avatar = new PlayerAvatarIcon(seat.displayName, avatarSize, seat.isLocal, seat.disconnected);
            avatar.paintIcon(this, g2, avatarX, avatarY);

            String labelText = seat.displayName;
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics fm = g2.getFontMetrics();
            int pillW = Math.max(76, fm.stringWidth(labelText) + 18);
            int pillH = 20;
            int pillX = centerX - pillW / 2;
            int pillY = avatarY + avatarSize - 6;

            g2.setColor(WOOD_DARKEST);
            g2.fillRoundRect(pillX, pillY, pillW, pillH, 10, 10);
            g2.setStroke(new BasicStroke(1.5f));
            g2.setColor(seat.isLocal ? GOLD_BRIGHT : (seat.disconnected ? BTN_CRIMSON : BRONZE_TRIM));
            g2.drawRoundRect(pillX, pillY, pillW, pillH, 10, 10);

            g2.setColor(seat.isLocal ? GOLD_BRIGHT : PARCHMENT_LIGHT);
            int textX = pillX + (pillW - fm.stringWidth(labelText)) / 2;
            int textY = pillY + ((pillH - fm.getHeight()) / 2) + fm.getAscent();
            g2.drawString(labelText, textX, textY);

            String statsLine = seat.statsText;
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            FontMetrics sfm = g2.getFontMetrics();
            int badgeW = Math.max(96, sfm.stringWidth(statsLine) + 14);
            int badgeH = 18;
            int badgeX = centerX - badgeW / 2;
            int badgeY = pillY + pillH + 3;

            g2.setColor(new Color(28, 18, 10, 220));
            g2.fillRoundRect(badgeX, badgeY, badgeW, badgeH, 8, 8);
            g2.setColor(new Color(148, 108, 52, 180));
            g2.drawRoundRect(badgeX, badgeY, badgeW, badgeH, 8, 8);

            g2.setColor(seat.disconnected ? new Color(240, 120, 110) : PARCHMENT_MID);
            g2.drawString(statsLine, badgeX + (badgeW - sfm.stringWidth(statsLine)) / 2, badgeY + 13);

            seat.hitBounds = new RoundRectangle2D.Double(
                    Math.min(pillX, badgeX),
                    avatarY,
                    Math.max(pillW, badgeW),
                    (badgeY + badgeH) - avatarY,
                    12, 12
            );
        }
    }

    private static class SeatVisual {

        final int peerId;
        final String displayName;
        final String statsText;
        final boolean isLocal;
        final boolean disconnected;
        RoundRectangle2D hitBounds;

        SeatVisual(int peerId, String displayName, String statsText, boolean isLocal, boolean disconnected) {
            this.peerId = peerId;
            this.displayName = displayName;
            this.statsText = statsText;
            this.isLocal = isLocal;
            this.disconnected = disconnected;
        }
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
                    "Please select a card from your private hand on the table first.",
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

        peer.pingPeerForStatus(targetId);
    }

    private void triggerProtocolError() {
        Integer targetId = getSelectedSessionPeerId();
        if (targetId == null) {
            JOptionPane.showMessageDialog(this,
                    "Select a peer row in the Mesh Ring tab (or click their seat on the table) first.",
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

    private void selectPeerInTablesAndChat(int peerId, String displayName) {
        for (int r = 0; r < sessionTableModel.getRowCount(); r++) {
            Object val = sessionTableModel.getValueAt(r, 0);
            if (val instanceof Integer && (Integer) val == peerId) {
                sessionTable.setRowSelectionInterval(r, r);
                break;
            }
        }
        String item = "Peer " + peerId + " (" + displayName + ")";
        for (int i = 0; i < chatTargetCombo.getItemCount(); i++) {
            if (item.equals(chatTargetCombo.getItemAt(i))) {
                chatTargetCombo.setSelectedIndex(i);
                break;
            }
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
            appendChatLine("[You -> Group] " + text);
        } else {
            String[] parts = target.split(" ");
            String peerIdStr = (parts.length > 1) ? parts[1] : "0";
            peer.sendDirectMessage(peerIdStr, text);
            appendChatLine("[You -> Peer " + peerIdStr + "] " + text);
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

    private String resolvePlayerDisplayName(int peerId) {
        if (peerId == peer.getLocalManifestPeerId()) {
            return peer.getDisplayName() + " (You)";
        }
        if (peer.getSessionManager() != null) {
            PeerSession s = peer.getSessionManager().getSession(String.valueOf(peerId));
            if (s != null && s.getDisplayName() != null && !s.getDisplayName().isBlank()) {
                return s.getDisplayName();
            }
        }
        return "Peer #" + peerId;
    }

    private void refreshUiState() {
        int localId = peer.getLocalManifestPeerId();
        RingAssignment ring = peer.getRingAssignment();
        DraftManager draft = peer.getDraftManager();

        // Top Header & Phase Badge
        String phaseStr = (draft != null && draft.getPhase() != null) ? String.valueOf(draft.getPhase()) : "LOBBY";
        int turnNum = (draft != null) ? draft.getCurrentTurn() : 0;

        String phaseText = (localId < 0)
                ? "LOBBY"
                : ("AGE " + peer.getCurrentAge() + " \u2022 " + phaseStr);
        headerPlayerLabel.setText(peer.getDisplayName()
                + (localId > 0 ? " (#" + localId + ")" : "")
                + "  \u2022  Room: " + roomCode
                + "  \u2022  UDP :" + peer.getGamePort());
        headerPhaseBadge.setText(" " + phaseText + " ");

        // Lobby Roster
        rosterTableModel.setRowCount(0);
        if (peer.getLobbyManager() != null) {
            for (PeerInfo info : peer.getLobbyManager().getAllPeers()) {
                String shortId = info.getLobbyPeerId().substring(0, Math.min(8, info.getLobbyPeerId().length()));
                rosterTableModel.addRow(new Object[]{
                    info.getDisplayName(),
                    shortId + "...",
                    info.getAddress().getHostAddress() + ":" + info.getPort()
                });
            }
        }

        // Mesh Sessions
        Integer selectedId = getSelectedSessionPeerId();
        String selectedChat = (String) chatTargetCombo.getSelectedItem();

        sessionTableModel.setRowCount(0);
        DefaultComboBoxModel<String> chatModel = new DefaultComboBoxModel<>();
        chatModel.addElement("All Peers (Group Chat)");

        int rowToSelect = -1;
        int rowIdx = 0;
        if (peer.getSessionManager() != null) {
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
                + "  \u2022  Turn " + turnNum
                + "  \u2022  " + phaseStr);

        if (ring != null) {
            ringSeatsLabel.setText("Seat #" + ring.getLocalSeat()
                    + " | L: " + resolvePlayerDisplayName(ring.getLeftNeighborPeerId())
                    + " | R: " + resolvePlayerDisplayName(ring.getRightNeighborPeerId()));
        }

        // Wonder Showcase & Local Player Stats
        WonderBoard myWonder = peer.getLocalWonderBoard();
        GameManager gm = peer.getGameManager();
        PlayerState myState = (gm != null && localId > 0) ? gm.getPlayerState(localId) : null;
        int completedStages = (myState != null) ? myState.getCompletedWonderStages() : 0;

        if (myWonder != null) {
            wonderHeaderLabel.setText("\u2655 " + myWonder.getBoardName()
                    + " (Side " + myWonder.getSide() + ")  \u2022  Starting Resource: "
                    + myWonder.getStartingResource());

            StringBuilder stagesSummary = new StringBuilder("<html>");
            for (WonderStage st : myWonder.getStages()) {
                boolean done = st.getStageIndex() <= completedStages;
                stagesSummary.append(done ? "<font color='#1F7A44'><b>[\u2714 Stage " : "<font color='#5C4630'>[Stage ")
                        .append(st.getStageIndex())
                        .append(": ")
                        .append(formatCost(st.getResourceCost()))
                        .append(" \u2192 ")
                        .append(st.getEffectText())
                        .append(done ? "]</b></font>  " : "]</font>  ");
            }
            stagesSummary.append("</html>");
            wonderStagesLabel.setText(stagesSummary.toString());
        }

        if (myState != null) {
            headerCoinsPill.setText("\u25C6 " + myState.getCoins() + " Coins");
            headerMilitaryPill.setText("\u2694 " + myState.getMilitaryScore() + " Mil VP");
            headerStagesPill.setText("\u25B2 " + myState.getCompletedWonderStages() + " Stages");
        }

        // Update Tabletop Seats
        updateTabletopSeats(localId, ring);

        // Private Hand list
        List<String> hand = peer.getCurrentHand();
        if (hand == null) {
            hand = List.of();
        }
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
        if (gm != null) {
            for (Map.Entry<Integer, PlayerState> entry : gm.getAllPlayerStates().entrySet()) {
                PlayerState ps = entry.getValue();
                WonderBoard boardForPeer = peer.getWonderBoardForPeer(ps.getPeerId());
                GameManager.ScoreBreakdown sb = gm.computeScoreBreakdown(ps.getPeerId(), boardForPeer);

                tableauTableModel.addRow(new Object[]{
                    resolvePlayerDisplayName(ps.getPeerId()),
                    ps.getCoins(),
                    ps.getMilitaryScore(),
                    ps.getCompletedWonderStages(),
                    sb.total() + " VP",
                    ps.getBuiltCards().isEmpty() ? "None yet" : String.join(", ", ps.getBuiltCards())
                });
            }
        }

        // Keep the resource window synchronized with the game.
        refreshResourcesTable();

        // Check if ScoringManager has finished the game and show the Winner Screen automatically
        ScoringManager sm = resolveScoringManager();
        if (sm != null && sm.isGameEnded() && !winnerDialogShown) {
            winnerDialogShown = true;
            showWinnerDialog(false);
        }
    }

    private void updateTabletopSeats(int localId, RingAssignment ring) {
        List<SeatVisual> seats = new ArrayList<>();
        GameManager gm = peer.getGameManager();

        if (ring != null && !ring.getRingOrder().isEmpty()) {
            List<Integer> order = ring.getRingOrder();
            int n = order.size();
            int localIdx = order.indexOf(localId);
            if (localIdx < 0) {
                localIdx = 0;
            }

            for (int offset = 0; offset < n; offset++) {
                int idx = (offset == 0) ? localIdx : (localIdx - offset + n) % n;
                int pid = order.get(idx);
                boolean isLocal = (pid == localId);
                PeerSession session = (!isLocal && peer.getSessionManager() != null)
                        ? peer.getSessionManager().getSession(String.valueOf(pid))
                        : null;
                boolean disconnected = session != null && session.isDisconnected();

                PlayerState ps = (gm != null) ? gm.getPlayerState(pid) : null;
                WonderBoard wb = peer.getWonderBoardForPeer(pid);
                String wonderShort = (wb != null) ? wb.getBoardName() : "Wonder";
                int coins = (ps != null) ? ps.getCoins() : 3;
                int mil = (ps != null) ? ps.getMilitaryScore() : 0;
                int stg = (ps != null) ? ps.getCompletedWonderStages() : 0;

                String stats = disconnected
                        ? "DISCONNECTED"
                        : ("\u25C6" + coins + "  \u2694" + mil + "  \u25B2" + stg + " (" + wonderShort + ")");

                seats.add(new SeatVisual(
                        pid,
                        resolvePlayerDisplayName(pid),
                        stats,
                        isLocal,
                        disconnected
                ));
            }
        } else {
            seats.add(new SeatVisual(-1, peer.getDisplayName() + " (You)", "LOBBY \u2022 READY", true, false));
            if (peer.getLobbyManager() != null) {
                for (PeerInfo info : peer.getLobbyManager().getAllPeers()) {
                    if (info.getDisplayName().equals(peer.getDisplayName())
                            && info.getPort() == peer.getGamePort()) {
                        continue;
                    }
                    seats.add(new SeatVisual(-1, info.getDisplayName(), "LOBBY \u2022 :" + info.getPort(), false, false));
                }
            }
        }

        tabletopPanel.updateSeats(seats);
    }

    /**
     * Displays the Rustic Victory / Final Standings Screen with the winner's
     * circular first-letter avatar, full name, and complete 7-category score
     * table.
     */
    private void showWinnerDialog(boolean manualTrigger) {
        ScoringManager sm = resolveScoringManager();
        if (sm == null || sm.getVerifiedReports().isEmpty()) {
            if (manualTrigger) {
                JOptionPane.showMessageDialog(
                        this,
                        "Final scores are not ready yet.\nComplete Age III (or broadcast /score) to trigger end-game scoring.",
                        "Game Still In Progress",
                        JOptionPane.INFORMATION_MESSAGE
                );
            }
            return;
        }

        Map<Integer, GameManager.ScoreBreakdown> reports = sm.getVerifiedReports();
        List<Integer> rankedIds = new ArrayList<>(reports.keySet());
        rankedIds.sort(Comparator
                .comparingInt((Integer pid) -> reports.get(pid).total())
                .thenComparingInt(pid -> {
                    PlayerState ps = peer.getGameManager().getPlayerState(pid);
                    return ps != null ? ps.getCoins() : 0;
                })
                .reversed()
        );

        int winnerPeerId = rankedIds.get(0);
        GameManager.ScoreBreakdown winnerBreakdown = reports.get(winnerPeerId);
        String winnerName = resolvePlayerDisplayName(winnerPeerId);
        boolean localWon = (winnerPeerId == peer.getLocalManifestPeerId());

        JDialog dialog = new JDialog(this, "7 Wonders Duel - Final Victory Standings", true);
        dialog.setSize(780, 520);
        dialog.setLocationRelativeTo(this);

        JPanel root = new JPanel(new BorderLayout(12, 12)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                GradientPaint gp = new GradientPaint(0, 0, WOOD_DARK, 0, getHeight(), WOOD_DARKEST);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setStroke(new BasicStroke(3f));
                g2.setColor(GOLD_BRIGHT);
                g2.drawRect(1, 1, getWidth() - 3, getHeight() - 3);
                g2.dispose();
            }
        };
        root.setBorder(new EmptyBorder(16, 18, 16, 18));

        // 1. Top Winner Spotlight Banner
        JPanel spotlight = new JPanel(new BorderLayout(14, 6)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                GradientPaint gp = new GradientPaint(0, 0, PARCHMENT_LIGHT, 0, getHeight(), PARCHMENT_MID);
                g2.setPaint(gp);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);
                g2.setStroke(new BasicStroke(2.5f));
                g2.setColor(GOLD_BRIGHT);
                g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 16, 16);
                g2.dispose();
            }
        };
        spotlight.setOpaque(false);
        spotlight.setBorder(new EmptyBorder(14, 18, 14, 18));

        JLabel winnerAvatar = new JLabel(new PlayerAvatarIcon(winnerName, 74, true, false));
        spotlight.add(winnerAvatar, BorderLayout.WEST);

        JPanel winnerTextPanel = new JPanel();
        winnerTextPanel.setOpaque(false);
        winnerTextPanel.setLayout(new BoxLayout(winnerTextPanel, BoxLayout.Y_AXIS));

        JLabel crownHeadline = new JLabel(localWon
                ? "\u2605 VICTORY! YOU RULE THE ANCIENT WORLD! \u2605"
                : "\u2605 GRAND ARCHITECT WINNER \u2605");
        crownHeadline.setFont(new Font("Serif", Font.BOLD, 16));
        crownHeadline.setForeground(new Color(148, 86, 12));

        JLabel winnerNameLabel = new JLabel(winnerName);
        winnerNameLabel.setFont(new Font("Serif", Font.BOLD, 26));
        winnerNameLabel.setForeground(INK_PRIMARY);

        PlayerState winnerState = peer.getGameManager().getPlayerState(winnerPeerId);
        int winnerCoins = (winnerState != null) ? winnerState.getCoins() : 0;
        String summaryText = (sm.getWinnerSummary() != null && !sm.getWinnerSummary().isBlank())
                ? sm.getWinnerSummary()
                : ("Total Victory Points: " + winnerBreakdown.total() + " VP  \u2022  Treasury: " + winnerCoins + " Coins");

        JLabel winnerStatsLabel = new JLabel(summaryText);
        winnerStatsLabel.setFont(new Font("SansSerif", Font.BOLD, 13));
        winnerStatsLabel.setForeground(INK_MUTED);

        winnerTextPanel.add(crownHeadline);
        winnerTextPanel.add(Box.createVerticalStrut(3));
        winnerTextPanel.add(winnerNameLabel);
        winnerTextPanel.add(Box.createVerticalStrut(4));
        winnerTextPanel.add(winnerStatsLabel);
        spotlight.add(winnerTextPanel, BorderLayout.CENTER);

        JPanel vpBadge = new JPanel(new GridBagLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(WOOD_DARK);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.setColor(GOLD_BRIGHT);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
                g2.dispose();
            }
        };
        vpBadge.setOpaque(false);
        vpBadge.setPreferredSize(new Dimension(112, 76));
        JLabel vpLabel = new JLabel("<html><center><font size='6' color='#EBC152'><b>"
                + winnerBreakdown.total()
                + "</b></font><br><font size='3' color='#FAF3E4'>VICTORY PTS</font></center></html>");
        vpBadge.add(vpLabel);
        spotlight.add(vpBadge, BorderLayout.EAST);

        root.add(spotlight, BorderLayout.NORTH);

        // 2. Center Full Category Breakdown Scoreboard Table
        DefaultTableModel finalModel = new DefaultTableModel(
                new String[]{"Rank", "Player", "Total VP", "Military", "Treasury", "Wonder", "Civilian", "Science", "Trade", "Guilds"}, 0
        ) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };

        int rank = 1;
        for (int pid : rankedIds) {
            GameManager.ScoreBreakdown sb = reports.get(pid);
            String rankStr = (rank == 1) ? "#1 \u2605" : ("#" + rank);
            finalModel.addRow(new Object[]{
                rankStr,
                resolvePlayerDisplayName(pid),
                sb.total() + " VP",
                sb.military(),
                sb.coins(),
                sb.wonders(),
                sb.civilian(),
                sb.science(),
                sb.commercial(),
                sb.guilds()
            });
            rank++;
        }

        JTable finalTable = new JTable(finalModel);
        styleRusticTable(finalTable);
        finalTable.setRowHeight(34);
        finalTable.getColumnModel().getColumn(0).setMaxWidth(62);
        finalTable.getColumnModel().getColumn(1).setPreferredWidth(155);
        finalTable.getColumnModel().getColumn(1).setCellRenderer(new PlayerCellRenderer());
        finalTable.getColumnModel().getColumn(2).setPreferredWidth(76);

        JPanel tableCard = new JPanel(new BorderLayout(6, 6));
        tableCard.setBackground(PARCHMENT_LIGHT);
        TitledBorder tb = BorderFactory.createTitledBorder(
                new LineBorder(GOLD_ANTIQUE, 1, true),
                " Final Civilization Score Breakdown "
        );
        tb.setTitleFont(new Font("Serif", Font.BOLD, 13));
        tb.setTitleColor(INK_PRIMARY);
        tableCard.setBorder(BorderFactory.createCompoundBorder(tb, new EmptyBorder(6, 8, 8, 8)));
        tableCard.add(wrapRusticScrollPane(finalTable), BorderLayout.CENTER);

        root.add(tableCard, BorderLayout.CENTER);

        // 3. Bottom Action Buttons
        JPanel bottomButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        bottomButtons.setOpaque(false);

        JButton returnBtn = createRusticButton("Return to Table", BTN_GOLD, Color.WHITE, 12);
        returnBtn.addActionListener(e -> dialog.dispose());

        JButton exitBtn = createRusticButton("Leave Table & Quit", BTN_CRIMSON, Color.WHITE, 12);
        exitBtn.addActionListener(e -> {
            dialog.dispose();
            if (refreshTimer != null) {
                refreshTimer.stop();
            }
            peer.stop();
            dispose();
            System.exit(0);
        });

        bottomButtons.add(returnBtn);
        bottomButtons.add(exitBtn);
        root.add(bottomButtons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setVisible(true);
    }

    private ScoringManager resolveScoringManager() {
        try {
            Method m = peer.getClass().getMethod("getScoringManager");
            Object res = m.invoke(peer);
            if (res instanceof ScoringManager) {
                return (ScoringManager) res;
            }
        } catch (Exception ignored) {
        }
        try {
            Field f = peer.getClass().getDeclaredField("scoringManager");
            f.setAccessible(true);
            Object res = f.get(peer);
            if (res instanceof ScoringManager) {
                return (ScoringManager) res;
            }
        } catch (Exception ignored) {
        }
        return null;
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

    // --- Rustic UI Styling Helpers ---
    private JLabel createStatCapsule(String text, Color textColor) {
        JLabel pill = new JLabel(text);
        pill.setOpaque(true);
        pill.setBackground(WOOD_DARKEST);
        pill.setForeground(textColor);
        pill.setFont(new Font("SansSerif", Font.BOLD, 12));
        pill.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(BRONZE_TRIM, 1, true),
                new EmptyBorder(3, 9, 3, 9)
        ));
        return pill;
    }

    private JComponent createVerticalDivider() {
        JPanel div = new JPanel();
        div.setPreferredSize(new Dimension(2, 24));
        div.setBackground(BRONZE_TRIM);
        return div;
    }

    private JScrollPane wrapRusticScrollPane(Component comp) {
        JScrollPane sp = new JScrollPane(comp);
        sp.setBorder(new LineBorder(BRONZE_TRIM, 1));
        return sp;
    }

    private void styleRusticTable(JTable table) {
        table.setRowHeight(29);
        table.setFont(new Font("SansSerif", Font.PLAIN, 12));
        table.setBackground(PARCHMENT_LIGHT);
        table.setForeground(INK_PRIMARY);
        table.setGridColor(PARCHMENT_DARK);
        table.setSelectionBackground(new Color(224, 198, 134));
        table.setSelectionForeground(INK_PRIMARY);

        JTableHeader header = table.getTableHeader();
        header.setUI(new BasicTableHeaderUI());
        header.setReorderingAllowed(false);
        header.setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(
                        tbl, value, isSelected, hasFocus, row, column);
                lbl.setOpaque(true);
                lbl.setBackground(WOOD_MEDIUM);
                lbl.setForeground(GOLD_BRIGHT);
                lbl.setFont(new Font("Serif", Font.BOLD, 12));
                lbl.setHorizontalAlignment(column == 0 ? SwingConstants.LEFT : SwingConstants.CENTER);
                lbl.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 1, BRONZE_TRIM),
                        new EmptyBorder(4, 6, 4, 6)
                ));
                return lbl;
            }
        });
    }

    /**
     * Custom-painted rustic button that keeps its rich color fill on Windows,
     * macOS, and Linux instead of being overridden by the OS Look & Feel.
     */
    private JButton createRusticButton(String text, Color bg, Color fg, int fontSize) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                Color base = isEnabled() ? bg : BTN_IRON;
                Color top = getModel().isPressed()
                        ? base.darker()
                        : (getModel().isRollover() ? base.brighter() : base);
                Color bot = base.darker();

                GradientPaint gp = new GradientPaint(0, 0, top, 0, getHeight(), bot);
                g2.setPaint(gp);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);

                g2.setStroke(new BasicStroke(1.4f));
                g2.setColor(GOLD_BRIGHT);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
                g2.dispose();

                super.paintComponent(g);
            }
        };
        btn.setFont(new Font("SansSerif", Font.BOLD, fontSize));
        btn.setForeground(fg);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setBorder(new EmptyBorder(6, 13, 6, 13));
        return btn;
    }

    private JButton createBigActionButton(String title, String subtitle, Color baseColor) {
        JButton btn = new JButton("<html><center><font size='4'><b>" + title
                + "</b></font><br><font size='2' color='#F5ECD8'>" + subtitle + "</font></center></html>") {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color top = getModel().isPressed()
                        ? baseColor.darker()
                        : (getModel().isRollover() ? baseColor.brighter() : baseColor);
                Color bot = baseColor.darker();
                GradientPaint gp = new GradientPaint(0, 0, top, 0, getHeight(), bot);
                g2.setPaint(gp);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);

                g2.setStroke(new BasicStroke(2f));
                g2.setColor(GOLD_BRIGHT);
                g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 14, 14);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        btn.setForeground(Color.WHITE);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setBorder(new EmptyBorder(8, 10, 8, 10));
        return btn;
    }

    /**
     * Circular rustic medallion avatar displaying the first letter of a
     * player's name.
     */
    private static class PlayerAvatarIcon implements Icon {

        private static final Color[] RUSTIC_PALETTE = {
            new Color(148, 56, 38),
            new Color(38, 104, 68),
            new Color(44, 82, 130),
            new Color(156, 102, 28),
            new Color(108, 48, 124),
            new Color(34, 108, 114),
            new Color(138, 42, 68)
        };

        private final String initial;
        private final Color baseColor;
        private final int size;
        private final boolean highlightGold;
        private final boolean grayscale;

        public PlayerAvatarIcon(String displayName, int size, boolean highlightGold) {
            this(displayName, size, highlightGold, false);
        }

        public PlayerAvatarIcon(String displayName, int size, boolean highlightGold, boolean grayscale) {
            String clean = (displayName == null) ? "" : displayName.replace("(You)", "").trim();
            this.initial = clean.isEmpty() ? "?" : clean.substring(0, 1).toUpperCase();
            int hash = Math.abs(clean.hashCode());
            this.baseColor = grayscale ? new Color(90, 84, 78) : RUSTIC_PALETTE[hash % RUSTIC_PALETTE.length];
            this.size = size;
            this.highlightGold = highlightGold;
            this.grayscale = grayscale;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            g2.setColor(new Color(12, 8, 4, 150));
            g2.fillOval(x + 1, y + 2, size, size);

            RadialGradientPaint rgp = new RadialGradientPaint(
                    new Point2D.Float(x + size * 0.35f, y + size * 0.3f),
                    size * 0.75f,
                    new float[]{0f, 1f},
                    new Color[]{baseColor.brighter(), baseColor.darker()}
            );
            g2.setPaint(rgp);
            g2.fill(new Ellipse2D.Double(x, y, size, size));

            g2.setStroke(new BasicStroke(highlightGold ? 2.4f : 1.6f));
            g2.setColor(highlightGold ? GOLD_BRIGHT : (grayscale ? Color.GRAY : GOLD_ANTIQUE));
            g2.draw(new Ellipse2D.Double(x + 0.5, y + 0.5, size - 1, size - 1));

            g2.setColor(PARCHMENT_LIGHT);
            g2.setFont(new Font("Serif", Font.BOLD, Math.max(12, (int) (size * 0.54))));
            FontMetrics fm = g2.getFontMetrics();
            int textX = x + (size - fm.stringWidth(initial)) / 2;
            int textY = y + ((size - fm.getHeight()) / 2) + fm.getAscent();
            g2.drawString(initial, textX, textY);

            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }
    }

    private static class PlayerCellRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            JLabel label = (JLabel) super.getTableCellRendererComponent(
                    table, value, isSelected, hasFocus, row, column);
            String name = (value == null) ? "?" : String.valueOf(value);
            boolean isYou = name.contains("(You)");
            label.setText(name);
            label.setIcon(new PlayerAvatarIcon(name, 22, isYou));
            label.setIconTextGap(8);
            label.setFont(new Font("SansSerif", Font.BOLD, 12));
            return label;
        }
    }

    private static class RusticCardHandRenderer extends DefaultListCellRenderer {

        @Override
        public Component getListCellRendererComponent(
                JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, value, index, isSelected, cellHasFocus);
            String text = String.valueOf(value);
            Color stripe = resolveCardColor(text);

            label.setFont(new Font("SansSerif", isSelected ? Font.BOLD : Font.PLAIN, 12));
            label.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 8, 1, 0, stripe),
                    new EmptyBorder(4, 10, 4, 8)
            ));
            if (!isSelected) {
                label.setBackground(index % 2 == 0 ? PARCHMENT_LIGHT : PARCHMENT_MID);
                label.setForeground(INK_PRIMARY);
            } else {
                label.setBackground(new Color(224, 194, 126));
                label.setForeground(WOOD_DARKEST);
            }
            return label;
        }

        private Color resolveCardColor(String text) {
            String upper = text.toUpperCase();
            if (upper.contains("BROWN")) {
                return new Color(122, 68, 32);
            }
            if (upper.contains("GREY")) {
                return new Color(116, 122, 130);
            }
            if (upper.contains("BLUE")) {
                return new Color(36, 92, 178);
            }
            if (upper.contains("YELLOW")) {
                return new Color(204, 146, 18);
            }
            if (upper.contains("RED")) {
                return new Color(178, 38, 42);
            }
            if (upper.contains("GREEN")) {
                return new Color(30, 128, 72);
            }
            if (upper.contains("PURPLE")) {
                return new Color(118, 52, 176);
            }
            return GOLD_ANTIQUE;
        }
    }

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
                label.setForeground(new Color(28, 118, 66));
            } else if ("DISCONNECTED".equals(status)) {
                label.setForeground(new Color(168, 38, 34));
            } else {
                label.setForeground(new Color(166, 102, 14));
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
                        } else if ("--both-sides".equalsIgnoreCase(args[i])) {
                            bothSides = true;
                        } else if ("--resources".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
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
                    wrapper.setBackground(PARCHMENT_LIGHT);
                    JLabel banner = new JLabel("  \u2655 7 Wonders Duel P2P - Rustic Tabletop Launcher");
                    banner.setOpaque(true);
                    banner.setBackground(WOOD_DARK);
                    banner.setForeground(GOLD_BRIGHT);
                    banner.setFont(new Font("Serif", Font.BOLD, 15));
                    banner.setBorder(new LineBorder(GOLD_ANTIQUE, 1));
                    banner.setPreferredSize(new Dimension(410, 38));
                    wrapper.add(banner, BorderLayout.NORTH);

                    JPanel form = new JPanel(new GridLayout(7, 2, 8, 8));
                    form.setBackground(PARCHMENT_LIGHT);
                    verboseBox.setBackground(PARCHMENT_LIGHT);
                    bothSidesBox.setBackground(PARCHMENT_LIGHT);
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
