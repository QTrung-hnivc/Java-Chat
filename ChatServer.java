import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Multi-user chat server backed by SQLite.
 *
 * Accounts, rooms, room membership, message logs and login sessions live in
 * chat.db (override with --db &lt;path&gt;).  The wire protocol is one UTF-8
 * line per message; every free-text field is base64 so spaces or Vietnamese
 * diacritics can never break the framing.
 *
 * Headless mode:
 *   java -cp ".;lib/*" ChatServer --console 5050 [--db chat.db]
 */
public final class ChatServer extends JFrame {

    private static final Color BG = new Color(0x12141A);
    private static final Color PANEL = new Color(0x161A22);
    private static final Color LINE = new Color(0x262C3A);
    private static final Color TEXT = new Color(0xE6EAF2);
    private static final Color MUTED = new Color(0x8B93A3);
    private static final Color GREEN = new Color(0x3ECF8E);
    private static final Color RED = new Color(0xFF6B6B);
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private Path dbPath;
    private final JTextField portField = new JTextField("5050");
    private final JTextField dbPathField = new JTextField("chat.db");
    private final RoundButton toggle = new RoundButton("Bật server");
    private final JLabel status = new JLabel("● Chưa chạy");
    private final JLabel count = new JLabel("0 người online");
    private final JLabel addr = new JLabel("—");
    private final JLabel dbLabel = new JLabel("CSDL: —");
    private final JTextArea logArea = new JTextArea();
    private final DefaultListModel<String> roster = new DefaultListModel<>();
    private final JList<String> rosterList = new JList<>(roster);
    private final JTabbedPane tabs = new JTabbedPane();

    private final DefaultTableModel usersModel = tableModel(
            "ID", "Tài khoản", "Tên hiển thị", "Tạo lúc", "Đăng nhập cuối", "Online");
    private final DefaultTableModel roomsModel = tableModel(
            "ID", "Tên phòng", "Riêng tư", "Chủ phòng", "Thành viên", "Tin nhắn", "Tạo lúc", "Trạng thái");
    private final DefaultTableModel messagesModel = tableModel(
            "ID", "ID Phòng", "Phòng", "Người gửi", "Nội dung", "Lúc", "Trạng thái");
    private final JTable usersTable = new JTable(usersModel);
    private final JTable roomsTable = new JTable(roomsModel);
    private final JTable messagesTable = new JTable(messagesModel);

    private Hub hub;
    private final javax.swing.Timer refreshTimer;

    private ChatServer(Path dbPath) {
        super("Java Chat · Server");
        this.dbPath = dbPath;
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(940, 600));
        setSize(1120, 700);
        setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(BG);
        root.setBorder(new EmptyBorder(16, 18, 16, 18));
        root.add(header(), BorderLayout.NORTH);
        root.add(body(), BorderLayout.CENTER);
        root.add(footer(), BorderLayout.SOUTH);
        setContentPane(root);

