import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.text.DefaultEditorKit;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Chat client: login/registration, room sidebar, per-room history with paging.
 * Standalone file — only ChatClient.java is needed on other PCs.
 *
 * Wire protocol: UTF-8 lines, free text base64 encoded.
 */
public final class ChatClient extends JFrame {

    private static final Color BG = new Color(0x0F1116);
    private static final Color PANEL = new Color(0x161A22);
    private static final Color LINE = new Color(0x262C3A);
    private static final Color TEXT = new Color(0xE6EAF2);
    private static final Color MUTED = new Color(0x8B93A3);
    private static final Color ACCENT = new Color(0x2563EB);
    private static final Color GREEN = new Color(0x3ECF8E);
    private static final Color RED = new Color(0xFF6B6B);
    private static final Color GOLD = new Color(0xFDE68A);

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Path SAVE = Path.of(System.getProperty("user.home"), ".javachat_last");

    private final CardLayout cards = new CardLayout();
    private final JPanel root = new JPanel(cards);

    // ------------------------------------------------------------- auth screen
    private final JTextField addrField = new JTextField("127.0.0.1");
    private final JTextField portField = new JTextField("5050");
    private final JTextField userField = new JTextField();
    private final JPasswordField passField = new JPasswordField();
    private final JTextField displayField = new JTextField();
    private final JPanel displayBox = new JPanel();
    private final JLabel displayCaption = caption("TÊN HIỂN THỊ");
    private final JLabel authTitle = new JLabel("ĐĂNG NHẬP");
    private final JLabel authSub = new JLabel("Đăng nhập để vào các phòng chat.");
    private final JLabel authError = new JLabel(" ");
    private final Round authBtn = new Round("Đăng nhập", ACCENT);
    private final JButton switchBtn = link("Chưa có tài khoản? Đăng ký");
    private boolean registerMode;

    // ------------------------------------------------------------- chat screen
    private final Transcript transcript = new Transcript();
    private final JScrollPane scroll = new JScrollPane(transcript);
    private final DefaultListModel<RosterUser> rosterModel = new DefaultListModel<>();
    private final JList<RosterUser> rosterList = new JList<>(rosterModel);
    private final JPanel roomsPanel = new JPanel();
    private JScrollPane roomsScroll;
    private final JLabel meLabel = new JLabel("—");
    private final JLabel meUserLabel = new JLabel(" ");
    private final JLabel roomTitle = new JLabel("Chưa chọn phòng");
    private final JLabel roomMeta = new JLabel("Chọn một phòng ở cột bên trái");
    private final JLabel noticeLabel = new JLabel(" ");
    private final JLabel onlineLabel = new JLabel("0 người online");
    private final JLabel typingLabel = new JLabel(" ");
    private final JTextArea input = new JTextArea();
    private final JScrollPane inputScroll;
    private final Round sendBtn = new Round("Gửi", ACCENT);
    private final Round membersBtn = new Round("Thành viên", new Color(0x2A3140));
    private final Round deleteRoomBtn = new Round("Xoá phòng", new Color(0xB91C1C));
    private final Round leaveBtn = new Round("Rời phòng", new Color(0x2A3140));
    private final Round createRoomBtn = new Round("+ Tạo phòng", new Color(0x2A3140));

    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private int myId;
    private String myUsername = "";
    private String myDisplay = "";
    private boolean authenticated;
    private boolean connecting;
    private boolean authPending;
    private boolean intentionalClose;
    private String authFailure = "";
    private String pendingHost = "";
    private String pendingUser = "";
    private int pendingPort;
    private javax.swing.Timer typingTimer;
    private javax.swing.Timer noticeTimer;
    private long lastTypingSent;
    private String lastTypingName = "";

    private final Map<Integer, RoomItem> rooms = new LinkedHashMap<>();
    private int activeRoomId = -1;
    private String activeRole = "";
    private int activeOwnerId;
    private String activeRoomName = "";
    private boolean activePrivate;
    private boolean initialLoading;
    private boolean historyLoading;
    private boolean historyMore;
    private final List<Transcript.Msg> histBuffer = new ArrayList<>();
    private final List<Transcript.Msg> pendingLive = new ArrayList<>();
    private MembersDialog membersDialog;

    private ChatClient() {
        super("Java Chat");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(980, 620));
        setSize(1160, 740);
        setLocationRelativeTo(null);

        loadLast();
        styleField(addrField);
        styleField(portField);
        styleField(userField);
        styleField(passField);
        styleField(displayField);

        ActionListener enter = e -> doAuth();
        addrField.addActionListener(enter);
        portField.addActionListener(enter);
        userField.addActionListener(enter);
        passField.addActionListener(enter);
        displayField.addActionListener(enter);

        authBtn.addActionListener(e -> doAuth());
        switchBtn.addActionListener(e -> setMode(!registerMode));

        inputScroll = new JScrollPane(input);
        root.setBackground(BG);
        root.add(authCard(), "auth");
        root.add(chatCard(), "chat");
        setContentPane(root);
        setMode(false);
        cards.show(root, "auth");

        scroll.getVerticalScrollBar().addAdjustmentListener(e -> {
            JScrollBar b = scroll.getVerticalScrollBar();
            if (b.getValue() <= 2 && b.getMaximum() > b.getVisibleAmount() + 20) loadOlder();
        });