        toggle.addActionListener(e -> toggleServer());
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (hub != null) hub.stop();
            }
        });

        refreshTimer = new javax.swing.Timer(2500, e -> {
            refreshModeration();
            refreshRoster();
        });
        refreshTimer.start();
    }

    private JComponent header() {
        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));

        JLabel title = new JLabel("JAVA CHAT · SERVER");
        title.setFont(new Font("Segoe UI", Font.BOLD, 18));
        title.setForeground(TEXT);

        JLabel sub = new JLabel("SQLite · tài khoản · nhiều phòng · lịch sử tin nhắn");
        sub.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        sub.setForeground(MUTED);

        status.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        status.setForeground(MUTED);

        left.add(title);
        left.add(Box.createVerticalStrut(3));
        left.add(sub);
        left.add(Box.createVerticalStrut(6));
        left.add(status);

        JPanel dbRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        dbRow.setOpaque(false);
        JLabel dbl = new JLabel("CSDL");
        dbl.setForeground(MUTED);
        dbRow.add(dbl);
        dbPathField.setPreferredSize(new Dimension(180, 30));
        dbRow.add(dbPathField);
        left.add(Box.createVerticalStrut(6));
        left.add(dbRow);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        JLabel pl = new JLabel("Cổng");
        pl.setForeground(MUTED);
        styleField(portField, 78);
        right.add(pl);
        right.add(portField);
        right.add(toggle);

        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setOpaque(false);
        p.add(left, BorderLayout.WEST);
        p.add(right, BorderLayout.EAST);
        return p;
    }

    private JComponent body() {
        tabs.setFont(new Font("Segoe UI", Font.BOLD, 12));
        tabs.setBackground(PANEL);
        tabs.setForeground(TEXT);
        tabs.addTab("Nhật ký", logTab());
        tabs.addTab("Người dùng", usersTab());
        tabs.addTab("Phòng", roomsTab());
        tabs.addTab("Tin nhắn", messagesTab());
        return tabs;
    }

    private JComponent logTab() {
        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setBackground(new Color(0x0F1116));
        logArea.setForeground(new Color(0xC9D1E0));
        logArea.setFont(new Font("Consolas", Font.PLAIN, 12));
        logArea.setBorder(new EmptyBorder(10, 12, 10, 12));

        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createLineBorder(LINE));
        logScroll.getVerticalScrollBar().setUI(new SlimBar());
        logScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

        JPanel p = new JPanel(new BorderLayout(14, 0));
        p.setOpaque(false);
        p.add(logScroll, BorderLayout.CENTER);
        p.add(side(), BorderLayout.EAST);
        return p;
    }

    private JComponent side() {
        JLabel title = new JLabel("NGƯỜI DÙNG ONLINE");
        title.setFont(new Font("Segoe UI", Font.BOLD, 11));
        title.setForeground(MUTED);

        count.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        count.setForeground(MUTED);

        rosterList.setBackground(PANEL);
        rosterList.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        rosterList.setFixedCellHeight(28);
        rosterList.setSelectionBackground(PANEL);
        rosterList.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean sel, boolean focus) {
                JLabel l = (JLabel) super.getListCellRendererComponent(list, value, index, false, false);
                l.setText("<html><font color='#3ECF8E'>●</font>&nbsp; " + escape(String.valueOf(value)) + "</html>");
                l.setOpaque(false);
                l.setForeground(TEXT);
                return l;
            }
        });

        JScrollPane sc = new JScrollPane(rosterList);
        sc.setBorder(null);
        sc.getViewport().setBackground(PANEL);
        sc.getVerticalScrollBar().setUI(new SlimBar());

        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setBackground(PANEL);
        p.setPreferredSize(new Dimension(240, 10));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), new EmptyBorder(12, 12, 12, 12)));
        p.add(title, BorderLayout.NORTH);
        p.add(sc, BorderLayout.CENTER);
        p.add(count, BorderLayout.SOUTH);
        return p;
    }

    private JComponent usersTab() {
        styleTable(usersTable);
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setOpaque(false);
        p.add(tableScroll(usersTable), BorderLayout.CENTER);
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setOpaque(false);
        RoundButton refresh = new RoundButton("Làm mới", new Color(0x2A3140));
        refresh.setPreferredSize(new Dimension(100, 32));
        refresh.addActionListener(e -> refreshModeration());
        RoundButton kick = new RoundButton("Ngắt kết nối", new Color(0xB91C1C));
        kick.setPreferredSize(new Dimension(140, 32));
        kick.addActionListener(e -> kickSelectedUser());
        RoundButton clean = new RoundButton("Xoá dữ liệu xoá mềm", new Color(0xB91C1C));
        clean.setPreferredSize(new Dimension(160, 32));
        clean.addActionListener(e -> adminHardCleanSoftDeleted());
        bar.add(refresh);
        bar.add(kick);
        bar.add(clean);
        p.add(bar, BorderLayout.SOUTH);
        return p;
    }

    private JComponent roomsTab() {
        styleTable(roomsTable);
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setOpaque(false);
        p.add(tableScroll(roomsTable), BorderLayout.CENTER);
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setOpaque(false);
        RoundButton refresh = new RoundButton("Làm mới", new Color(0x2A3140));
        refresh.setPreferredSize(new Dimension(100, 32));
        refresh.addActionListener(e -> refreshModeration());
        RoundButton del = new RoundButton("Xoá phòng", new Color(0xB91C1C));
        del.setPreferredSize(new Dimension(120, 32));
        del.addActionListener(e -> deleteSelectedRoom());
        RoundButton clean = new RoundButton("Xoá dữ liệu xoá mềm", new Color(0xB91C1C));
        clean.setPreferredSize(new Dimension(160, 32));
        clean.addActionListener(e -> adminHardCleanSoftDeleted());
        bar.add(refresh);
        bar.add(del);
        bar.add(clean);
        p.add(bar, BorderLayout.SOUTH);
        return p;
    }

    private JComponent messagesTab() {
        styleTable(messagesTable);
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setOpaque(false);
        p.add(tableScroll(messagesTable), BorderLayout.CENTER);
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setOpaque(false);
        JLabel hint = new JLabel("Hiển thị 300 tin mới nhất");
        hint.setForeground(MUTED);
        hint.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        RoundButton refresh = new RoundButton("Làm mới", new Color(0x2A3140));
        refresh.setPreferredSize(new Dimension(100, 32));
        refresh.addActionListener(e -> refreshModeration());
        RoundButton del = new RoundButton("Xoá tin nhắn", new Color(0xB91C1C));
        del.setPreferredSize(new Dimension(130, 32));
        del.addActionListener(e -> deleteSelectedMessage());
        RoundButton clean = new RoundButton("Xoá dữ liệu xoá mềm", new Color(0xB91C1C));
        clean.setPreferredSize(new Dimension(160, 32));
        clean.addActionListener(e -> adminHardCleanSoftDeleted());
        bar.add(hint);
        bar.add(refresh);
        bar.add(del);
        bar.add(clean);
        p.add(bar, BorderLayout.SOUTH);
        return p;
    }

    private JScrollPane tableScroll(JTable table) {
        JScrollPane sc = new JScrollPane(table);
        sc.setBorder(BorderFactory.createLineBorder(LINE));
        sc.getViewport().setBackground(new Color(0x0F1116));
        sc.getVerticalScrollBar().setUI(new SlimBar());
        return sc;
    }

    private JComponent footer() {
        JLabel cap = new JLabel("ĐỊA CHỈ LAN");
        cap.setFont(new Font("Segoe UI", Font.BOLD, 11));
        cap.setForeground(MUTED);

        addr.setFont(new Font("Consolas", Font.BOLD, 15));
        addr.setForeground(GREEN);

        dbLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        dbLabel.setForeground(MUTED);

        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.add(cap);
        left.add(Box.createVerticalStrut(2));
        left.add(addr);
        left.add(Box.createVerticalStrut(4));
        left.add(dbLabel);

        RoundButton copy = new RoundButton("Sao chép");
        copy.setPreferredSize(new Dimension(110, 34));
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(addr.getText()), null);
            copy.setText("Đã chép");
            javax.swing.Timer t = new javax.swing.Timer(1200, ev -> copy.setText("Sao chép"));
            t.setRepeats(false);
            t.start();
        });

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        right.setOpaque(false);
        right.add(copy);

        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setBackground(PANEL);
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), new EmptyBorder(10, 14, 10, 14)));
        p.add(left, BorderLayout.WEST);
        p.add(right, BorderLayout.EAST);
        return p;
    }

    private void toggleServer() {
        if (hub != null) stopServer();
        else startServer();
    }

    private Path resolveDbPath() {
        String t = dbPathField == null || dbPathField.getText() == null ? "" : dbPathField.getText().trim();
        if (t.isEmpty()) return Path.of("chat.db");
        return Path.of(t);
    }

    private void startServer() {
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
            if (port < 1 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            setStatus("Cổng không hợp lệ (1–65535)", RED);
            return;
        }

        Path dbFile = resolveDbPath();
        Database db;
        try {
            db = new Database(dbFile);
        } catch (Exception ex) {
            setStatus("Không mở được CSDL", RED);
            appendLog("Lỗi CSDL: " + ex.getMessage());
            return;
        }

        Hub h = new Hub(port, db, this::appendLog, this::refreshRoster, this::onDataChanged);
        try {
            h.start();
        } catch (IOException ex) {
            h.stop();
            setStatus("Không mở được cổng " + port + " — có thể đang bị chương trình khác chiếm", RED);
            appendLog("Lỗi: " + ex.getMessage());
            return;
        }
        hub = h;
        toggle.setText("Tắt server");
        portField.setEnabled(false);
        setStatus("Đang chạy · cổng " + h.boundPort(), GREEN);
        addr.setText(lanIp() + ":" + h.boundPort());
        dbLabel.setText("CSDL: " + dbFile.toAbsolutePath());
        refreshRoster();
        refreshModeration();
    }

    private void stopServer() {
        Hub h = hub;
        hub = null;
        if (h != null) h.stop();
        toggle.setText("Bật server");
        portField.setEnabled(true);
        setStatus("Đã dừng", MUTED);
        addr.setText("—");
        dbLabel.setText("CSDL: —");
        roster.clear();
        count.setText("0 người online");
        usersModel.setRowCount(0);
        roomsModel.setRowCount(0);
        messagesModel.setRowCount(0);
    }

    private void onDataChanged() {
        SwingUtilities.invokeLater(this::refreshModeration);
    }

    private void refreshModeration() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshModeration);
            return;
        }
        Hub h = hub;
        if (h == null) {
            usersModel.setRowCount(0);
            roomsModel.setRowCount(0);
            messagesModel.setRowCount(0);
            return;
        }
        Database db = h.db();
        try {
            Integer su = selectedId(usersTable);
            usersModel.setRowCount(0);
            for (Database.AdminUser u : db.adminUsers()) {
                usersModel.addRow(new Object[]{
                        u.id, u.username, u.display,
                        stamp(u.createdAt),
                        u.lastSeen == 0 ? "—" : stamp(u.lastSeen),
                        h.isOnline(u.id) ? "●" : "—"
                });
            }
            restoreSelection(usersTable, su);

            Integer sr = selectedId(roomsTable);
            roomsModel.setRowCount(0);
            for (Database.AdminRoom r : db.adminRooms()) {
                roomsModel.addRow(new Object[]{
                        r.id, r.name, r.isPrivate ? "Có" : "Không", r.owner,
                        r.members, r.messages, stamp(r.createdAt),
                        r.deleted ? "Đã xoá" : "Hoạt động"
                });
            }
            restoreSelection(roomsTable, sr);

            Integer sm = selectedId(messagesTable);
            messagesModel.setRowCount(0);
            for (Database.AdminMessage m : db.latestMessages(300)) {
                String body = m.body == null ? "" : m.body.replace('\n', ' ').replace('\r', ' ');
                if (body.length() > 180) body = body.substring(0, 180) + "…";
                messagesModel.addRow(new Object[]{
                        m.id, m.roomId, m.room, m.sender, body, stamp(m.ts),
                        m.deleted ? "Đã xoá" : "Hiển thị"
                });
            }
            restoreSelection(messagesTable, sm);
        } catch (Database.DbException ex) {
            appendLog("Lỗi đọc CSDL: " + ex.getMessage());
        }
    }

    private void kickSelectedUser() {
        int row = usersTable.getSelectedRow();
        if (row < 0 || hub == null) return;
        int id = ((Number) usersModel.getValueAt(row, 0)).intValue();
        String name = String.valueOf(usersModel.getValueAt(row, 1));
        if (JOptionPane.showConfirmDialog(this,
                "Ngắt kết nối tài khoản “" + name + "”?",
                "Xác nhận", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        hub.kickUser(id);
        appendLog("Quản trị đã ngắt kết nối " + name);
        refreshModeration();
    }

    private void deleteSelectedRoom() {
        int row = roomsTable.getSelectedRow();
        if (row < 0 || hub == null) return;
        int id = ((Number) roomsModel.getValueAt(row, 0)).intValue();
        String name = String.valueOf(roomsModel.getValueAt(row, 1));
        if (JOptionPane.showConfirmDialog(this,
                "Xoá phòng “" + name + "”? Tin nhắn vẫn được giữ trong CSDL nhưng phòng sẽ biến mất.",
                "Xác nhận", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        hub.adminDeleteRoom(id, "Quản trị server");
        refreshModeration();
    }

    private void adminHardCleanSoftDeleted() {
        int ok = JOptionPane.showConfirmDialog(this,
                "Xác nhận dọn toàn bộ dữ liệu đã xoá mềm?\n"
                + "Tin nhắn và phòng bị xoá sẽ bị xóa vĩnh việt (không thể khôi phục).",
                "Xoá dữ liệu đã xoá mềm", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (ok != JOptionPane.YES_OPTION) return;
        hub.adminHardDeleteAllSoftDeleted();
        refreshModeration();
    }

    private void deleteSelectedMessage() {
        int row = messagesTable.getSelectedRow();
        if (row < 0 || hub == null) return;
        long id = ((Number) messagesModel.getValueAt(row, 0)).longValue();
        if (JOptionPane.showConfirmDialog(this,
                "Xoá tin nhắn #" + id + "?",
                "Xác nhận", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        hub.adminDeleteMessage(id);
        refreshModeration();
    }

    private static Integer selectedId(JTable table) {
        int row = table.getSelectedRow();
        if (row < 0) return null;
        Object v = table.getModel().getValueAt(row, 0);
        return v instanceof Number ? ((Number) v).intValue() : null;
    }

    private static void restoreSelection(JTable table, Integer id) {
        if (id == null) return;
        for (int i = 0; i < table.getModel().getRowCount(); i++) {
            Object v = table.getModel().getValueAt(i, 0);
            if (v instanceof Number && ((Number) v).intValue() == id) {
                table.setRowSelectionInterval(i, i);
                return;
            }
        }
    }

    private static String stamp(long ts) {
        if (ts <= 0) return "—";
        return Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(STAMP);
    }

    private void setStatus(String text, Color color) {
        status.setText("● " + text);
        status.setForeground(color);
    }

    private void appendLog(String s) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> appendLog(s));
            return;
        }
        logArea.append(LocalTime.now().format(HMS) + "  " + s + "\n");
        if (logArea.getDocument().getLength() > 300_000) {
            logArea.setText(logArea.getText().substring(150_000));
        }
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    private void refreshRoster() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refreshRoster);
            return;
        }
        roster.clear();
        Hub h = hub;
        if (h != null) {
            for (Hub.OnlineUser u : h.onlineUsers()) {
                roster.addElement(u.display + (u.room.isEmpty() ? "" : "  ·  " + u.room));
            }
        }
        count.setText(roster.size() + " người online");
    }

    private static DefaultTableModel tableModel(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
    }

    private static void styleTable(JTable t) {
        t.setBackground(new Color(0x0F1116));
        t.setForeground(TEXT);
        t.setGridColor(LINE);
        t.setSelectionBackground(new Color(0x24304A));
        t.setSelectionForeground(TEXT);
        t.setRowHeight(26);
        t.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        t.getTableHeader().setBackground(PANEL);
        t.getTableHeader().setForeground(MUTED);
        t.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 11));
        t.setShowVerticalLines(false);
        t.setFillsViewportHeight(true);
        t.setAutoCreateRowSorter(false);
    }

    private static void styleField(JTextField f, int width) {
        f.setPreferredSize(new Dimension(width, 34));
        f.setBackground(new Color(0x0F1116));
        f.setForeground(TEXT);
        f.setCaretColor(TEXT);
        f.setFont(new Font("Consolas", Font.BOLD, 14));
        f.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), new EmptyBorder(4, 8, 4, 8)));
        f.setHorizontalAlignment(JTextField.CENTER);
    }

    private static String lanIp() {
        return Hub.lanIp();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static final class RoundButton extends JButton {
        private final Color base;
        private boolean hover;

        RoundButton(String text) {
            this(text, new Color(0x2563EB));
        }

        RoundButton(String text, Color base) {
            super(text);
            this.base = base;
            setFont(new Font("Segoe UI", Font.BOLD, 13));
            setForeground(Color.WHITE);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(120, 34));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color c = isEnabled() ? (hover ? base.brighter() : base) : new Color(0x333B4D);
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
        UIManager.put("TextArea.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("List.font", new Font("Segoe UI", Font.PLAIN, 13));
        UIManager.put("OptionPane.messageFont", new Font("Segoe UI", Font.PLAIN, 13));

        Path db = Path.of("chat.db");
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--db") && i + 1 < args.length) {
                db = Path.of(args[++i]);
            } else {
                rest.add(args[i]);
            }
        }

        if (!rest.isEmpty() && rest.get(0).equalsIgnoreCase("--console")) {
            try {
                System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
                System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
            int port = 5050;
            if (rest.size() > 1) {
                try { port = Integer.parseInt(rest.get(1)); } catch (NumberFormatException ignored) { }
            }
            Database d;
            try {
                d = new Database(db);
            } catch (Exception ex) {
                System.err.println("Không mở được CSDL " + db.toAbsolutePath() + ": " + ex.getMessage());
                System.exit(1);
                return;
            }
            Hub h = new Hub(port, d,
                    s -> System.out.println(LocalTime.now().format(HMS) + "  " + s),
                    () -> { },
                    () -> { });
            try {
                h.start();
            } catch (IOException ex) {
                System.err.println("Không mở được cổng " + port + ": " + ex.getMessage());
                h.stop();
                System.exit(1);
                return;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(h::stop));
            System.out.println("Chat server đang chạy tại " + Hub.lanIp() + ":" + h.boundPort());
            System.out.println("CSDL: " + db.toAbsolutePath());
            System.out.println("Ctrl+C để dừng.");
            try { Thread.currentThread().join(); } catch (InterruptedException ignored) { }
            return;
        }

        Path dbPath = db;
        SwingUtilities.invokeLater(() -> {
            ChatServer win = new ChatServer(dbPath);
            win.setVisible(true);
            win.startServer();
        });
    }
}

/** Protocol engine shared by the window and the headless console mode. */
final class Hub {

    static final int MAX_TEXT = 2000;
    static final int PAGE = 50;
    static final int MAX_PAGE = 100;

    static final class OnlineUser {
        final int userId;
        final String display;
        final String room;

        OnlineUser(int userId, String display, String room) {
            this.userId = userId;
            this.display = display;
            this.room = room;
        }
    }

    private final int wantedPort;
    private final Database db;
    private final Consumer<String> log;
    private final Runnable onRoster;
    private final Runnable onData;
    private final List<Conn> conns = new CopyOnWriteArrayList<>();

    private ServerSocket server;
    private volatile boolean running;

    Hub(int port, Database db, Consumer<String> log, Runnable onRoster, Runnable onData) {
        this.wantedPort = port;
        this.db = db;
        this.log = log;
        this.onRoster = onRoster;
        this.onData = onData;
    }

    Database db() {
        return db;
    }

    void start() throws IOException {
        server = new ServerSocket(wantedPort);
        running = true;
        Thread t = new Thread(this::acceptLoop, "accept");
        t.setDaemon(true);
        t.start();
        log.accept("Server mở cổng " + boundPort());
    }

    int boundPort() {
        return server == null ? wantedPort : server.getLocalPort();
    }