        transcript.setOnDelete(id -> {
            if (activeRoomId > 0) send("DELMSG " + activeRoomId + " " + id);
        });

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                shutdown();
            }
        });
    }

    // ------------------------------------------------------------ connect UI
    private JComponent authCard() {
        JPanel outer = new JPanel(new GridBagLayout());
        outer.setBackground(BG);

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(PANEL);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), new EmptyBorder(26, 30, 24, 30)));
        card.setMaximumSize(new Dimension(440, 760));

        JLabel title = new JLabel("JAVA CHAT");
        title.setFont(new Font("Segoe UI", Font.BOLD, 28));
        title.setForeground(TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel sub = new JLabel("Nhiều phòng · tài khoản · lịch sử tin nhắn");
        sub.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        sub.setForeground(MUTED);
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);

        authTitle.setFont(new Font("Segoe UI", Font.BOLD, 14));
        authTitle.setForeground(TEXT);
        authTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        authSub.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        authSub.setForeground(MUTED);
        authSub.setAlignmentX(Component.LEFT_ALIGNMENT);

        displayBox.setOpaque(false);
        displayBox.setLayout(new BoxLayout(displayBox, BoxLayout.Y_AXIS));
        displayBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        displayCaption.setAlignmentX(Component.LEFT_ALIGNMENT);
        displayField.setAlignmentX(Component.LEFT_ALIGNMENT);
        displayBox.add(displayCaption);
        displayBox.add(Box.createVerticalStrut(5));
        displayBox.add(displayField);
        displayBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 62));

        JPanel serverRow = new JPanel(new BorderLayout(8, 0));
        serverRow.setOpaque(false);
        serverRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        serverRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        serverRow.add(addrField, BorderLayout.CENTER);
        JPanel portWrap = new JPanel(new BorderLayout(5, 0));
        portWrap.setOpaque(false);
        JLabel portCap = caption("CỔNG");
        portWrap.add(portCap, BorderLayout.WEST);
        styleField(portField);
        portField.setPreferredSize(new Dimension(92, 38));
        portField.setMaximumSize(new Dimension(92, 38));
        portWrap.add(portField, BorderLayout.CENTER);
        serverRow.add(portWrap, BorderLayout.EAST);

        authError.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        authError.setForeground(RED);
        authError.setAlignmentX(Component.LEFT_ALIGNMENT);
        authError.setPreferredSize(new Dimension(380, 18));

        authBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        authBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        authBtn.setPreferredSize(new Dimension(380, 42));

        switchBtn.setAlignmentX(Component.CENTER_ALIGNMENT);

        JTextArea hint = new JTextArea(
                "Mở ChatServer trên một máy, rồi nhập địa chỉ IP hiện trên cửa sổ đó "
                + "(ví dụ 192.168.1.42). Lần đầu hãy bấm Đăng ký để tạo tài khoản.");
        hint.setEditable(false);
        hint.setOpaque(false);
        hint.setFocusable(false);
        hint.setLineWrap(true);
        hint.setWrapStyleWord(true);
        hint.setForeground(MUTED);
        hint.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        hint.setBorder(null);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        hint.setPreferredSize(new Dimension(380, 46));
        hint.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

        card.add(title);
        card.add(Box.createVerticalStrut(3));
        card.add(sub);
        card.add(Box.createVerticalStrut(20));
        card.add(authTitle);
        card.add(Box.createVerticalStrut(3));
        card.add(authSub);
        card.add(Box.createVerticalStrut(16));
        card.add(caption("TÊN ĐĂNG NHẬP"));
        card.add(Box.createVerticalStrut(5));
        card.add(userField);
        card.add(Box.createVerticalStrut(12));
        card.add(caption("MẬT KHẨU"));
        card.add(Box.createVerticalStrut(5));
        card.add(passField);
        card.add(Box.createVerticalStrut(12));
        card.add(displayBox);
        card.add(Box.createVerticalStrut(12));
        card.add(caption("MÁY CHỦ"));
        card.add(Box.createVerticalStrut(5));
        card.add(serverRow);
        card.add(Box.createVerticalStrut(14));
        card.add(authError);
        card.add(Box.createVerticalStrut(6));
        card.add(authBtn);
        card.add(Box.createVerticalStrut(8));
        card.add(switchBtn);
        card.add(Box.createVerticalStrut(14));
        card.add(hint);

        outer.add(card);
        return outer;
    }

    private void setMode(boolean register) {
        registerMode = register;
        authTitle.setText(register ? "TẠO TÀI KHOẢN" : "ĐĂNG NHẬP");
        authSub.setText(register ? "Tài khoản mới dùng được ngay, không cần xác minh."
                : "Đăng nhập để vào các phòng chat.");
        authBtn.setText(register ? "Tạo tài khoản" : "Đăng nhập");
        switchBtn.setText(register ? "Đã có tài khoản? Đăng nhập" : "Chưa có tài khoản? Đăng ký");
        displayBox.setVisible(register);
        authError.setText(" ");
        revalidate();
        repaint();
    }

    // ------------------------------------------------------------ auth network
    private void doAuth() {
        if (connecting) return;
        String host = addrField.getText().trim();
        String user = userField.getText().trim();
        String pass = new String(passField.getPassword());
        String display = displayField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
            if (port < 1 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            authError.setText("Cổng phải là số từ 1 đến 65535.");
            return;
        }
        if (user.isEmpty()) {
            authError.setText("Hãy nhập tên đăng nhập.");
            return;
        }
        if (pass.isEmpty()) {
            authError.setText("Hãy nhập mật khẩu.");
            return;
        }
        if (registerMode && display.isEmpty()) {
            authError.setText("Hãy nhập tên hiển thị.");
            return;
        }
        if (host.isEmpty()) {
            authError.setText("Hãy nhập địa chỉ IP của server.");
            return;
        }

        final boolean reg = registerMode;
        final String fHost = host;
        final String fUser = user;
        final String fPass = pass;
        final String fDisplay = display;
        final int fPort = port;
        authError.setText("Đang kết nối tới " + host + ":" + port + " …");
        connecting = true;
        authPending = true;
        authFailure = "";
        authBtn.setEnabled(false);
        switchBtn.setEnabled(false);
        pendingHost = host;
        pendingPort = port;
        pendingUser = user;

        new Thread(() -> {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(fHost, fPort), 5000);
                s.setTcpNoDelay(true);
                BufferedReader bin = new BufferedReader(
                        new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter bout = new PrintWriter(
                        new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                SwingUtilities.invokeLater(() -> {
                    socket = s;
                    in = bin;
                    out = bout;
                    startReader();
                    if (reg) {
                        send("REGISTER " + enc(fUser) + " " + enc(fDisplay) + " " + enc(fPass));
                    } else {
                        send("LOGIN " + enc(fUser) + " " + enc(fPass));
                    }
                });
            } catch (Exception ex) {
                try { s.close(); } catch (IOException ignored) { }
                SwingUtilities.invokeLater(() -> {
                    connecting = false;
                    authPending = false;
                    authBtn.setEnabled(true);
                    switchBtn.setEnabled(true);
                    authError.setText("Không kết nối được: " + reason(ex));
                });
            }
        }, "connect").start();
    }

    private void startReader() {
        final BufferedReader reader = in;
        Thread t = new Thread(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    String l = line;
                    SwingUtilities.invokeLater(() -> handle(l));
                }
            } catch (IOException ignored) {
            }
            SwingUtilities.invokeLater(this::onDisconnected);
        }, "reader");
        t.setDaemon(true);
        t.start();
    }

    private void onDisconnected() {
        if (socket == null) return;
        boolean wasIntentional = intentionalClose;
        intentionalClose = false;
        closeSocket();
        connecting = false;
        authPending = false;
        authBtn.setEnabled(true);
        switchBtn.setEnabled(true);
        if (wasIntentional) return;
        if (authenticated) {
            authenticated = false;
            resetChat();
            cards.show(root, "auth");
            authError.setText("Mất kết nối tới server. Hãy kiểm tra server còn chạy không.");
        } else {
            authError.setText(authFailure.isEmpty()
                    ? "Không kết nối được tới server." : authFailure);
        }
    }

    private void closeSocket() {
        out = null;
        in = null;
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        socket = null;
    }

    private void shutdown() {
        if (out != null) {
            out.println("QUIT");
            out.flush();
        }
        closeSocket();
    }

    // -------------------------------------------------------------- auth helpers
    private void loadLast() {
        String name = System.getProperty("user.name", "Khách");
        String host = "127.0.0.1";
        String port = "5050";
        String display = name;
        try {
            if (Files.exists(SAVE)) {
                List<String> l = Files.readAllLines(SAVE, StandardCharsets.UTF_8);
                if (l.size() > 0 && !l.get(0).isBlank()) name = l.get(0);
                if (l.size() > 1 && !l.get(1).isBlank()) host = l.get(1);
                if (l.size() > 2 && !l.get(2).isBlank()) port = l.get(2);
                if (l.size() > 3 && !l.get(3).isBlank()) display = l.get(3);
            }
        } catch (Exception ignored) { }
        userField.setText(name);
        displayField.setText(display);
        addrField.setText(host);
        portField.setText(port);
    }

    private void saveLast(String user, String host, String port, String display) {
        try {
            Files.write(SAVE, List.of(user, host, port, display), StandardCharsets.UTF_8);
        } catch (Exception ignored) { }
    }

    private static String reason(Exception ex) {
        if (ex instanceof SocketTimeoutException) return "hết thời gian chờ (sai IP hoặc firewall chặn).";
        if (ex instanceof ConnectException) return "server chưa bật hoặc sai địa chỉ/cổng.";
        if (ex instanceof UnknownHostException) return "không tìm thấy địa chỉ này.";
        String m = ex.getMessage();
        return m == null || m.isBlank() ? ex.getClass().getSimpleName() : m;
    }

    private static void styleField(JTextField f) {
        f.setPreferredSize(new Dimension(380, 38));
        f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        f.setAlignmentX(Component.LEFT_ALIGNMENT);
        f.setBackground(new Color(0x0B0D12));
        f.setForeground(TEXT);
        f.setCaretColor(TEXT);
        f.setSelectionColor(ACCENT);
        f.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        f.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), new EmptyBorder(6, 10, 6, 10)));
    }

    private static JLabel caption(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font("Segoe UI", Font.BOLD, 10));
        l.setForeground(MUTED);
        return l;
    }

    private static JButton link(String text) {
        JButton b = new JButton(text);
        b.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        b.setForeground(new Color(0x7FB0FF));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }

    private static String enc(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        try {
            return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    // --------------------------------------------------------------- chat UI
    private JComponent chatCard() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(BG);
        p.add(sidebar(), BorderLayout.WEST);
        p.add(centerChat(), BorderLayout.CENTER);
        p.add(rosterPanel(), BorderLayout.EAST);
        return p;
    }

    private JComponent sidebar() {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(PANEL);
        p.setPreferredSize(new Dimension(250, 10));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, LINE), new EmptyBorder(14, 14, 14, 14)));

        JPanel userBox = new JPanel();
        userBox.setOpaque(false);
        userBox.setLayout(new BoxLayout(userBox, BoxLayout.Y_AXIS));

        meLabel.setFont(new Font("Segoe UI", Font.BOLD, 15));
        meLabel.setForeground(TEXT);
        meLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        meUserLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        meUserLabel.setForeground(MUTED);
        meUserLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        Round logout = new Round("Đăng xuất", new Color(0x2A3140));
        logout.setPreferredSize(new Dimension(100, 28));
        logout.setMaximumSize(new Dimension(100, 28));
        logout.setAlignmentX(Component.LEFT_ALIGNMENT);
        logout.addActionListener(e -> logout());

        userBox.add(meLabel);
        userBox.add(Box.createVerticalStrut(2));
        userBox.add(meUserLabel);
        userBox.add(Box.createVerticalStrut(8));
        userBox.add(logout);

        roomsPanel.setLayout(new BoxLayout(roomsPanel, BoxLayout.Y_AXIS));
        roomsPanel.setBackground(PANEL);
        roomsPanel.setBorder(new EmptyBorder(2, 0, 2, 0));

        roomsScroll = new JScrollPane(roomsPanel);
        roomsScroll.setBorder(null);
        roomsScroll.getViewport().setBackground(PANEL);
        roomsScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        roomsScroll.getVerticalScrollBar().setUI(new SlimBar());

        createRoomBtn.setPreferredSize(new Dimension(220, 34));
        createRoomBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        createRoomBtn.addActionListener(e -> createRoom());

        p.add(userBox, BorderLayout.NORTH);
        p.add(roomsScroll, BorderLayout.CENTER);
        p.add(createRoomBtn, BorderLayout.SOUTH);
        return p;
    }

    private JComponent centerChat() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(BG);
        p.add(header(), BorderLayout.NORTH);
        p.add(scroll, BorderLayout.CENTER);
        p.add(footer(), BorderLayout.SOUTH);
        return p;
    }

    private JComponent header() {
        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));

        roomTitle.setFont(new Font("Segoe UI", Font.BOLD, 16));
        roomTitle.setForeground(TEXT);
        roomTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        roomMeta.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        roomMeta.setForeground(MUTED);
        roomMeta.setAlignmentX(Component.LEFT_ALIGNMENT);

        noticeLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        noticeLabel.setForeground(RED);
        noticeLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        left.add(roomTitle);
        left.add(Box.createVerticalStrut(2));
        left.add(roomMeta);
        left.add(Box.createVerticalStrut(2));
        left.add(noticeLabel);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        onlineLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        onlineLabel.setForeground(MUTED);

        membersBtn.setPreferredSize(new Dimension(110, 32));
        membersBtn.addActionListener(e -> openMembers());
        membersBtn.setVisible(false);

        leaveBtn.setPreferredSize(new Dimension(100, 32));
        leaveBtn.addActionListener(e -> leaveRoom());
        leaveBtn.setVisible(false);

        deleteRoomBtn.setPreferredSize(new Dimension(110, 32));
        deleteRoomBtn.addActionListener(e -> deleteRoom());
        deleteRoomBtn.setVisible(false);

        right.add(onlineLabel);
        right.add(membersBtn);
        right.add(deleteRoomBtn);
        right.add(leaveBtn);

        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setBackground(PANEL);
        p.setPreferredSize(new Dimension(10, 66));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, LINE),
                new EmptyBorder(10, 16, 8, 16)));
        p.add(left, BorderLayout.WEST);
        p.add(right, BorderLayout.EAST);
        return p;
    }

    private JComponent rosterPanel() {
        JLabel title = new JLabel("TRONG PHÒNG");
        title.setFont(new Font("Segoe UI", Font.BOLD, 10));
        title.setForeground(MUTED);

        rosterList.setBackground(PANEL);
        rosterList.setFixedCellHeight(30);
        rosterList.setSelectionBackground(PANEL);
        rosterList.setBorder(null);
        rosterList.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean sel, boolean focus) {
                JLabel l = (JLabel) super.getListCellRendererComponent(list, value, index, false, false);
                RosterUser u = (RosterUser) value;
                boolean me = u.id == myId;
                boolean owner = u.id == activeOwnerId;
                String dot = me ? "#7FB0FF" : "#3ECF8E";
                String text = "<html><font color='" + dot + "'>●</font>&nbsp; " + escape(u.display);
                if (owner) text += " <font color='" + hex(GOLD) + "'>chủ</font>";
                if (me) text += " <font color='#6B7484'>(bạn)</font>";
                text += "</html>";
                l.setText(text);
                l.setOpaque(false);
                l.setForeground(me ? new Color(0xBFD6FF) : TEXT);
                l.setBorder(new EmptyBorder(4, 2, 4, 2));
                l.setFont(new Font("Segoe UI", me ? Font.BOLD : Font.PLAIN, 13));
                return l;
            }
        });

        JScrollPane sc = new JScrollPane(rosterList);
        sc.setBorder(null);
        sc.getViewport().setBackground(PANEL);
        sc.getVerticalScrollBar().setUI(new SlimBar());

        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setBackground(PANEL);
        p.setPreferredSize(new Dimension(210, 10));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 0, LINE), new EmptyBorder(16, 14, 16, 14)));
        p.add(title, BorderLayout.NORTH);
        p.add(sc, BorderLayout.CENTER);
        return p;
    }

    private JComponent footer() {
        typingLabel.setFont(new Font("Segoe UI", Font.ITALIC, 12));
        typingLabel.setForeground(MUTED);
        typingLabel.setBorder(new EmptyBorder(0, 2, 3, 0));

        input.setBackground(new Color(0x0B0D12));
        input.setForeground(TEXT);
        input.setCaretColor(TEXT);
        input.setSelectionColor(ACCENT);
        input.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        input.setBorder(new EmptyBorder(9, 10, 9, 10));
        input.setLineWrap(true);
        input.setWrapStyleWord(true);
        input.setEnabled(false);

        inputScroll.setBorder(BorderFactory.createLineBorder(LINE));
        inputScroll.setPreferredSize(new Dimension(10, 42));
        inputScroll.getViewport().setBackground(new Color(0x0B0D12));
        inputScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        inputScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        inputScroll.getVerticalScrollBar().setUI(new SlimBar());

        input.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "send-message");
        input.getActionMap().put("send-message", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                sendCurrent();
            }
        });
        input.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"), DefaultEditorKit.insertBreakAction);

        sendBtn.setPreferredSize(new Dimension(84, 42));
        sendBtn.addActionListener(e -> sendCurrent());
        sendBtn.setEnabled(false);

        input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { typingPing(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { typingPing(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { }
        });

        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.add(inputScroll, BorderLayout.CENTER);
        row.add(sendBtn, BorderLayout.EAST);

        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setBackground(PANEL);
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, LINE), new EmptyBorder(8, 16, 12, 16)));
        p.add(typingLabel, BorderLayout.NORTH);
        p.add(row, BorderLayout.CENTER);
        return p;
    }

    private void rebuildRooms() {
        roomsPanel.removeAll();

        roomsPanel.add(sectionLabel("PHÒNG CỦA BẠN"));
        List<RoomItem> joined = new ArrayList<>();
        List<RoomItem> publicRooms = new ArrayList<>();
        for (RoomItem r : rooms.values()) {
            if (r.joined) joined.add(r);
            else if (!r.isPrivate) publicRooms.add(r);
        }
        joined.sort(Comparator.comparing(r -> r.name.toLowerCase(Locale.ROOT)));
        publicRooms.sort(Comparator.comparing(r -> r.name.toLowerCase(Locale.ROOT)));

        if (joined.isEmpty()) roomsPanel.add(mutedLabel("Chưa tham gia phòng nào"));
        for (RoomItem r : joined) roomsPanel.add(roomButton(r));

        roomsPanel.add(Box.createVerticalStrut(6));
        roomsPanel.add(sectionLabel("PHÒNG CÔNG KHAI"));
        if (publicRooms.isEmpty()) roomsPanel.add(mutedLabel("Không có phòng công khai"));
        for (RoomItem r : publicRooms) roomsPanel.add(roomButton(r));

        roomsPanel.add(Box.createVerticalStrut(6));
        roomsPanel.revalidate();
        roomsPanel.repaint();
    }

    private JButton roomButton(RoomItem r) {
        String meta = (r.isPrivate ? "Riêng tư" : "Công khai") + " · " + r.memberCount + " thành viên";
        JButton b = new JButton("<html><b>" + escape(r.name)
                + "</b><br><font color='#8B93A3' size='3'>" + meta + "</font></html>");
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        b.setForeground(TEXT);
        b.setBackground(r.id == activeRoomId ? new Color(0x24304A) : PANEL);
        b.setOpaque(true);
        b.setContentAreaFilled(true);
        b.setFocusPainted(false);
        b.setBorder(new EmptyBorder(5, 8, 5, 8));
        b.setPreferredSize(new Dimension(220, 48));
        b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> selectRoom(r.id));
        return b;
    }

    private static JLabel sectionLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font("Segoe UI", Font.BOLD, 10));
        l.setForeground(MUTED);
        l.setBorder(new EmptyBorder(8, 4, 4, 4));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static JLabel mutedLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        l.setForeground(new Color(0x6B7484));
        l.setBorder(new EmptyBorder(2, 6, 4, 4));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private void createRoom() {
        JTextField name = new JTextField();
        styleField(name);
        name.setPreferredSize(new Dimension(320, 36));
        JCheckBox priv = new JCheckBox("Phòng riêng (chỉ người được thêm mới thấy)");
        priv.setOpaque(false);
        priv.setForeground(TEXT);
        priv.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(PANEL);
        JLabel cap = caption("TÊN PHÒNG");
        cap.setAlignmentX(Component.LEFT_ALIGNMENT);
        name.setAlignmentX(Component.LEFT_ALIGNMENT);
        priv.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(cap);
        box.add(Box.createVerticalStrut(5));
        box.add(name);
        box.add(Box.createVerticalStrut(10));
        box.add(priv);

        int ok = JOptionPane.showConfirmDialog(this, box, "Tạo phòng",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        String n = name.getText().trim();
        if (n.isEmpty()) {
            notice("Hãy nhập tên phòng.", RED);
            return;
        }
        if (n.length() > 40) {
            notice("Tên phòng tối đa 40 ký tự.", RED);
            return;
        }
        send("CREATE " + enc(n) + " " + (priv.isSelected() ? 1 : 0));
    }

    private void selectRoom(int id) {
        if (id == activeRoomId) return;
        send("JOIN " + id);
        notice("Đang vào phòng…", MUTED);
    }

    private void openMembers() {
        if (activeRoomId <= 0) return;
        if (membersDialog != null) membersDialog.dispose();
        membersDialog = new MembersDialog(activeRoomId, activeRoomName, "owner".equals(activeRole));
        membersDialog.setVisible(true);
    }

    private void notice(String text, Color color) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> notice(text, color));
            return;
        }
        noticeLabel.setText("<html><font color='" + hex(color) + "'>" + escape(text) + "</font></html>");
        if (noticeTimer != null) noticeTimer.stop();
        noticeTimer = new javax.swing.Timer(6500, e -> noticeLabel.setText(" "));
        noticeTimer.setRepeats(false);
        noticeTimer.start();
    }

    private void send(String line) {
        if (out != null) out.println(line);
    }

    private void sendCurrent() {
        if (out == null || activeRoomId <= 0) return;
        String text = input.getText().replace("\r", "").trim();
        if (text.isEmpty()) return;
        if (text.length() > 2000) text = text.substring(0, 2000);
        send("MSG " + activeRoomId + " " + enc(text));
        send("TYPING " + activeRoomId + " 0");
        input.setText("");
        adjustInputHeight();
        lastTypingSent = 0;
    }

    private void typingPing() {
        if (out == null || activeRoomId <= 0) return;
        long now = System.currentTimeMillis();
        if (!input.getText().isBlank() && now - lastTypingSent > 1200) {
            lastTypingSent = now;
            send("TYPING " + activeRoomId + " 1");
        }
    }

    private void adjustInputHeight() {
        int lines = Math.min(5, Math.max(1, input.getText().split("\n", -1).length));
        int h = 20 * lines + 22;
        if (inputScroll.getPreferredSize().height != h) {
            inputScroll.setPreferredSize(new Dimension(10, h));
            inputScroll.revalidate();
            revalidate();
        }
    }

    private boolean isAtBottom() {
        JScrollBar b = scroll.getVerticalScrollBar();
        return b.getValue() + b.getVisibleAmount() >= b.getMaximum() - 80;
    }

    private void scrollToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar b = scroll.getVerticalScrollBar();
            b.setValue(b.getMaximum());
        });
    }

    private void loadOlder() {
        if (activeRoomId <= 0 || !historyMore || historyLoading || initialLoading || out == null) return;
        long oldest = transcript.minMessageId();
        if (oldest <= 0) {
            historyMore = false;
            return;
        }
        historyLoading = true;
        histBuffer.clear();
        send("HISTORY " + activeRoomId + " " + oldest + " 50");
    }

    // ------------------------------------------------------------- protocol
    private void handle(String line) {
        String[] head = line.split(" ", 2);
        if (head.length == 0) return;
        switch (head[0]) {
            case "WELCOME" -> {
                String[] w = line.split(" ", 4);
                if (w.length < 4) return;
                try {
                    myId = Integer.parseInt(w[1]);
                } catch (NumberFormatException ex) {
                    return;
                }
                myUsername = dec(w[2]);
                myDisplay = dec(w[3]);
                authenticated = true;
                connecting = false;
                authPending = false;
                authFailure = "";
                authBtn.setEnabled(true);
                switchBtn.setEnabled(true);
                meLabel.setText(myDisplay);
                meUserLabel.setText("@" + myUsername);
                saveLast(myUsername, pendingHost, String.valueOf(pendingPort), myDisplay);
                resetChat();
                cards.show(root, "chat");
                input.requestFocusInWindow();
            }
            case "ROOM" -> {
                String[] p = line.split(" ", 9);
                if (p.length < 9) return;
                try {
                    int id = Integer.parseInt(p[1]);
                    String name = dec(p[2]);
                    int ownerId = Integer.parseInt(p[3]);
                    boolean priv = p[4].equals("1");
                    int members = Integer.parseInt(p[5]);
                    boolean joined = p[6].equals("1");
                    String ownerDisplay = dec(p[7]);
                    boolean isDefault = p[8].equals("1");
                    rooms.put(id, new RoomItem(id, name, ownerId, ownerDisplay, priv, members, joined, isDefault));
                } catch (NumberFormatException ignored) { }
            }
            case "ROOMSEND" -> {
                rebuildRooms();
                if (activeRoomId > 0 && !rooms.containsKey(activeRoomId)) clearActiveRoom();
            }
            case "JOINED" -> {
                String[] p = line.split(" ", 6);
                if (p.length < 6) return;
                try {
                    activeRoomId = Integer.parseInt(p[1]);
                    activeOwnerId = Integer.parseInt(p[3]);
                } catch (NumberFormatException ex) {
                    return;
                }
                activeRoomName = dec(p[2]);
                activePrivate = p[4].equals("1");
                activeRole = p[5];
                initialLoading = true;
                historyLoading = false;
                historyMore = false;
                histBuffer.clear();
                pendingLive.clear();
                transcript.clear();
                transcript.setCanDeleteAny("owner".equals(activeRole));
                rosterModel.clear();
                onlineLabel.setText("0 người online");
                roomTitle.setText(activeRoomName);
                RoomItem ri = rooms.get(activeRoomId);
                String owner = ri == null ? "" : ri.ownerDisplay;
                roomMeta.setText((activePrivate ? "Riêng tư" : "Công khai")
                        + (owner.isEmpty() ? "" : " · Chủ phòng: " + owner));
                noticeLabel.setText(" ");
                input.setEnabled(true);
                sendBtn.setEnabled(true);
                membersBtn.setVisible(true);
                leaveBtn.setVisible(true);
                deleteRoomBtn.setVisible("owner".equals(activeRole));
                rebuildRooms();
                input.requestFocusInWindow();
            }
            case "HIST" -> {
                String[] p = line.split(" ", 8);
                if (p.length < 7) return;
                try {
                    if (Integer.parseInt(p[1]) != activeRoomId) return;
                    Transcript.Msg m = parseMsg(p);
                    if (!initialLoading && !historyLoading) transcript.addMessage(m);
                    else histBuffer.add(m);
                } catch (NumberFormatException ignored) { }
            }
            case "MSG" -> {
                String[] p = line.split(" ", 8);
                if (p.length < 7) return;
                try {
                    if (Integer.parseInt(p[1]) != activeRoomId) return;
                    Transcript.Msg m = parseMsg(p);
                    if (initialLoading) {
                        pendingLive.add(m);
                    } else {
                        boolean atBottom = isAtBottom();
                        transcript.addMessage(m);
                        if (atBottom) scrollToBottom();
                    }
                } catch (NumberFormatException ignored) { }
            }
            case "HISTEND" -> {
                String[] p = line.split(" ");
                if (p.length < 4) return;
                int roomId;
                long before;
                try {
                    roomId = Integer.parseInt(p[1]);
                    before = Long.parseLong(p[2]);
                } catch (NumberFormatException ex) {
                    return;
                }
                if (roomId != activeRoomId) return;
                boolean more = p[3].equals("1");
                if (before == 0) {
                    for (Transcript.Msg m : histBuffer) transcript.addMessage(m);
                    histBuffer.clear();
                    for (Transcript.Msg m : pendingLive) transcript.addMessage(m);
                    pendingLive.clear();
                    initialLoading = false;
                    historyMore = more;
                    scrollToBottom();
                } else {
                    int oldH = transcript.contentHeight();
                    int oldVal = scroll.getVerticalScrollBar().getValue();
                    transcript.prepend(new ArrayList<>(histBuffer));
                    histBuffer.clear();
                    historyLoading = false;
                    historyMore = more;
                    int newH = transcript.contentHeight();
                    SwingUtilities.invokeLater(() ->
                            scroll.getVerticalScrollBar().setValue(oldVal + newH - oldH));
                }
            }
            case "ROSTER" -> {
                String[] p = line.split(" ");
                if (p.length < 2) return;
                int roomId;
                try {
                    roomId = Integer.parseInt(p[1]);
                } catch (NumberFormatException ex) {
                    return;
                }
                if (roomId != activeRoomId) return;
                rosterModel.clear();
                for (int i = 2; i + 1 < p.length; i += 2) {
                    try {
                        rosterModel.addElement(new RosterUser(Integer.parseInt(p[i]), dec(p[i + 1])));
                    } catch (NumberFormatException ignored) { }
                }
                onlineLabel.setText(rosterModel.size() + " người online");
            }
            case "TYPING" -> {
                String[] p = line.split(" ", 5);
                if (p.length < 5) return;
                try {
                    if (Integer.parseInt(p[1]) != activeRoomId) return;
                    int uid = Integer.parseInt(p[2]);
                    if (uid == myId) return;
                    String who = dec(p[3]);
                    boolean on = p[4].equals("1");
                    if (on) {
                        lastTypingName = who;
                        typingLabel.setText(who + " đang nhập…");
                        if (typingTimer == null) {
                            typingTimer = new javax.swing.Timer(2600, e -> typingLabel.setText(" "));
                            typingTimer.setRepeats(false);
                        }
                        typingTimer.restart();
                    } else if (who.equals(lastTypingName)) {
                        typingLabel.setText(" ");
                        if (typingTimer != null) typingTimer.stop();
                    }
                } catch (NumberFormatException ignored) { }
            }
            case "SYS" -> {
                String[] p = line.split(" ", 3);
                if (p.length < 3) return;
                try {
                    if (Integer.parseInt(p[1]) == activeRoomId) transcript.addSystem(dec(p[2]));
                } catch (NumberFormatException ignored) { }
            }
            case "MSGDEL" -> {
                String[] p = line.split(" ", 4);
                if (p.length < 3) return;
                try {
                    if (Integer.parseInt(p[1]) == activeRoomId) {
                        transcript.markDeleted(Long.parseLong(p[2]));
                    }
                } catch (NumberFormatException ignored) { }
            }
            case "LEFT" -> {
                String[] p = line.split(" ", 2);
                if (p.length < 2) return;
                try {
                    if (Integer.parseInt(p[1]) == activeRoomId) clearActiveRoom();
                } catch (NumberFormatException ignored) { }
            }
            case "ROOMDEL" -> {
                String[] p = line.split(" ", 3);
                if (p.length < 2) return;
                int roomId;
                try {
                    roomId = Integer.parseInt(p[1]);
                } catch (NumberFormatException ex) {
                    return;
                }
                String by = p.length > 2 ? dec(p[2]) : "ai đó";
                rooms.remove(roomId);
                if (roomId == activeRoomId) {
                    clearActiveRoom();
                    notice("Phòng đã bị xoá bởi " + by + ".", RED);
                    joinDefaultRoom();
                }
                rebuildRooms();
            }
            case "KICKED" -> {
                String[] p = line.split(" ", 3);
                if (p.length < 2) return;
                int roomId;
                try {
                    roomId = Integer.parseInt(p[1]);
                } catch (NumberFormatException ex) {
                    return;
                }
                String reason = p.length > 2 ? dec(p[2]) : "Bạn đã bị mời ra khỏi phòng.";
                if (roomId <= 0) {
                    forceLogout(reason);
                } else {
                    rooms.remove(roomId);
                    if (roomId == activeRoomId) clearActiveRoom();
                    rebuildRooms();
                    notice(reason, RED);
                }
            }
            case "ADDED" -> {
                String[] p = line.split(" ", 4);
                if (p.length < 3) return;
                String name = dec(p[2]);
                String by = p.length > 3 ? dec(p[3]) : "chủ phòng";
                notice("Bạn được " + by + " thêm vào phòng “" + name + "”.", GREEN);
            }
            case "MEMBER" -> {
                String[] p = line.split(" ", 6);
                if (p.length < 6) return;
                try {
                    int roomId = Integer.parseInt(p[1]);
                    if (membersDialog != null && membersDialog.roomId == roomId) {
                        membersDialog.addMember(new MemberItem(Integer.parseInt(p[2]),
                                dec(p[3]), dec(p[4]), p[5]));
                    }
                } catch (NumberFormatException ignored) { }
            }
            case "BAN" -> {
                String[] p = line.split(" ", 5);
                if (p.length < 5) return;
                try {
                    int roomId = Integer.parseInt(p[1]);
                    if (membersDialog != null && membersDialog.roomId == roomId) {
                        membersDialog.addBan(new MemberItem(Integer.parseInt(p[2]),
                                dec(p[3]), dec(p[4]), ""));
                    }
                } catch (NumberFormatException ignored) { }
            }
            case "MEMBERSEND" -> {
                String[] p = line.split(" ", 2);
                if (p.length < 2) return;
                try {
                    int roomId = Integer.parseInt(p[1]);
                    if (membersDialog != null && membersDialog.roomId == roomId) membersDialog.done();
                } catch (NumberFormatException ignored) { }
            }
            case "ERR" -> {
                String[] p = line.split(" ", 3);
                String msg = p.length > 2 ? dec(p[2]) : "Lỗi không xác định.";
                if (!authenticated) {
                    authFailure = msg;
                    authError.setText(msg);
                    closeSocket();
                    connecting = false;
                    authPending = false;
                    authBtn.setEnabled(true);
                    switchBtn.setEnabled(true);
                } else {
                    notice(msg, RED);
                }
            }
            default -> { }
        }
    }

    private Transcript.Msg parseMsg(String[] p) {
        long id = Long.parseLong(p[2]);
        int uid = Integer.parseInt(p[3]);
        String from = dec(p[4]);
        long ts = Long.parseLong(p[5]);
        boolean deleted = p[6].equals("1");
        String body = p.length > 7 ? dec(p[7]) : "";
        return new Transcript.Msg(id, from, body, ts, uid == myId, deleted);
    }

    // -------------------------------------------------------------- lifecycle
    private void resetChat() {
        rooms.clear();
        clearActiveRoom();
        rosterModel.clear();
        onlineLabel.setText("0 người online");
        transcript.clear();
        typingLabel.setText(" ");
    }

    private void clearActiveRoom() {
        activeRoomId = -1;
        activeRole = "";
        activeOwnerId = 0;
        activeRoomName = "";
        activePrivate = false;
        initialLoading = false;
        historyLoading = false;
        historyMore = false;
        histBuffer.clear();
        pendingLive.clear();
        transcript.clear();
        transcript.setCanDeleteAny(false);
        rosterModel.clear();
        onlineLabel.setText("0 người online");
        roomTitle.setText("Chưa chọn phòng");
        roomMeta.setText("Chọn một phòng ở cột bên trái");
        noticeLabel.setText(" ");
        input.setEnabled(false);
        sendBtn.setEnabled(false);
        membersBtn.setVisible(false);
        leaveBtn.setVisible(false);
        deleteRoomBtn.setVisible(false);
        typingLabel.setText(" ");
        if (membersDialog != null) {
            membersDialog.dispose();
            membersDialog = null;
        }
        rebuildRooms();
    }

    private void leaveRoom() {
        if (activeRoomId > 0) send("LEAVE " + activeRoomId);
        clearActiveRoom();
    }

    private void deleteRoom() {
        if (activeRoomId <= 0 || !"owner".equals(activeRole)) return;
        int ok = JOptionPane.showConfirmDialog(this,
                "Xoá phòng “" + activeRoomName + "”?\n"
                + "Mọi người sẽ ra khỏi phòng và tin nhắn sẽ bị ẩn.",
                "Xoá phòng", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (ok != JOptionPane.YES_OPTION) return;
        send("DELROOM " + activeRoomId);
    }

    private void joinDefaultRoom() {
        for (RoomItem r : rooms.values()) {
            if (r.isDefault && !r.isPrivate) {
                send("JOIN " + r.id);
                return;
            }
        }
    }

    private void logout() {
        if (out != null) {
            out.println("QUIT");
            out.flush();
        }
        authenticated = false;
        closeSocket();
        resetChat();
        cards.show(root, "auth");
        authError.setText(" ");
        authBtn.setEnabled(true);
        switchBtn.setEnabled(true);
    }

    private void forceLogout(String reason) {
        authenticated = false;
        closeSocket();
        resetChat();
        cards.show(root, "auth");
        authError.setText(reason);
        authBtn.setEnabled(true);
        switchBtn.setEnabled(true);
    }

    // -------------------------------------------------------------- members
    private final class MembersDialog extends JDialog {
        final int roomId;
        final boolean owner;
        final DefaultListModel<MemberItem> memberModel = new DefaultListModel<>();
        final DefaultListModel<MemberItem> banModel = new DefaultListModel<>();
        final JList<MemberItem> memberList = new JList<>(memberModel);
        final JList<MemberItem> banList = new JList<>(banModel);
        final List<MemberItem> pendingMembers = new ArrayList<>();
        final List<MemberItem> pendingBans = new ArrayList<>();
        JTextField addField;

        MembersDialog(int roomId, String roomName, boolean owner) {
            super(ChatClient.this, "Thành viên · " + roomName, false);
            this.roomId = roomId;
            this.owner = owner;
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);
            setSize(540, 600);
            setLocationRelativeTo(ChatClient.this);
            getContentPane().setBackground(PANEL);

            memberList.setBackground(new Color(0x0F1116));
            memberList.setForeground(TEXT);
            memberList.setFixedCellHeight(32);
            memberList.setSelectionBackground(new Color(0x24304A));
            memberList.setSelectionForeground(TEXT);
            memberList.setCellRenderer(memberRenderer());

            banList.setBackground(new Color(0x0F1116));
            banList.setForeground(TEXT);
            banList.setFixedCellHeight(30);
            banList.setSelectionBackground(new Color(0x24304A));
            banList.setSelectionForeground(TEXT);
            banList.setCellRenderer(memberRenderer());

            JPanel content = new JPanel();
            content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
            content.setBackground(PANEL);
            content.setBorder(new EmptyBorder(12, 12, 12, 12));

            content.add(titleLabel("THÀNH VIÊN"));
            content.add(listScroll(memberList, 250));

            JPanel memberButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            memberButtons.setOpaque(false);
            memberButtons.setAlignmentX(Component.LEFT_ALIGNMENT);
            if (owner) {
                Round kick = new Round("Mời ra", new Color(0x2A3140));
                kick.setPreferredSize(new Dimension(90, 30));
                kick.addActionListener(e -> kickSelected(false));
                Round ban = new Round("Cấm", new Color(0xB91C1C));
                ban.setPreferredSize(new Dimension(70, 30));
                ban.addActionListener(e -> kickSelected(true));
                memberButtons.add(kick);
                memberButtons.add(ban);
            }
            content.add(memberButtons);

            if (owner) {
                content.add(titleLabel("THÊM THÀNH VIÊN"));
                JPanel addRow = new JPanel(new BorderLayout(8, 0));
                addRow.setOpaque(false);
                addRow.setAlignmentX(Component.LEFT_ALIGNMENT);
                addRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
                addField = new JTextField();
                styleField(addField);
                addField.setPreferredSize(new Dimension(10, 34));
                addField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
                Round addBtn = new Round("Thêm", ACCENT);
                addBtn.setPreferredSize(new Dimension(80, 34));
                addBtn.addActionListener(e -> addUser());
                addRow.add(addField, BorderLayout.CENTER);
                addRow.add(addBtn, BorderLayout.EAST);
                content.add(addRow);

                content.add(titleLabel("ĐANG BỊ CẤM"));
                content.add(listScroll(banList, 110));
                JPanel banButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
                banButtons.setOpaque(false);
                banButtons.setAlignmentX(Component.LEFT_ALIGNMENT);
                Round unban = new Round("Bỏ cấm", new Color(0x2A3140));
                unban.setPreferredSize(new Dimension(90, 30));
                unban.addActionListener(e -> unbanSelected());
                banButtons.add(unban);
                content.add(banButtons);
            }

            getContentPane().add(content);
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent e) {
                    if (membersDialog == MembersDialog.this) membersDialog = null;
                }
            });
            send("MEMBERS " + roomId);
        }

        private JScrollPane listScroll(JList<?> list, int height) {
            JScrollPane sc = new JScrollPane(list);
            sc.setBorder(BorderFactory.createLineBorder(LINE));
            sc.getViewport().setBackground(new Color(0x0F1116));
            sc.getVerticalScrollBar().setUI(new SlimBar());
            sc.setPreferredSize(new Dimension(10, height));
            sc.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
            sc.setAlignmentX(Component.LEFT_ALIGNMENT);
            return sc;
        }

        private JLabel titleLabel(String text) {
            JLabel l = new JLabel(text);
            l.setFont(new Font("Segoe UI", Font.BOLD, 10));
            l.setForeground(MUTED);
            l.setBorder(new EmptyBorder(8, 0, 4, 0));
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            return l;
        }

        private DefaultListCellRenderer memberRenderer() {
            return new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(
                        JList<?> list, Object value, int index, boolean sel, boolean focus) {
                    JLabel l = (JLabel) super.getListCellRendererComponent(list, value, index, false, false);
                    MemberItem m = (MemberItem) value;
                    String text = "<html><b>" + escape(m.display) + "</b> <font color='#8B93A3'>@"
                            + escape(m.username) + "</font>";
                    if ("owner".equals(m.role)) text += " <font color='" + hex(GOLD) + "'>chủ phòng</font>";
                    if (m.id == myId) text += " <font color='#6B7484'>(bạn)</font>";
                    text += "</html>";
                    l.setText(text);
                    l.setOpaque(false);
                    l.setForeground(TEXT);
                    l.setBorder(new EmptyBorder(3, 6, 3, 6));
                    l.setFont(new Font("Segoe UI", Font.PLAIN, 12));
                    return l;
                }
            };
        }

        void addMember(MemberItem m) {
            pendingMembers.add(m);
        }

        void addBan(MemberItem m) {
            pendingBans.add(m);
        }

        void done() {
            memberModel.clear();
            for (MemberItem m : pendingMembers) memberModel.addElement(m);
            pendingMembers.clear();
            banModel.clear();
            for (MemberItem m : pendingBans) banModel.addElement(m);
            pendingBans.clear();
        }

        private void addUser() {
            if (addField == null) return;
            String u = addField.getText().trim();
            if (u.isEmpty()) return;
            send("ADD " + roomId + " " + enc(u));
            addField.setText("");
        }

        private void kickSelected(boolean ban) {
            MemberItem m = memberList.getSelectedValue();
            if (m == null) return;
            if (m.id == myId) {
                JOptionPane.showMessageDialog(this, "Không thể tự mời mình ra khỏi phòng.");
                return;
            }
            String action = ban ? "cấm" : "mời ra";
            if (JOptionPane.showConfirmDialog(this,
                    "Bạn muốn " + action + " “" + m.display + "” khỏi phòng?",
                    "Xác nhận", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            send("KICK " + roomId + " " + m.id + " " + (ban ? 1 : 0));
        }

        private void unbanSelected() {
            MemberItem m = banList.getSelectedValue();
            if (m == null) return;
            send("UNBAN " + roomId + " " + m.id);
        }
    }

    // ------------------------------------------------------------------ DTOs
    private static final class RosterUser {
        final int id;
        final String display;

        RosterUser(int id, String display) {
            this.id = id;
            this.display = display;
        }

        @Override public String toString() {
            return display;
        }
    }

    private static final class RoomItem {
        final int id;
        final String name;
        final int ownerId;
        final String ownerDisplay;
        final boolean isPrivate;
        final int memberCount;
        final boolean joined;
        final boolean isDefault;

        RoomItem(int id, String name, int ownerId, String ownerDisplay, boolean isPrivate,
                 int memberCount, boolean joined, boolean isDefault) {
            this.id = id;
            this.name = name;
            this.ownerId = ownerId;
            this.ownerDisplay = ownerDisplay;
            this.isPrivate = isPrivate;
            this.memberCount = memberCount;
            this.joined = joined;
            this.isDefault = isDefault;
        }
    }

    private static final class MemberItem {
        final int id;
        final String username;
        final String display;
        final String role;

        MemberItem(int id, String username, String display, String role) {
            this.id = id;
            this.username = username;
            this.display = display;
            this.role = role;
        }

        @Override public String toString() {
            return display;
        }
    }

    private static String hex(Color c) {
        return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }

    // ------------------------------------------------------------- transcript
    static final class Transcript extends JPanel {

        private static final Color BUBBLE_OTHER = new Color(0x1B2130);
        private static final Color BUBBLE_MINE = new Color(0x2D6BE0);
        private static final Color BORDER = new Color(0x2A3242);
        private static final Color SYS = new Color(0x7C8598);
        private static final int[] NAMES = {
                0x6EE7B7, 0xF0ABFC, 0xFDE68A, 0x93C5FD,
                0xFCA5A5, 0xA5B4FC, 0x7DD3FC, 0xFDBA74
        };
        private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
        private static final DateTimeFormatter DATE_HM = DateTimeFormatter.ofPattern("dd/MM HH:mm");
        private static final int PAD = 18;

        static final class Msg {
            final long id;
            final String from;
            final String text;
            final long ts;
            final boolean mine;
            final boolean deleted;

            Msg(long id, String from, String text, long ts, boolean mine, boolean deleted) {
                this.id = id;
                this.from = from;
                this.text = text;
                this.ts = ts;
                this.mine = mine;
                this.deleted = deleted;
            }
        }

        private static final class Entry {
            final long id;
            final int kind;          // 0 message, 1 system
            final String from;
            final String text;
            final long ts;
            final boolean mine;
            boolean deleted;

            Entry(int kind, long id, String from, String text, long ts, boolean mine, boolean deleted) {
                this.kind = kind;
                this.id = id;
                this.from = from;
                this.text = text;
                this.ts = ts;
                this.mine = mine;
                this.deleted = deleted;
            }
        }

        private static final class Block {
            Entry e;
            int y;
            int h;
            int bw;
            int bh;
            List<String> lines = Collections.emptyList();
        }

        private final List<Entry> entries = new ArrayList<>();
        private final List<Block> blocks = new ArrayList<>();
        private final Set<Long> seen = new HashSet<>();
        private int laidOutWidth = -1;
        private int contentHeight = 0;
        private boolean canDeleteAny;
        private Consumer<Long> onDelete;

        private final Font nameFont = new Font("Segoe UI", Font.BOLD, 12);
        private final Font timeFont = new Font("Segoe UI", Font.PLAIN, 11);
        private final Font msgFont = new Font("Segoe UI", Font.PLAIN, 14);
        private final Font sysFont = new Font("Segoe UI", Font.ITALIC, 12);
        private final Font avatarFont = new Font("Segoe UI", Font.BOLD, 13);

        Transcript() {
            setOpaque(true);
            setBackground(BG);
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { maybePopup(e); }
                @Override public void mouseReleased(MouseEvent e) { maybePopup(e); }
            });
        }

        void setCanDeleteAny(boolean value) {
            canDeleteAny = value;
        }

        void setOnDelete(Consumer<Long> callback) {
            onDelete = callback;
        }

        void clear() {
            entries.clear();
            blocks.clear();
            seen.clear();
            laidOutWidth = -1;
            contentHeight = 0;
            revalidate();
            repaint();
        }

        void addMessage(Msg m) {
            if (m.id > 0 && !seen.add(m.id)) {
                if (m.deleted) markDeleted(m.id);
                return;
            }
            entries.add(new Entry(0, m.id, m.from, m.text, m.ts, m.mine, m.deleted));
            invalidateLayout();
        }

        void prepend(List<Msg> msgs) {
            List<Entry> add = new ArrayList<>();
            for (Msg m : msgs) {
                if (m.id > 0 && !seen.add(m.id)) continue;
                add.add(new Entry(0, m.id, m.from, m.text, m.ts, m.mine, m.deleted));
            }
            if (add.isEmpty()) return;
            entries.addAll(0, add);
            invalidateLayout();
        }

        void addSystem(String text) {
            entries.add(new Entry(1, 0, null, text, 0, false, false));
            invalidateLayout();
        }

        void markDeleted(long id) {
            for (Entry e : entries) {
                if (e.kind == 0 && e.id == id) {
                    e.deleted = true;
                    invalidateLayout();
                    return;
                }
            }
        }

        long minMessageId() {
            long min = Long.MAX_VALUE;
            for (Entry e : entries) {
                if (e.kind == 0 && e.id > 0) min = Math.min(min, e.id);
            }
            return min == Long.MAX_VALUE ? 0 : min;
        }

        int contentHeight() {
            int w = getParent() != null ? getParent().getWidth() : getWidth();
            if (w <= 0) w = 700;
            ensureLayout(w);
            return contentHeight;
        }

        private void invalidateLayout() {
            laidOutWidth = -1;
            revalidate();
            repaint();
        }

        @Override public Dimension getPreferredSize() {
            int w = getParent() != null ? getParent().getWidth() : getWidth();
            if (w <= 0) w = 700;
            ensureLayout(w);
            return new Dimension(w, Math.max(1, contentHeight));
        }

        private void ensureLayout(int width) {
            if (width == laidOutWidth) return;
            laidOutWidth = width;
            blocks.clear();

            FontMetrics fm = getFontMetrics(msgFont);
            FontMetrics sfm = getFontMetrics(sysFont);
            int maxBubble = Math.min((int) (width * 0.70), 560);
            int y = PAD;

            for (Entry e : entries) {
                Block b = new Block();
                b.e = e;
                if (e.kind == 1) {
                    b.lines = wrap(e.text, sfm, Math.max(120, width - 2 * PAD));
                    b.h = b.lines.size() * sfm.getHeight() + 18;
                    b.y = y;
                    y += b.h;
                } else if (e.deleted) {
                    b.lines = wrap("Tin nhắn đã bị xoá", sfm, Math.max(120, width - 2 * PAD));
                    b.h = b.lines.size() * sfm.getHeight() + 18;
                    b.y = y;
                    y += b.h;
                } else {
                    int textW = Math.max(60, maxBubble - 24);
                    b.lines = wrap(e.text, fm, textW);
                    int widest = 0;
                    for (String s : b.lines) widest = Math.max(widest, fm.stringWidth(s));
                    b.bw = Math.min(maxBubble, widest + 24);
                    b.bh = b.lines.size() * fm.getHeight() + 18;
                    b.y = y;
                    b.h = 15 + b.bh + 12;
                    y += b.h;
                }
                blocks.add(b);
            }
            contentHeight = y + PAD;
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(BG);
            g.fillRect(0, 0, getWidth(), getHeight());

            int w = getWidth();
            if (w <= 0) {
                g.dispose();
                return;
            }
            ensureLayout(w);

            if (entries.isEmpty()) {
                g.setFont(sysFont);
                g.setColor(MUTED);
                String t = "Chưa có tin nhắn — hãy chọn phòng và gửi lời chào!";
                g.drawString(t, (w - g.getFontMetrics().stringWidth(t)) / 2, 70);
            }

            for (Block b : blocks) {
                if (b.y > getHeight() + 80 || b.y + b.h < -80) continue;
                paintBlock(g, b, w);
            }
            g.dispose();
        }

        private void paintBlock(Graphics2D g, Block b, int w) {
            Entry e = b.e;

            if (e.kind == 1) {
                g.setFont(sysFont);
                g.setColor(SYS);
                FontMetrics fm = g.getFontMetrics();
                int ty = b.y + 4 + fm.getAscent();
                for (String ln : b.lines) {
                    g.drawString(ln, (w - fm.stringWidth(ln)) / 2, ty);
                    ty += fm.getHeight();
                }
                return;
            }

            if (e.deleted) {
                g.setFont(sysFont);
                g.setColor(MUTED);
                FontMetrics fm = g.getFontMetrics();
                int ty = b.y + 4 + fm.getAscent();
                for (String ln : b.lines) {
                    g.drawString(ln, (w - fm.stringWidth(ln)) / 2, ty);
                    ty += fm.getHeight();
                }
                return;
            }

            int metaY = b.y + 11;
            if (e.mine) {
                g.setFont(timeFont);
                g.setColor(MUTED);
                String t = time(e.ts);
                g.drawString(t, w - PAD - g.getFontMetrics().stringWidth(t), metaY);
            } else {
                int ax = PAD;
                Color c = colorFor(e.from);
                g.setColor(c);
                g.fillOval(ax, b.y + 15, 30, 30);

                g.setFont(avatarFont);
                g.setColor(new Color(0x0B0D12));
                String ini = initial(e.from);
                FontMetrics ifm = g.getFontMetrics();
                g.drawString(ini, ax + 15 - ifm.stringWidth(ini) / 2, b.y + 35);

                g.setFont(nameFont);
                g.setColor(c);
                int nx = ax + 40;
                g.drawString(e.from, nx, metaY);
                int nw = g.getFontMetrics().stringWidth(e.from);

                g.setFont(timeFont);
                g.setColor(MUTED);
                g.drawString("· " + time(e.ts), nx + nw + 6, metaY);
            }

            int bx = e.mine ? w - PAD - b.bw : PAD + 40;
            int by = b.y + 15;
            g.setColor(e.mine ? BUBBLE_MINE : BUBBLE_OTHER);
            g.fillRoundRect(bx, by, b.bw, b.bh, 18, 18);
            if (!e.mine) {
                g.setColor(BORDER);
                g.drawRoundRect(bx, by, b.bw, b.bh, 18, 18);
            }

            g.setFont(msgFont);
            g.setColor(e.mine ? Color.WHITE : TEXT);
            FontMetrics fm = g.getFontMetrics();
            int ty = by + 9 + fm.getAscent();
            for (String ln : b.lines) {
                g.drawString(ln, bx + 12, ty);
                ty += fm.getHeight();
            }
        }

        private void maybePopup(MouseEvent e) {
            if (!e.isPopupTrigger()) return;
            int w = getWidth();
            if (w <= 0) return;
            ensureLayout(w);
            Block b = blockAt(e.getY());
            if (b == null || b.e.kind != 0 || b.e.deleted) return;
            if (!b.e.mine && !canDeleteAny) return;
            JPopupMenu menu = new JPopupMenu();
            JMenuItem del = new JMenuItem("Xoá tin nhắn");
            del.addActionListener(ev -> {
                if (onDelete != null) onDelete.accept(b.e.id);
            });
            menu.add(del);
            menu.show(this, e.getX(), e.getY());
        }

        private Block blockAt(int y) {
            for (Block b : blocks) {
                if (y >= b.y && y <= b.y + b.h) return b;
            }
            return null;
        }

        private static List<String> wrap(String text, FontMetrics fm, int maxW) {
            List<String> out = new ArrayList<>();
            for (String para : text.split("\n", -1)) {
                if (para.isEmpty()) {
                    out.add("");
                    continue;
                }
                int start = 0;
                int n = para.length();
                while (start < n) {
                    int width = 0;
                    int i = start;
                    int lastSpace = -1;
                    while (i < n) {
                        int cw = fm.charWidth(para.charAt(i));
                        if (width + cw > maxW) break;
                        width += cw;
                        if (para.charAt(i) == ' ') lastSpace = i;
                        i++;
                    }
                    if (i >= n) {
                        out.add(para.substring(start));
                        break;
                    }
                    if (i == start) {
                        i = start + 1;
                        lastSpace = -1;
                    }
                    int cut = lastSpace > start ? lastSpace : i;
                    out.add(para.substring(start, cut).stripTrailing());
                    start = lastSpace > start ? cut + 1 : cut;
                }
            }
            return out;
        }

        private static String time(long ts) {
            ZonedDateTime z = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault());
            if (z.toLocalDate().equals(LocalDate.now())) return z.format(HM);
            return z.format(DATE_HM);
        }

        private static Color colorFor(String name) {
            int i = Math.floorMod(name == null ? 0 : name.hashCode(), NAMES.length);
            return new Color(NAMES[i]);
        }

        private static String initial(String name) {
            if (name == null || name.isEmpty()) return "?";
            return new String(Character.toChars(name.codePointAt(0))).toUpperCase(Locale.ROOT);
        }
    }

    // ---------------------------------------------------------------- widgets
    private static final class Round extends JButton {
        private final Color base;
        private boolean hover;

        Round(String text, Color base) {
            super(text);
            this.base = base;
            setFont(new Font("Segoe UI", Font.BOLD, 13));
            setForeground(Color.WHITE);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(120, 38));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color c = base;
            if (!isEnabled()) c = new Color(0x333B4D);
            else if (hover) c = base.brighter();
            g.setColor(c);
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            g.dispose();
            super.paintComponent(g0);
        }
    }

    private static final class SlimBar extends BasicScrollBarUI {
        @Override protected void configureScrollBarColors() {
            thumbColor = new Color(0x333B4D);
            trackColor = new Color(0x0F1116);
        }

        @Override protected JButton createDecreaseButton(int o) { return zero(); }
        @Override protected JButton createIncreaseButton(int o) { return zero(); }

        private JButton zero() {
            JButton b = new JButton();
            Dimension d = new Dimension(0, 0);
            b.setPreferredSize(d);
            b.setMinimumSize(d);
            b.setMaximumSize(d);
            return b;
        }

        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(trackColor);
            g.fillRect(r.x, r.y, r.width, r.height);
        }

        @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(thumbColor);
            g2.fillRoundRect(r.x + 3, r.y + 2, Math.max(4, r.width - 6), Math.max(8, r.height - 4), 8, 8);
            g2.dispose();
        }
    }

    public static void main(String[] args) {
        UIManager.put("Label.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("Button.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("TextField.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("PasswordField.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("TextArea.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("List.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("OptionPane.messageFont", new Font("Segoe UI", Font.PLAIN, 13));

        SwingUtilities.invokeLater(() -> new ChatClient().setVisible(true));
    }
}