    void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) { }
        for (Conn c : new ArrayList<>(conns)) closeConn(c);
        conns.clear();
        try {
            db.close();
        } catch (Exception ex) {
            log.accept("Lỗi đóng CSDL: " + ex.getMessage());
        }
        onRoster.run();
        log.accept("Server đã dừng");
    }

    boolean isOnline(int userId) {
        for (Conn c : conns) {
            if (c.user != null && c.user.id == userId && c.open) return true;
        }
        return false;
    }

    List<OnlineUser> onlineUsers() {
        List<OnlineUser> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Conn c : conns) {
            if (c.user == null || !c.open || !seen.add(c.user.id)) continue;
            String room = "";
            if (c.roomId > 0) {
                try {
                    room = db.roomName(c.roomId);
                } catch (Database.DbException ignored) { }
            }
            out.add(new OnlineUser(c.user.id, c.user.display, room));
        }
        out.sort(Comparator.comparing(u -> u.display.toLowerCase(Locale.ROOT)));
        return out;
    }

    void kickUser(int userId) {
        String name = "tài khoản #" + userId;
        try {
            name = db.displayName(userId);
        } catch (Database.DbException ignored) { }
        for (Conn c : conns) {
            if (c.user != null && c.user.id == userId) {
                c.send("KICKED 0 " + encode("Bạn đã bị quản trị server ngắt kết nối."));
                c.close();
            }
        }
        log.accept("Quản trị đã ngắt kết nối " + name);
        onData.run();
    }

    void adminHardDeleteAllSoftDeleted() {
        try {
            int msgs = db.hardDeleteSoftDeletedMessages();
            int rooms = db.hardDeleteSoftDeletedRooms();
            log.accept("Quản trị đã xóa vĩnh việt " + msgs + " tin nhắn và " + rooms + " phòng đã được xoá mềm.");
        } catch (Database.DbException ex) {
            log.accept("Lỗi dọn dữ liệu đã xoá mềm: " + ex.getMessage());
        }
        onData.run();
    }

    void adminDeleteRoom(int roomId, String by) {
        try {
            Database.Room r = db.room(roomId);
            if (r == null) return;
            db.softDeleteRoom(roomId);
            for (Conn c : conns) {
                if (c.roomId == roomId) {
                    c.send("ROOMDEL " + roomId + " " + encode(by));
                    c.roomId = -1;
                }
            }
            log.accept(by + " đã xoá phòng " + r.name);
            refreshRoomsAll();
            onRoster.run();
            onData.run();
        } catch (Database.DbException ex) {
            log.accept("Lỗi xoá phòng: " + ex.getMessage());
        }
    }

    void adminDeleteMessage(long msgId) {
        try {
            Database.Message m = db.message(msgId);
            if (m == null || m.deleted) return;
            db.hardDeleteMessage(msgId);
            broadcastRoom(m.roomId, "MSGDEL " + m.roomId + " " + msgId + " " + encode("Quản trị server"));
            log.accept("Quản trị đã xoá tin nhắn #" + msgId);
            onData.run();
        } catch (Database.DbException ex) {
            log.accept("Lỗi xoá tin nhắn: " + ex.getMessage());
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                Conn c = new Conn(s);
                Thread t = new Thread(c, "conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException ex) {
                if (running) log.accept("Lỗi chấp nhận kết nối: " + ex.getMessage());
                break;
            }
        }
    }

    private final class Conn implements Runnable {
        private final Socket socket;
        private final BufferedReader in;
        private final PrintWriter out;
        private final AtomicBoolean closed = new AtomicBoolean();
        volatile Database.User user;
        volatile int roomId = -1;
        private long sessionId;
        private volatile boolean open = true;

        Conn(Socket s) throws IOException {
            socket = s;
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
        }

        void send(String line) {
            if (!open) return;
            try {
                out.println(line);
            } catch (Exception ex) {
                close();
            }
        }

        void close() {
            open = false;
            try {
                socket.close();
            } catch (IOException ignored) { }
        }

        @Override public void run() {
            try {
                String first = in.readLine();
                if (first == null || !authenticate(this, first)) return;
                String line;
                while ((line = in.readLine()) != null) {
                    handle(this, line);
                    if (!open) break;
                }
            } catch (IOException ignored) {
            } finally {
                closeConn(this);
            }
        }
    }

    private boolean authenticate(Conn c, String line) {
        String[] p = line.split(" ", 4);
        try {
            Database.User u;
            if (p[0].equals("REGISTER")) {
                if (p.length < 4) {
                    sendErr(c, "BAD_INPUT", "Thiếu thông tin đăng ký.");
                    return false;
                }
                u = db.register(decode(p[1]), decode(p[2]), decode(p[3]));
            } else if (p[0].equals("LOGIN")) {
                if (p.length < 3) {
                    sendErr(c, "BAD_INPUT", "Thiếu tên đăng nhập hoặc mật khẩu.");
                    return false;
                }
                u = db.authenticate(decode(p[1]), decode(p[2]));
                if (u == null) {
                    sendErr(c, "AUTH", "Sai tên đăng nhập hoặc mật khẩu.");
                    return false;
                }
            } else {
                sendErr(c, "AUTH", "Hãy đăng nhập trước.");
                return false;
            }

            c.user = u;
            conns.add(c);
            c.sessionId = db.startSession(u.id, c.socket.getInetAddress().getHostAddress());
            c.send("WELCOME " + u.id + " " + encode(u.username) + " " + encode(u.display));
            log.accept(u.username + " đăng nhập (" + c.socket.getInetAddress().getHostAddress() + ")");
            sendRooms(c);
            try {
                int def = db.defaultRoomId();
                if (def > 0) joinRoom(c, def);
            } catch (Database.DbException ex) {
                log.accept("Không tự vào phòng mặc định: " + ex.getMessage());
            }
            onRoster.run();
            onData.run();
            return true;
        } catch (Database.DbException ex) {
            sendErr(c, ex.code, ex.getMessage());
            return false;
        }
    }

    private void handle(Conn c, String line) {
        int sp = line.indexOf(' ');
        String cmd = sp < 0 ? line : line.substring(0, sp);
        String rest = sp < 0 ? "" : line.substring(sp + 1);
        try {
            switch (cmd) {
                case "ROOMS" -> sendRooms(c);
                case "CREATE" -> {
                    String[] p = rest.split(" ", 2);
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu tên phòng.");
                    String name = decode(p[0]);
                    boolean priv = p[1].trim().equals("1");
                    int id = db.createRoom(name, c.user.id, priv);
                    Database.Room r = db.room(id);
                    log.accept(c.user.username + " tạo phòng " + (r == null ? name : r.name)
                            + (priv ? " (riêng)" : " (công khai)"));
                    refreshRoomsAll();
                    joinRoom(c, id);
                    onData.run();
                }
                case "JOIN" -> joinRoom(c, Integer.parseInt(rest.trim()));
                case "LEAVE" -> {
                    int id = Integer.parseInt(rest.trim());
                    if (c.roomId == id) leaveRoom(c, true);
                }
                case "MSG" -> {
                    String[] p = rest.split(" ", 2);
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu nội dung tin nhắn.");
                    int roomId = Integer.parseInt(p[0]);
                    requireActive(c, roomId);
                    String text = decode(p[1]).strip();
                    if (text.isEmpty()) return;
                    if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
                    Database.Message m = db.addMessage(roomId, c.user.id, text);
                    broadcastRoom(roomId, msgLine(m));
                    String rn = db.roomName(roomId);
                    log.accept("[" + rn + "] " + c.user.display + ": " + text.replace('\n', ' '));
                    onData.run();
                }
                case "TYPING" -> {
                    String[] p = rest.split(" ", 2);
                    if (p.length < 2) return;
                    int roomId = Integer.parseInt(p[0]);
                    requireActive(c, roomId);
                    boolean on = p[1].trim().equals("1");
                    broadcastExcept(c, roomId, "TYPING " + roomId + " " + c.user.id + " "
                            + encode(c.user.display) + " " + (on ? 1 : 0));
                }
                case "HISTORY" -> {
                    String[] p = rest.split(" ");
                    if (p.length < 3) throw new Database.DbException("BAD_INPUT", "Yêu cầu lịch sử không hợp lệ.");
                    int roomId = Integer.parseInt(p[0]);
                    requireActive(c, roomId);
                    long before = Long.parseLong(p[1]);
                    int limit = Math.max(1, Math.min(MAX_PAGE, Integer.parseInt(p[2])));
                    sendHistory(c, roomId, before, limit);
                }
                case "MEMBERS" -> {
                    int roomId = Integer.parseInt(rest.trim());
                    if (db.roleOf(roomId, c.user.id) == null) {
                        throw new Database.DbException("NOT_MEMBER", "Bạn không phải thành viên của phòng này.");
                    }
                    sendMembers(c, roomId);
                }
                case "ADD" -> {
                    String[] p = rest.split(" ", 2);
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu tên tài khoản.");
                    int roomId = Integer.parseInt(p[0]);
                    requireOwner(c, roomId);
                    Database.User target = db.userByUsername(decode(p[1]));
                    if (target == null) throw new Database.DbException("USER_NOT_FOUND", "Không tìm thấy tài khoản.");
                    if (db.isBanned(roomId, target.id)) {
                        throw new Database.DbException("BANNED", "Tài khoản đang bị cấm trong phòng này.");
                    }
                    db.addMember(roomId, target.id);
                    Database.Room r = db.room(roomId);
                    if (r == null) throw new Database.DbException("ROOM_NOT_FOUND", "Phòng không tồn tại.");
                    for (Conn t : conns) {
                        if (t.user != null && t.user.id == target.id) {
                            t.send("ADDED " + roomId + " " + encode(r.name) + " " + encode(c.user.display));
                            sendRooms(t);
                        }
                    }
                    sendMembers(c, roomId);
                    log.accept(c.user.username + " thêm " + target.username + " vào phòng " + r.name);
                    onData.run();
                }
                case "KICK" -> {
                    String[] p = rest.split(" ");
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu người dùng.");
                    int roomId = Integer.parseInt(p[0]);
                    int targetId = Integer.parseInt(p[1]);
                    boolean ban = p.length > 2 && p[2].trim().equals("1");
                    requireOwner(c, roomId);
                    if (targetId == c.user.id) {
                        throw new Database.DbException("BAD_INPUT", "Không thể tự mời mình ra khỏi phòng.");
                    }
                    String display = db.displayName(targetId);
                    db.kick(roomId, targetId, ban, c.user.id);
                    for (Conn t : conns) {
                        if (t.user != null && t.user.id == targetId && t.roomId == roomId) {
                            t.send("KICKED " + roomId + " " + encode((ban ? "Bạn đã bị cấm" : "Bạn đã bị mời ra")
                                    + " khỏi phòng bởi " + c.user.display + "."));
                            t.roomId = -1;
                        }
                    }
                    if (running) {
                        broadcastSys(roomId, display + (ban ? " đã bị cấm khỏi phòng" : " đã bị mời ra khỏi phòng"));
                        broadcastRoster(roomId);
                    }
                    refreshRoomsAll();
                    sendMembers(c, roomId);
                    log.accept(c.user.username + (ban ? " cấm " : " mời ra ") + display + " khỏi phòng #" + roomId);
                    onData.run();
                }
                case "UNBAN" -> {
                    String[] p = rest.split(" ");
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu người dùng.");
                    int roomId = Integer.parseInt(p[0]);
                    int targetId = Integer.parseInt(p[1]);
                    requireOwner(c, roomId);
                    db.unban(roomId, targetId);
                    sendMembers(c, roomId);
                    log.accept(c.user.username + " bỏ cấm #" + targetId + " trong phòng #" + roomId);
                    onData.run();
                }
                case "DELROOM" -> {
                    int roomId = Integer.parseInt(rest.trim());
                    requireOwner(c, roomId);
                    adminDeleteRoom(roomId, c.user.display);
                }
                case "DELMSG" -> {
                    String[] p = rest.split(" ");
                    if (p.length < 2) throw new Database.DbException("BAD_INPUT", "Thiếu tin nhắn.");
                    int roomId = Integer.parseInt(p[0]);
                    long msgId = Long.parseLong(p[1]);
                    requireActive(c, roomId);
                    Database.Message m = db.message(msgId);
                    if (m == null || m.roomId != roomId) {
                        throw new Database.DbException("MSG_NOT_FOUND", "Không tìm thấy tin nhắn.");
                    }
                    boolean owner = "owner".equals(db.roleOf(roomId, c.user.id));
                    if (!owner && m.userId != c.user.id) {
                        throw new Database.DbException("NOT_ALLOWED", "Bạn chỉ có thể xoá tin nhắn của mình.");
                    }
                    if (m.deleted) return;
                    db.hardDeleteMessage(msgId);
                    broadcastRoom(roomId, "MSGDEL " + roomId + " " + msgId + " " + encode(c.user.display));
                    log.accept(c.user.display + " xoá tin nhắn #" + msgId);
                    onData.run();
                }
                case "QUIT" -> c.close();
                default -> sendErr(c, "BAD_CMD", "Lệnh không hợp lệ.");
            }
        } catch (Database.DbException ex) {
            sendErr(c, ex.code, ex.getMessage());
        } catch (RuntimeException ex) {
            sendErr(c, "BAD_INPUT", "Yêu cầu không hợp lệ.");
            log.accept("Lỗi xử lý " + cmd + ": " + ex);
        }
    }

    private void joinRoom(Conn c, int roomId) throws Database.DbException {
        Database.Room r = db.room(roomId);
        if (r == null) throw new Database.DbException("ROOM_NOT_FOUND", "Phòng không tồn tại.");
        if (r.isPrivate && !db.isMember(roomId, c.user.id) && !db.isBanned(roomId, c.user.id)) {
            throw new Database.DbException("NOT_MEMBER", "Bạn không phải thành viên của phòng này.");
        }
        if (db.isBanned(roomId, c.user.id)) {
            throw new Database.DbException("BANNED", "Bạn đã bị cấm khỏi phòng này.");
        }
        if (c.roomId == roomId) {
            sendRosterToRoom(roomId);
            return;
        }
        if (c.roomId > 0) leaveRoom(c, true);

        db.joinRoom(roomId, c.user.id);
        c.roomId = roomId;
        String role = db.roleOf(roomId, c.user.id);
        c.send("JOINED " + roomId + " " + encode(r.name) + " " + r.ownerId + " "
                + (r.isPrivate ? 1 : 0) + " " + (role == null ? "member" : role));
        sendRosterToRoom(roomId);
        sendHistory(c, roomId, 0, PAGE);
        if (running) broadcastSys(roomId, c.user.display + " đã tham gia phòng");
        broadcastRoster(roomId);
        refreshRoomsAll();
        onRoster.run();
    }

    private void leaveRoom(Conn c, boolean sendLeft) {
        int rid = c.roomId;
        if (rid <= 0) return;
        c.roomId = -1;
        try {
            if (!"owner".equals(db.roleOf(rid, c.user.id))) db.leaveRoom(rid, c.user.id);
        } catch (Database.DbException ex) {
            log.accept("Lỗi rời phòng: " + ex.getMessage());
        }
        if (sendLeft) c.send("LEFT " + rid);
        if (running) {
            broadcastSys(rid, c.user.display + " đã rời phòng");
            broadcastRoster(rid);
            refreshRoomsAll();
        }
        onRoster.run();
    }

    private void closeConn(Conn c) {
        if (!c.closed.compareAndSet(false, true)) return;
        c.open = false;
        try {
            c.socket.close();
        } catch (IOException ignored) { }
        if (c.user != null) {
            leaveRoom(c, false);
            try {
                db.endSession(c.sessionId);
            } catch (Database.DbException ex) {
                log.accept("Lỗi đóng phiên: " + ex.getMessage());
            }
            log.accept(c.user.username + " đã ngắt kết nối");
        }
        conns.remove(c);
        onRoster.run();
        onData.run();
    }

    private void sendHistory(Conn c, int roomId, long before, int limit) throws Database.DbException {
        Database.Page page = db.messagesBefore(roomId, before, limit);
        for (Database.Message m : page.messages) c.send(histLine(m));
        c.send("HISTEND " + roomId + " " + before + " " + (page.more ? 1 : 0));
    }

    private void sendMembers(Conn c, int roomId) {
        try {
            String role = db.roleOf(roomId, c.user.id);
            if (role == null) {
                sendErr(c, "NOT_MEMBER", "Bạn không phải thành viên của phòng này.");
                return;
            }
            for (Database.Member m : db.members(roomId)) {
                c.send("MEMBER " + roomId + " " + m.userId + " " + encode(m.username) + " "
                        + encode(m.display) + " " + m.role);
            }
            if ("owner".equals(role)) {
                for (Database.Member m : db.bans(roomId)) {
                    c.send("BAN " + roomId + " " + m.userId + " " + encode(m.username) + " "
                            + encode(m.display));
                }
            }
            c.send("MEMBERSEND " + roomId);
        } catch (Database.DbException ex) {
            sendErr(c, "DB", ex.getMessage());
        }
    }

    private void sendRooms(Conn c) {
        try {
            for (Database.Room r : db.roomsFor(c.user.id)) c.send(roomLine(r));
            c.send("ROOMSEND");
        } catch (Database.DbException ex) {
            sendErr(c, "DB", ex.getMessage());
        }
    }

    private void refreshRoomsAll() {
        for (Conn c : conns) {
            if (c.user != null && c.open) sendRooms(c);
        }
    }

    private void sendRosterToRoom(int roomId) {
        StringBuilder sb = new StringBuilder("ROSTER ").append(roomId);
        Set<Integer> seen = new HashSet<>();
        for (Conn c : conns) {
            if (c.roomId == roomId && c.user != null && seen.add(c.user.id)) {
                sb.append(' ').append(c.user.id).append(' ').append(encode(c.user.display));
            }
        }
        broadcastRoom(roomId, sb.toString());
    }

    private void broadcastRoster(int roomId) {
        sendRosterToRoom(roomId);
    }

    private void broadcastSys(int roomId, String text) {
        broadcastRoom(roomId, "SYS " + roomId + " " + encode(text));
    }

    private void broadcastRoom(int roomId, String line) {
        for (Conn c : conns) {
            if (c.roomId == roomId && c.open) c.send(line);
        }
    }

    private void broadcastExcept(Conn skip, int roomId, String line) {
        for (Conn c : conns) {
            if (c != skip && c.roomId == roomId && c.open) c.send(line);
        }
    }

    private static void requireActive(Conn c, int roomId) throws Database.DbException {
        if (c.roomId != roomId) {
            throw new Database.DbException("NOT_MEMBER", "Bạn không ở trong phòng này.");
        }
    }

    private void requireOwner(Conn c, int roomId) throws Database.DbException {
        if (!"owner".equals(db.roleOf(roomId, c.user.id))) {
            throw new Database.DbException("NOT_OWNER", "Chỉ chủ phòng mới được làm việc này.");
        }
    }

    private static void sendErr(Conn c, String code, String message) {
        c.send("ERR " + code + " " + encode(message == null ? "Lỗi không xác định." : message));
    }

    private static String roomLine(Database.Room r) {
        return "ROOM " + r.id + " " + encode(r.name) + " " + r.ownerId + " "
                + (r.isPrivate ? 1 : 0) + " " + r.memberCount + " " + (r.joined ? 1 : 0) + " "
                + encode(r.ownerDisplay) + " " + (r.isDefault ? 1 : 0);
    }

    private static String msgLine(Database.Message m) {
        return "MSG " + m.roomId + " " + m.id + " " + m.userId + " " + encode(m.sender) + " "
                + m.ts + " " + (m.deleted ? 1 : 0) + " " + encode(m.deleted ? "" : m.body);
    }

    private static String histLine(Database.Message m) {
        return "HIST " + m.roomId + " " + m.id + " " + m.userId + " " + encode(m.sender) + " "
                + m.ts + " " + (m.deleted ? 1 : 0) + " " + encode(m.deleted ? "" : m.body);
    }

    static String encode(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    static String decode(String s) {
        try {
            return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    /** First non-loopback IPv4 address, skipping VM / VPN adapters. */
    static String lanIp() {
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            String fallback = null;
            while (all.hasMoreElements()) {
                NetworkInterface ni = all.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase(Locale.ROOT);
                String d = ni.getDisplayName() == null ? "" : ni.getDisplayName().toLowerCase(Locale.ROOT);
                boolean virtual = n.startsWith("virbr") || n.startsWith("vmnet") || n.startsWith("veth")
                        || n.startsWith("docker") || n.startsWith("br-") || n.startsWith("utun")
                        || d.contains("virtual") || d.contains("vmware") || d.contains("hyper-v")
                        || d.contains("vethernet") || d.contains("docker") || d.contains("wsl")
                        || d.contains("tailscale") || d.contains("zerotier") || d.contains("loopback");
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                        if (!virtual) return a.getHostAddress();
                        if (fallback == null) fallback = a.getHostAddress();
                    }
                }
            }
            if (fallback != null) return fallback;
        } catch (SocketException ignored) { }
        return "127.0.0.1";
    }
}

/** SQLite persistence: accounts, rooms, membership, message log and sessions. */
final class Database implements AutoCloseable {

    static final class DbException extends Exception {
        final String code;

        DbException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static final class User {
        final int id;
        final String username;
        final String display;

        User(int id, String username, String display) {
            this.id = id;
            this.username = username;
            this.display = display;
        }
    }

    static final class Room {
        final int id;
        final String name;
        final int ownerId;
        final String ownerDisplay;
        final boolean isPrivate;
        final boolean isDefault;
        final int memberCount;
        final boolean joined;
        final String role;

        Room(int id, String name, int ownerId, String ownerDisplay, boolean isPrivate,
             boolean isDefault, int memberCount, boolean joined, String role) {
            this.id = id;
            this.name = name;
            this.ownerId = ownerId;
            this.ownerDisplay = ownerDisplay;
            this.isPrivate = isPrivate;
            this.isDefault = isDefault;
            this.memberCount = memberCount;
            this.joined = joined;
            this.role = role;
        }
    }

    static final class Message {
        final long id;
        final int roomId;
        final int userId;
        final String sender;
        final String body;
        final long ts;
        final boolean deleted;

        Message(long id, int roomId, int userId, String sender, String body, long ts, boolean deleted) {
            this.id = id;
            this.roomId = roomId;
            this.userId = userId;
            this.sender = sender;
            this.body = body;
            this.ts = ts;
            this.deleted = deleted;
        }
    }

    static final class Member {
        final int userId;
        final String username;
        final String display;
        final String role;

        Member(int userId, String username, String display, String role) {
            this.userId = userId;
            this.username = username;
            this.display = display;
            this.role = role;
        }
    }

    static final class Page {
        final List<Message> messages;
        final boolean more;

        Page(List<Message> messages, boolean more) {
            this.messages = messages;
            this.more = more;
        }
    }

    static final class AdminUser {
        final int id;
        final String username;
        final String display;
        final long createdAt;
        final long lastSeen;

        AdminUser(int id, String username, String display, long createdAt, long lastSeen) {
            this.id = id;
            this.username = username;
            this.display = display;
            this.createdAt = createdAt;
            this.lastSeen = lastSeen;
        }
    }

    static final class AdminRoom {
        final int id;
        final String name;
        final String owner;
        final boolean isPrivate;
        final int members;
        final int messages;
        final long createdAt;
        final boolean deleted;

        AdminRoom(int id, String name, String owner, boolean isPrivate, int members,
                  int messages, long createdAt, boolean deleted) {
            this.id = id;
            this.name = name;
            this.owner = owner;
            this.isPrivate = isPrivate;
            this.members = members;
            this.messages = messages;
            this.createdAt = createdAt;
            this.deleted = deleted;
        }
    }

    static final class AdminMessage {
        final long id;
        final int roomId;
        final String room;
        final String sender;
        final String body;
        final long ts;
        final boolean deleted;

        AdminMessage(long id, int roomId, String room, String sender, String body, long ts, boolean deleted) {
            this.id = id;
            this.roomId = roomId;
            this.room = room;
            this.sender = sender;
            this.body = body;
            this.ts = ts;
            this.deleted = deleted;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int PBKDF2_ITERATIONS = 120_000;

    private static final String[] DDL = {
            """
            CREATE TABLE IF NOT EXISTS users (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                username      TEXT    NOT NULL COLLATE NOCASE UNIQUE,
                display_name  TEXT    NOT NULL,
                password_hash TEXT    NOT NULL,
                created_at    INTEGER NOT NULL,
                last_seen_at  INTEGER
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS rooms (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                name       TEXT    NOT NULL COLLATE NOCASE,
                owner_id   INTEGER REFERENCES users(id) ON DELETE SET NULL,
                is_private INTEGER NOT NULL DEFAULT 0 CHECK (is_private IN (0, 1)),
                is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1)),
                created_at INTEGER NOT NULL,
                deleted_at INTEGER
            )
            """,
            """
            CREATE UNIQUE INDEX IF NOT EXISTS ux_rooms_default_active
                ON rooms(is_default) WHERE is_default = 1 AND deleted_at IS NULL
            """,
            """
            CREATE TABLE IF NOT EXISTS room_members (
                room_id   INTEGER NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
                user_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                role      TEXT    NOT NULL DEFAULT 'member' CHECK (role IN ('owner', 'member')),
                joined_at INTEGER NOT NULL,
                PRIMARY KEY (room_id, user_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS room_bans (
                room_id   INTEGER NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
                user_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                banned_by INTEGER REFERENCES users(id) ON DELETE SET NULL,
                banned_at INTEGER NOT NULL,
                PRIMARY KEY (room_id, user_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS messages (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                room_id    INTEGER NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
                user_id    INTEGER REFERENCES users(id) ON DELETE SET NULL,
                body       TEXT    NOT NULL,
                created_at INTEGER NOT NULL,
                deleted_at INTEGER,
                deleted_by INTEGER REFERENCES users(id) ON DELETE SET NULL
            )
            """,
            "CREATE INDEX IF NOT EXISTS idx_messages_room ON messages(room_id, id)",
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id              INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id         INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                ip              TEXT,
                connected_at    INTEGER NOT NULL,
                disconnected_at INTEGER
            )
            """,
            "CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id, id)"
    };

    private final Connection conn;

    Database(Path file) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Path abs = file.toAbsolutePath();
        if (abs.getParent() != null) Files.createDirectories(abs.getParent());
        conn = DriverManager.getConnection("jdbc:sqlite:" + abs.toString().replace('\\', '/'));
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA busy_timeout = 5000");
        }
        init();
        seed();
    }

    private void init() throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String sql : DDL) st.execute(sql);
            // Tên phòng được phép trùng nhau; bỏ ràng buộc unique của bản cũ.
            st.execute("DROP INDEX IF EXISTS ux_rooms_name_active");
        }
    }

    private void seed() throws SQLException {
        if (queryInt("SELECT id FROM rooms WHERE is_default = 1 AND deleted_at IS NULL LIMIT 1") > 0) {
            return;
        }
        int existing = queryInt(
                "SELECT id FROM rooms WHERE name = 'PHÒNG CHAT' COLLATE NOCASE AND deleted_at IS NULL LIMIT 1");
        if (existing > 0) {
            exec("UPDATE rooms SET is_default = 1 WHERE id = " + existing);
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO rooms(name, owner_id, is_private, is_default, created_at) VALUES(?, NULL, 0, 1, ?)")) {
            ps.setString(1, "PHÒNG CHAT");
            ps.setLong(2, now());
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- accounts
    public synchronized User register(String username, String display, String password) throws DbException {
        username = normUser(username);
        display = normDisplay(display);
        if (username.isEmpty() || username.length() > 32) {
            throw new DbException("BAD_INPUT", "Tên đăng nhập phải có 1–32 ký tự.");
        }
        if (display.isEmpty() || display.length() > 32) {
            throw new DbException("BAD_INPUT", "Tên hiển thị phải có 1–32 ký tự.");
        }
        if (password == null || password.isEmpty() || password.length() > 128) {
            throw new DbException("BAD_INPUT", "Mật khẩu phải có 1–128 ký tự.");
        }
        try {
            if (findUserInternal(username) != null) {
                throw new DbException("USER_EXISTS", "Tên đăng nhập đã được dùng.");
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }

        String hash;
        try {
            hash = hashPassword(password);
        } catch (Exception ex) {
            throw new DbException("DB", "Không băm được mật khẩu: " + ex.getMessage());
        }

        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO users(username, display_name, password_hash, created_at, last_seen_at) VALUES(?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            long ts = now();
            ps.setString(1, username);
            ps.setString(2, display);
            ps.setString(3, hash);
            ps.setLong(4, ts);
            ps.setLong(5, ts);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return new User(rs.getInt(1), username, display);
            }
            throw new DbException("DB", "Không tạo được tài khoản.");
        } catch (SQLException ex) {
            if (isUnique(ex)) throw new DbException("USER_EXISTS", "Tên đăng nhập đã được dùng.");
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized User authenticate(String username, String password) throws DbException {
        username = normUser(username);
        User user = null;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, username, display_name, password_hash FROM users WHERE username = ? COLLATE NOCASE")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                if (!verifyPassword(password == null ? "" : password, rs.getString("password_hash"))) return null;
                user = new User(rs.getInt("id"), rs.getString("username"), rs.getString("display_name"));
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
        try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET last_seen_at = ? WHERE id = ?")) {
            ps.setLong(1, now());
            ps.setInt(2, user.id);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
        return user;
    }

    public synchronized User userByUsername(String username) throws DbException {
        try {
            return findUserInternal(normUser(username));
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized String displayName(int userId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT display_name FROM users WHERE id = ?")) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "Người dùng";
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    private User findUserInternal(String username) throws SQLException {
        if (username == null || username.isEmpty()) return null;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, username, display_name FROM users WHERE username = ? COLLATE NOCASE")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new User(rs.getInt("id"), rs.getString("username"), rs.getString("display_name"));
            }
        }
    }

    // ---------------------------------------------------------------- sessions
    public synchronized long startSession(int userId, String ip) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO sessions(user_id, ip, connected_at) VALUES(?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setString(2, ip);
            ps.setLong(3, now());
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
            }
            return 0;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void endSession(long sessionId) throws DbException {
        if (sessionId <= 0) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE sessions SET disconnected_at = ? WHERE id = ? AND disconnected_at IS NULL")) {
            ps.setLong(1, now());
            ps.setLong(2, sessionId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    // ------------------------------------------------------------------- rooms
    public synchronized int createRoom(String name, int ownerId, boolean priv) throws DbException {
        name = normRoom(name);
        if (name.isEmpty() || name.length() > 40) {
            throw new DbException("BAD_INPUT", "Tên phòng phải có 1–40 ký tự.");
        }

        int id = 0;
        try {
            conn.setAutoCommit(false);
            try {
                long ts = now();
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO rooms(name, owner_id, is_private, is_default, created_at) VALUES(?, ?, ?, 0, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, name);
                    ps.setInt(2, ownerId);
                    ps.setInt(3, priv ? 1 : 0);
                    ps.setLong(4, ts);
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        if (rs.next()) id = rs.getInt(1);
                    }
                }
                if (id <= 0) throw new SQLException("Không lấy được ID phòng.");
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO room_members(room_id, user_id, role, joined_at) VALUES(?, ?, 'owner', ?)")) {
                    ps.setInt(1, id);
                    ps.setInt(2, ownerId);
                    ps.setLong(3, ts);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
            return id;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized Room room(int roomId) throws DbException {
        try {
            return roomInternal(roomId, 0);
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized List<Room> roomsFor(int userId) throws DbException {
        String sql = """
                SELECT r.id, r.name, r.owner_id, COALESCE(ou.display_name, 'Server') AS owner_display,
                       r.is_private, r.is_default,
                       (SELECT COUNT(*) FROM room_members m2 WHERE m2.room_id = r.id) AS member_count,
                       CASE WHEN m.user_id IS NULL THEN 0 ELSE 1 END AS joined,
                       COALESCE(m.role, '') AS role
                FROM rooms r
                LEFT JOIN users ou ON ou.id = r.owner_id
                LEFT JOIN room_members m ON m.room_id = r.id AND m.user_id = ?
                WHERE r.deleted_at IS NULL AND (r.is_private = 0 OR m.user_id IS NOT NULL)
                ORDER BY joined DESC, r.name COLLATE NOCASE
                """;
        List<Room> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readRoom(rs));
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    private Room roomInternal(int roomId, int userId) throws SQLException {
        String sql = """
                SELECT r.id, r.name, r.owner_id, COALESCE(ou.display_name, 'Server') AS owner_display,
                       r.is_private, r.is_default,
                       (SELECT COUNT(*) FROM room_members m2 WHERE m2.room_id = r.id) AS member_count,
                       CASE WHEN m.user_id IS NULL THEN 0 ELSE 1 END AS joined,
                       COALESCE(m.role, '') AS role
                FROM rooms r
                LEFT JOIN users ou ON ou.id = r.owner_id
                LEFT JOIN room_members m ON m.room_id = r.id AND m.user_id = ?
                WHERE r.id = ? AND r.deleted_at IS NULL
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setInt(2, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readRoom(rs) : null;
            }
        }
    }

    private static Room readRoom(ResultSet rs) throws SQLException {
        int ownerId = rs.getInt("owner_id");
        if (rs.wasNull()) ownerId = 0;
        return new Room(
                rs.getInt("id"),
                rs.getString("name"),
                ownerId,
                rs.getString("owner_display"),
                rs.getInt("is_private") != 0,
                rs.getInt("is_default") != 0,
                rs.getInt("member_count"),
                rs.getInt("joined") != 0,
                rs.getString("role"));
    }

    public synchronized String roleOf(int roomId, int userId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT r.owner_id, m.role
                FROM rooms r
                LEFT JOIN room_members m ON m.room_id = r.id AND m.user_id = ?
                WHERE r.id = ? AND r.deleted_at IS NULL
                """)) {
            ps.setInt(1, userId);
            ps.setInt(2, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                int ownerId = rs.getInt("owner_id");
                if (!rs.wasNull() && ownerId == userId) return "owner";
                String role = rs.getString("role");
                return role == null ? null : role;
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized boolean isMember(int roomId, int userId) throws DbException {
        return roleOf(roomId, userId) != null;
    }

    public synchronized boolean isBanned(int roomId, int userId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM room_bans WHERE room_id = ? AND user_id = ?")) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void joinRoom(int roomId, int userId) throws DbException {
        String role = roleOf(roomId, userId);
        if (role == null) role = "member";
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO room_members(room_id, user_id, role, joined_at) VALUES(?, ?, ?, ?)")) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            ps.setString(3, role);
            ps.setLong(4, now());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void leaveRoom(int roomId, int userId) throws DbException {
        if ("owner".equals(roleOf(roomId, userId))) return;
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM room_members WHERE room_id = ? AND user_id = ?")) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void addMember(int roomId, int userId) throws DbException {
        joinRoom(roomId, userId);
    }

    public synchronized void kick(int roomId, int targetId, boolean ban, int byUserId) throws DbException {
        if ("owner".equals(roleOf(roomId, targetId))) {
            throw new DbException("BAD_INPUT", "Không thể mời chủ phòng ra khỏi phòng.");
        }
        try {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM room_members WHERE room_id = ? AND user_id = ?")) {
                    ps.setInt(1, roomId);
                    ps.setInt(2, targetId);
                    ps.executeUpdate();
                }
                if (ban) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT OR REPLACE INTO room_bans(room_id, user_id, banned_by, banned_at) VALUES(?, ?, ?, ?)")) {
                        ps.setInt(1, roomId);
                        ps.setInt(2, targetId);
                        ps.setInt(3, byUserId);
                        ps.setLong(4, now());
                        ps.executeUpdate();
                    }
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void unban(int roomId, int userId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM room_bans WHERE room_id = ? AND user_id = ?")) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized List<Member> members(int roomId) throws DbException {
        String sql = """
                SELECT u.id, u.username, u.display_name, m.role
                FROM room_members m JOIN users u ON u.id = m.user_id
                WHERE m.room_id = ?
                ORDER BY CASE m.role WHEN 'owner' THEN 0 ELSE 1 END, u.display_name COLLATE NOCASE
                """;
        List<Member> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Member(rs.getInt("id"), rs.getString("username"),
                            rs.getString("display_name"), rs.getString("role")));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized List<Member> bans(int roomId) throws DbException {
        String sql = """
                SELECT u.id, u.username, u.display_name
                FROM room_bans b JOIN users u ON u.id = b.user_id
                WHERE b.room_id = ?
                ORDER BY u.display_name COLLATE NOCASE
                """;
        List<Member> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Member(rs.getInt("id"), rs.getString("username"),
                            rs.getString("display_name"), ""));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized void softDeleteRoom(int roomId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE rooms SET deleted_at = ?, is_default = 0 WHERE id = ? AND deleted_at IS NULL")) {
            ps.setLong(1, now());
            ps.setInt(2, roomId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized String roomName(int roomId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT name FROM rooms WHERE id = ?")) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "Phòng #" + roomId;
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized int defaultRoomId() throws DbException {
        try {
            return queryInt("SELECT id FROM rooms WHERE is_default = 1 AND deleted_at IS NULL LIMIT 1");
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    // ---------------------------------------------------------------- messages
    public synchronized Message addMessage(int roomId, int userId, String body) throws DbException {
        String sender = displayName(userId);
        long ts = now();
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO messages(room_id, user_id, body, created_at) VALUES(?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            ps.setString(3, body);
            ps.setLong(4, ts);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) {
                    return new Message(rs.getLong(1), roomId, userId, sender, body, ts, false);
                }
            }
            throw new DbException("DB", "Không lưu được tin nhắn.");
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized Page messagesBefore(int roomId, long beforeId, int limit) throws DbException {
        limit = Math.max(1, Math.min(100, limit));
        String sql = """
                SELECT m.id, m.room_id, m.user_id,
                       COALESCE(u.display_name, 'Người dùng đã xoá') AS sender,
                       m.body, m.created_at, m.deleted_at
                FROM messages m LEFT JOIN users u ON u.id = m.user_id
                WHERE m.room_id = ?
                """ + (beforeId > 0 ? " AND m.id < ?" : "") + " ORDER BY m.id DESC LIMIT ?";
        List<Message> desc = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            ps.setInt(i++, roomId);
            if (beforeId > 0) ps.setLong(i++, beforeId);
            ps.setInt(i, limit + 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) desc.add(readMessage(rs));
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
        boolean more = desc.size() > limit;
        if (more) desc.remove(desc.size() - 1);
        Collections.reverse(desc);
        return new Page(desc, more);
    }

    public synchronized Message message(long msgId) throws DbException {
        String sql = """
                SELECT m.id, m.room_id, m.user_id,
                       COALESCE(u.display_name, 'Người dùng đã xoá') AS sender,
                       m.body, m.created_at, m.deleted_at
                FROM messages m LEFT JOIN users u ON u.id = m.user_id
                WHERE m.id = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, msgId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readMessage(rs) : null;
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    private static Message readMessage(ResultSet rs) throws SQLException {
        int userId = rs.getInt("user_id");
        if (rs.wasNull()) userId = 0;
        long del = rs.getLong("deleted_at");
        boolean deleted = !rs.wasNull();
        return new Message(rs.getLong("id"), rs.getInt("room_id"), userId,
                rs.getString("sender"), rs.getString("body"), rs.getLong("created_at"), deleted);
    }

    public synchronized void softDeleteMessage(long msgId, int byUserId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE messages SET deleted_at = ?, deleted_by = ? WHERE id = ? AND deleted_at IS NULL")) {
            ps.setLong(1, now());
            if (byUserId > 0) ps.setInt(2, byUserId);
            else ps.setNull(2, Types.INTEGER);
            ps.setLong(3, msgId);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized int hardDeleteMessage(long msgId) throws DbException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM messages WHERE id = ? AND deleted_at IS NOT NULL")) {
            ps.setLong(1, msgId);
            return ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized int hardDeleteSoftDeletedMessages() throws DbException {
        int n = 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM messages WHERE deleted_at IS NOT NULL")) {
            n = ps.executeUpdate();
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
        return n;
    }

    public synchronized int hardDeleteSoftDeletedRooms() throws DbException {
        int n = 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id FROM rooms WHERE deleted_at IS NOT NULL")) {
            List<Integer> ids = new ArrayList<>();
            while (rs.next()) ids.add(rs.getInt(1));
            for (int id : ids) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM rooms WHERE id = ?")) {
                    ps.setInt(1, id);
                    n += ps.executeUpdate();
                }
            }
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
        return n;
    }

    // -------------------------------------------------------------- moderation
    public synchronized List<AdminUser> adminUsers() throws DbException {
        String sql = "SELECT id, username, display_name, created_at, last_seen_at FROM users ORDER BY id";
        List<AdminUser> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long seen = rs.getLong("last_seen_at");
                if (rs.wasNull()) seen = 0;
                out.add(new AdminUser(rs.getInt("id"), rs.getString("username"),
                        rs.getString("display_name"), rs.getLong("created_at"), seen));
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized List<AdminRoom> adminRooms() throws DbException {
        String sql = """
                SELECT r.id, r.name, COALESCE(ou.display_name, '—') AS owner,
                       r.is_private, r.created_at, r.deleted_at,
                       (SELECT COUNT(*) FROM room_members m WHERE m.room_id = r.id) AS members,
                       (SELECT COUNT(*) FROM messages ms WHERE ms.room_id = r.id) AS messages
                FROM rooms r LEFT JOIN users ou ON ou.id = r.owner_id
                ORDER BY CASE WHEN r.deleted_at IS NULL THEN 0 ELSE 1 END, r.id DESC
                """;
        List<AdminRoom> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long del = rs.getLong("deleted_at");
                boolean deleted = !rs.wasNull();
                out.add(new AdminRoom(rs.getInt("id"), rs.getString("name"), rs.getString("owner"),
                        rs.getInt("is_private") != 0, rs.getInt("members"), rs.getInt("messages"),
                        rs.getLong("created_at"), deleted));
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    public synchronized List<AdminMessage> latestMessages(int limit) throws DbException {
        String sql = """
                SELECT m.id, m.room_id, r.name AS room_name,
                       COALESCE(u.display_name, 'Người dùng đã xoá') AS sender,
                       m.body, m.created_at, m.deleted_at
                FROM messages m JOIN rooms r ON r.id = m.room_id
                LEFT JOIN users u ON u.id = m.user_id
                ORDER BY m.id DESC LIMIT ?
                """;
        List<AdminMessage> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long del = rs.getLong("deleted_at");
                    boolean deleted = !rs.wasNull();
                    out.add(new AdminMessage(rs.getLong("id"), rs.getInt("room_id"),
                            rs.getString("room_name"), rs.getString("sender"), rs.getString("body"),
                            rs.getLong("created_at"), deleted));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new DbException("DB", ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers
    private int queryInt(String sql) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static boolean isUnique(SQLException ex) {
        String m = ex.getMessage();
        return m != null && m.contains("UNIQUE constraint failed");
    }

    private static String normUser(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ");
    }

    private static String normDisplay(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ");
    }

    private static String normRoom(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ");
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static String hashPassword(String password) throws Exception {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] hash = pbkdf2(password, salt, PBKDF2_ITERATIONS);
        return "pbkdf2_sha256$" + PBKDF2_ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(hash);
    }

    private static boolean verifyPassword(String password, String stored) {
        try {
            String[] p = stored.split("\\$");
            if (p.length != 4 || !"pbkdf2_sha256".equals(p[0])) return false;
            int iterations = Integer.parseInt(p[1]);
            byte[] salt = Base64.getDecoder().decode(p[2]);
            byte[] expected = Base64.getDecoder().decode(p[3]);
            byte[] actual = pbkdf2(password, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception ex) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) throws Exception {
        KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    @Override public synchronized void close() {
        try {
            conn.close();
        } catch (SQLException ignored) { }
    }
}
