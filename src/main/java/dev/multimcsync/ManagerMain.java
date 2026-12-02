package dev.multimcsync;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/**
 * Standalone desktop controller. Run with: java -cp MultiMCSync-0.1.0.jar dev.multimcsync.ManagerMain
 * The same JAR can also be installed as a Fabric mod.
 */
public final class ManagerMain {
    private static final int ACCOUNT_COUNT = 55;
    private static final int PAGE_SIZE = 6;
    private static final Color BG = new Color(17, 20, 27);
    private static final Color PANEL = new Color(27, 32, 42);
    private static final Color PANEL2 = new Color(35, 42, 54);
    private static final Color TEXT = new Color(235, 240, 248);
    private static final Color MUTED = new Color(151, 163, 181);
    private static final Color ACCENT = new Color(89, 151, 255);
    private static final Properties config = new Properties();
    private static final Account[] accounts = new Account[ACCOUNT_COUNT];

    private static JFrame frame;
    private static JPanel cards;
    private static JLabel pageLabel;
    private static JLabel globalStatus;
    private static JTextField launcherField;
    private static JTextField versionField;
    private static JTextField rootField;
    private static int page = 0;
    private static final ScheduledExecutorService PREVIEW_WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "MultiMCSync-Window-Preview"); t.setDaemon(true); return t;
    });
    private static final class WindowInfo {
        final long handle; final Rectangle bounds;
        WindowInfo(long handle, Rectangle bounds) { this.handle = handle; this.bounds = bounds; }
    }

    private static final class Account {
        final int index;
        String nick;
        Process launcher;
        final Set<ProcessHandle> children = ConcurrentHashMap.newKeySet();
        JLabel status;
        JLabel preview;
        JTextField nickField;
        volatile long windowHandle;
        volatile Rectangle windowBounds;
        Account(int index) {
            this.index = index;
            this.nick = config.getProperty("account." + (index + 1), String.format("Player%02d", index + 1));
        }
        boolean running() {
            children.removeIf(p -> !p.isAlive());
            return (launcher != null && launcher.isAlive()) || !children.isEmpty();
        }
    }

    public static void main(String[] args) {
        loadConfig();
        for (int i = 0; i < ACCOUNT_COUNT; i++) accounts[i] = new Account(i);
        SwingUtilities.invokeLater(ManagerMain::show);
    }

    private static Path configPath() {
        return Path.of(System.getenv().getOrDefault("APPDATA", System.getProperty("user.home")),
                "MultiMCSync", "manager.properties");
    }

    private static void loadConfig() {
        try {
            Path p = configPath();
            if (Files.exists(p)) try (InputStream in = Files.newInputStream(p)) { config.load(in); }
        } catch (Exception ignored) {}
    }

    private static void saveConfig() {
        try {
            Path p = configPath();
            Files.createDirectories(p.getParent());
            try (OutputStream out = Files.newOutputStream(p)) { config.store(out, "MultiMCSync Manager"); }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "Не удалось сохранить настройки: " + e.getMessage(),
                    "MultiMCSync", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void show() {
        frame = new JFrame("MultiMCSync Manager");
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                saveVisibleNicks();
                frame.dispose();
            }
        });
        frame.setMinimumSize(new Dimension(920, 700));
        frame.setSize(1120, 820);
        frame.setLocationRelativeTo(null);
        frame.getContentPane().setBackground(BG);
        frame.setLayout(new BorderLayout(0, 0));

        JPanel header = new JPanel(new BorderLayout(12, 8));
        header.setBackground(BG);
        header.setBorder(new EmptyBorder(18, 20, 12, 20));
        JPanel brand = new JPanel();
        brand.setOpaque(false);
        brand.setLayout(new BoxLayout(brand, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("MultiMCSync");
        title.setForeground(TEXT); title.setFont(new Font("Segoe UI", Font.BOLD, 25));
        JLabel subtitle = new JLabel("Управление игровыми экземплярами · до 55 аккаунтов");
        subtitle.setForeground(MUTED); subtitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        brand.add(title); brand.add(Box.createVerticalStrut(3)); brand.add(subtitle);
        globalStatus = new JLabel("  F6 в главном Minecraft включает синхронизацию");
        globalStatus.setForeground(new Color(170, 205, 255));
        globalStatus.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        header.add(brand, BorderLayout.WEST);
        header.add(globalStatus, BorderLayout.SOUTH);
        frame.add(header, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setBackground(BG);
        center.setBorder(new EmptyBorder(4, 20, 14, 20));
        JPanel settings = buildSettings();
        center.add(settings, BorderLayout.NORTH);

        cards = new JPanel(new GridLayout(3, 2, 12, 12));
        cards.setBackground(BG);
        center.add(cards, BorderLayout.CENTER);
        frame.add(center, BorderLayout.CENTER);
        frame.add(buildFooter(), BorderLayout.SOUTH);

        renderPage();
        frame.setVisible(true);
        new javax.swing.Timer(1000, e -> refreshStatuses()).start();
        PREVIEW_WORKER.scheduleWithFixedDelay(ManagerMain::refreshWindowPreviews, 1500, 1800, TimeUnit.MILLISECONDS);
    }

    private static JPanel buildSettings() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(PANEL);
        p.setBorder(new CompoundBorder(new LineBorder(new Color(55, 65, 82), 1, true),
                new EmptyBorder(12, 14, 12, 14)));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 8); c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 0;
        addLabel(p, c, 0, 0, "Legacy Launcher");
        launcherField = field(config.getProperty("launcher", ""));
        c.gridx = 1; c.gridy = 0; c.weightx = 1; p.add(launcherField, c);
        JButton browse = button("Обзор…", PANEL2);
        browse.addActionListener(e -> chooseLauncher());
        c.gridx = 2; c.weightx = 0; p.add(browse, c);

        addLabel(p, c, 0, 1, "Версия Minecraft");
        versionField = field(config.getProperty("version", "fabric-loader-26.2"));
        c.gridx = 1; c.gridy = 1; c.weightx = 1; p.add(versionField, c);
        JLabel hint = new JLabel("Укажи точное имя установленного профиля Fabric");
        hint.setForeground(MUTED); hint.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        c.gridx = 2; c.weightx = 0; p.add(hint, c);

        addLabel(p, c, 0, 2, "Папка экземпляров");
        rootField = field(config.getProperty("root", Path.of(System.getProperty("user.home"), "MultiMCSync-instances").toString()));
        c.gridx = 1; c.gridy = 2; c.weightx = 1; p.add(rootField, c);
        JButton save = button("Сохранить", ACCENT);
        save.addActionListener(e -> saveSettings());
        c.gridx = 2; c.weightx = 0; p.add(save, c);
        return p;
    }

    private static void addLabel(JPanel p, GridBagConstraints c, int x, int y, String value) {
        JLabel l = new JLabel(value); l.setForeground(MUTED); l.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        c.gridx = x; c.gridy = y; c.weightx = 0; p.add(l, c);
    }

    private static JPanel buildFooter() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(BG); p.setBorder(new EmptyBorder(0, 20, 16, 20));
        JPanel nav = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0)); nav.setOpaque(false);
        JButton prev = button("← Назад", PANEL2);
        JButton next = button("Вперёд →", PANEL2);
        pageLabel = new JLabel(); pageLabel.setForeground(TEXT); pageLabel.setFont(new Font("Segoe UI", Font.BOLD, 13));
        prev.addActionListener(e -> { saveVisibleNicks(); if (page > 0) { page--; renderPage(); } });
        next.addActionListener(e -> { saveVisibleNicks(); if (page < pageCount() - 1) { page++; renderPage(); } });
        nav.add(prev); nav.add(pageLabel); nav.add(next);
        JPanel bulk = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); bulk.setOpaque(false);
        JButton launchPage = button("Запустить эти 6", new Color(45, 125, 91));
        launchPage.addActionListener(e -> launchCurrentPage());
        JButton launchAll = button("Запустить все 55", new Color(45, 125, 91));
        launchAll.addActionListener(e -> launchAllAccounts());
        JButton stopAll = button("Остановить все", new Color(133, 62, 69));
        stopAll.addActionListener(e -> stopAllAccounts());
        bulk.add(launchPage); bulk.add(launchAll); bulk.add(stopAll);
        p.add(nav, BorderLayout.CENTER); p.add(bulk, BorderLayout.EAST);
        return p;
    }

    private static int pageCount() { return (ACCOUNT_COUNT + PAGE_SIZE - 1) / PAGE_SIZE; }

    private static void renderPage() {
        cards.removeAll();
        int start = page * PAGE_SIZE;
        for (int i = start; i < Math.min(start + PAGE_SIZE, ACCOUNT_COUNT); i++) cards.add(accountCard(accounts[i]));
        while (cards.getComponentCount() < PAGE_SIZE) cards.add(emptyCard());
        pageLabel.setText("Страница " + (page + 1) + " / " + pageCount() + "   ·   аккаунты " +
                (start + 1) + "–" + Math.min(start + PAGE_SIZE, ACCOUNT_COUNT));
        cards.revalidate(); cards.repaint();
    }

    private static JPanel accountCard(Account a) {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBackground(PANEL);
        p.setBorder(new CompoundBorder(new LineBorder(new Color(55, 65, 82), 1, true),
                new EmptyBorder(10, 12, 10, 12)));
        JPanel top = new JPanel(new BorderLayout()); top.setOpaque(false);
        JLabel id = new JLabel(String.format("АККАУНТ %02d", a.index + 1));
        id.setForeground(MUTED); id.setFont(new Font("Segoe UI", Font.BOLD, 11));
        a.status = new JLabel(a.running() ? "● Запущен" : "● Не запущен");
        a.status.setForeground(a.running() ? new Color(105, 220, 157) : MUTED);
        a.status.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        top.add(id, BorderLayout.WEST); top.add(a.status, BorderLayout.EAST);

        JPanel previewPanel = new JPanel(new BorderLayout());
        previewPanel.setBackground(new Color(18, 25, 35));
        previewPanel.setBorder(new LineBorder(new Color(45, 57, 74), 1, true));
        previewPanel.setPreferredSize(new Dimension(300, 116));
        a.preview = new JLabel("Окно Minecraft не найдено", SwingConstants.CENTER);
        a.preview.setForeground(new Color(179, 192, 211));
        a.preview.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        previewPanel.add(a.preview, BorderLayout.CENTER);

        JPanel nickRow = new JPanel(new BorderLayout(8, 0)); nickRow.setOpaque(false);
        JLabel nickLabel = new JLabel("Ник"); nickLabel.setForeground(MUTED);
        a.nickField = field(a.nick);
        a.nickField.setToolTipText("Имя offline/пиратского аккаунта Legacy Launcher");
        nickRow.add(nickLabel, BorderLayout.WEST); nickRow.add(a.nickField, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 7, 0)); actions.setOpaque(false);
        JButton launch = button("Запустить", ACCENT);
        JButton focus = button("Открыть окно", new Color(61, 93, 132));
        JButton stop = button("Остановить", new Color(133, 62, 69));
        launch.addActionListener(e -> { saveNick(a); launch(a); });
        focus.addActionListener(e -> focusAccount(a));
        stop.addActionListener(e -> stop(a));
        actions.add(launch); actions.add(focus); actions.add(stop);

        p.add(top, BorderLayout.NORTH); p.add(previewPanel, BorderLayout.CENTER);
        JPanel bottom = new JPanel(); bottom.setOpaque(false); bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(nickRow); bottom.add(Box.createVerticalStrut(8)); bottom.add(actions);
        p.add(bottom, BorderLayout.SOUTH);
        return p;
    }

    private static JPanel emptyCard() {
        JPanel p = new JPanel(new GridBagLayout()); p.setBackground(BG);
        p.setBorder(new DashedBorder(new Color(52, 62, 77)));
        JLabel l = new JLabel("Свободный слот"); l.setForeground(new Color(80, 91, 108)); p.add(l);
        return p;
    }

    private static final class DashedBorder extends AbstractBorder {
        private final Color color;
        DashedBorder(Color c) { color = c; }
        @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setColor(color); g2.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{5,5}, 0));
            g2.drawRoundRect(x, y, w-1, h-1, 12, 12); g2.dispose();
        }
    }

    private static JTextField field(String value) {
        JTextField f = new JTextField(value);
        f.setBackground(new Color(16, 21, 29)); f.setForeground(TEXT); f.setCaretColor(TEXT);
        f.setBorder(new CompoundBorder(new LineBorder(new Color(58, 70, 89), 1, true), new EmptyBorder(7, 9, 7, 9)));
        f.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        return f;
    }

    private static JButton button(String text, Color color) {
        JButton b = new JButton(text); b.setForeground(Color.WHITE); b.setBackground(color);
        b.setFocusPainted(false); b.setBorder(new EmptyBorder(8, 13, 8, 13));
        b.setFont(new Font("Segoe UI", Font.BOLD, 11)); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }

    private static void chooseLauncher() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Выбери исполняемый файл Legacy Launcher");
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION)
            launcherField.setText(chooser.getSelectedFile().getAbsolutePath());
    }

    private static void saveSettings() {
        config.setProperty("launcher", launcherField.getText().trim());
        config.setProperty("version", versionField.getText().trim());
        config.setProperty("root", rootField.getText().trim());
        saveVisibleNicks();
        saveConfig();
        globalStatus.setText("Настройки сохранены");
    }

    private static void saveNick(Account a) {
        if (a.nickField != null) a.nick = a.nickField.getText().trim();
        if (a.nick.isBlank()) a.nick = "Player" + (a.index + 1);
        config.setProperty("account." + (a.index + 1), a.nick);
    }

    private static void saveVisibleNicks() {
        for (int i = page * PAGE_SIZE; i < Math.min((page + 1) * PAGE_SIZE, ACCOUNT_COUNT); i++) saveNick(accounts[i]);
        saveConfig();
    }

    private static void launchCurrentPage() {
        saveVisibleNicks();
        final int end = Math.min((page + 1) * PAGE_SIZE, ACCOUNT_COUNT);
        final int[] cursor = {page * PAGE_SIZE};
        javax.swing.Timer timer = new javax.swing.Timer(4000, null);
        timer.addActionListener(event -> {
            while (cursor[0] < end) {
                Account a = accounts[cursor[0]++];
                if (!a.running()) { launch(a); return; }
            }
            timer.stop();
        });
        timer.setInitialDelay(0);
        timer.start();
    }

    private static void launchAllAccounts() {
        saveVisibleNicks();
        int answer = JOptionPane.showConfirmDialog(frame,
                "Запустить последовательно до 55 отдельных клиентов Minecraft? Это может сильно нагрузить компьютер.",
                "Запуск всех аккаунтов", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) return;
        final int[] cursor = {0};
        globalStatus.setText("Подготовка запуска аккаунтов…");
        javax.swing.Timer timer = new javax.swing.Timer(6000, null);
        timer.addActionListener(event -> {
            while (cursor[0] < ACCOUNT_COUNT && accounts[cursor[0]].running()) cursor[0]++;
            if (cursor[0] >= ACCOUNT_COUNT) {
                timer.stop();
                globalStatus.setText("Запуск завершён: проверь статусы аккаунтов");
                return;
            }
            Account next = accounts[cursor[0]++];
            saveNick(next);
            launch(next);
            globalStatus.setText("Запуск аккаунта " + cursor[0] + " из " + ACCOUNT_COUNT);
        });
        timer.setInitialDelay(0);
        timer.start();
    }

    private static void stopAllAccounts() {
        int answer = JOptionPane.showConfirmDialog(frame,
                "Остановить все процессы Minecraft, запущенные этим менеджером?",
                "Остановка всех аккаунтов", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) return;
        for (Account a : accounts) stop(a);
        globalStatus.setText("Команда остановки отправлена всем аккаунтам");
    }

    private static void launch(Account a) {
        String exe = launcherField.getText().trim();
        String version = versionField.getText().trim();
        if (exe.isBlank() || !Files.isRegularFile(Path.of(exe))) {
            JOptionPane.showMessageDialog(frame, "Сначала укажи файл Legacy Launcher (.exe).", "Не задан лаунчер", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (version.isBlank()) {
            JOptionPane.showMessageDialog(frame, "Укажи точное имя установленного профиля Fabric 26.2.", "Не задана версия", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            Path root = Path.of(rootField.getText().trim()).toAbsolutePath();
            Path gameDir = root.resolve(String.format("account-%02d", a.index + 1));
            Files.createDirectories(gameDir);
            Path settingsFile = root.resolve("launcher-settings").resolve(String.format("account-%02d.json", a.index + 1));
            Files.createDirectories(settingsFile.getParent());
            Path modsSource = root.resolve("mods-template");
            if (Files.isDirectory(modsSource)) copyMods(modsSource, gameDir.resolve("mods"));

            List<String> cmd = new ArrayList<>();
            cmd.add(exe);
            cmd.add("--settings"); cmd.add(settingsFile.toString());
            cmd.add("--directory"); cmd.add(gameDir.toString());
            cmd.add("--username"); cmd.add(a.nick);
            cmd.add("--usertype"); cmd.add("plain");
            cmd.add("--version"); cmd.add(version);
            cmd.add("--window"); cmd.add("1280;720");
            cmd.add("--fullscreen"); cmd.add("false");
            cmd.add("--launch");
            a.launcher = new ProcessBuilder(cmd).directory(Path.of(exe).getParent().toFile()).start();
            a.children.clear();
            ProcessHandle rootHandle = a.launcher.toHandle();
            a.children.add(rootHandle);
            ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "MCSync-Account-Watcher-" + a.index); t.setDaemon(true); return t;
            });
            watcher.scheduleAtFixedRate(() -> {
                rootHandle.descendants().forEach(a.children::add);
                a.children.removeIf(ph -> !ph.isAlive());
                if (!rootHandle.isAlive() && a.children.isEmpty()) watcher.shutdown();
                SwingUtilities.invokeLater(() -> updateStatus(a));
            }, 0, 1, TimeUnit.SECONDS);
            updateStatus(a);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(frame, "Не удалось запустить аккаунт " + (a.index + 1) + ":\n" + ex.getMessage(),
                    "Ошибка запуска", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void copyMods(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        try (var stream = Files.list(from)) {
            for (Path source : stream.toList()) {
                Path target = to.resolve(source.getFileName());
                if (Files.isRegularFile(source)) Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void stop(Account a) {
        if (a.launcher != null) a.launcher.toHandle().descendants().forEach(ph -> { try { ph.destroy(); } catch (Exception ignored) {} });
        for (ProcessHandle ph : a.children) { try { if (ph.isAlive()) ph.destroy(); } catch (Exception ignored) {} }
        if (a.launcher != null && a.launcher.isAlive()) a.launcher.destroy();
        a.children.clear();
        a.launcher = null;
        updateStatus(a);
    }

    /** Finds the native Minecraft windows belonging to processes started by this manager. */
    private static Map<Integer, WindowInfo> findMinecraftWindows() {
        Map<Integer, WindowInfo> found = new HashMap<>();
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return found;
        Set<Long> pids = new TreeSet<>();
        for (Account a : accounts) {
            if (a.launcher != null) pids.add(a.launcher.pid());
            for (ProcessHandle child : a.children) if (child.isAlive()) pids.add(child.pid());
            if (a.launcher != null && a.launcher.isAlive())
                a.launcher.toHandle().descendants().forEach(ph -> pids.add(ph.pid()));
        }
        if (pids.isEmpty()) return found;
        String idList = String.join(",", pids.stream().map(String::valueOf).toList());
        String script = "$src='using System;using System.Runtime.InteropServices;public class MCSyncWin{[StructLayout(LayoutKind.Sequential)]public struct R{public int L,T,Rt,B;}[DllImport(\"user32.dll\")]public static extern bool GetWindowRect(IntPtr h,out R r);}';"
                + "Add-Type -TypeDefinition $src; $ids=@(" + idList + "); "
                + "Get-Process -ErrorAction SilentlyContinue | Where-Object {$ids -contains $_.Id -and $_.MainWindowHandle -ne 0} | "
                + "ForEach-Object {$r=New-Object 'MCSyncWin+R'; [MCSyncWin]::GetWindowRect($_.MainWindowHandle,[ref]$r)|Out-Null; "
                + "Write-Output ($_.Id.ToString()+'|'+$_.MainWindowHandle.ToInt64()+'|'+$r.L+'|'+$r.T+'|'+$r.Rt+'|'+$r.B)}";
        try {
            Process ps = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script)
                    .redirectErrorStream(true).start();
            if (!ps.waitFor(3, TimeUnit.SECONDS)) { ps.destroyForcibly(); return found; }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(ps.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] v = line.trim().split("\\|");
                    if (v.length != 6) continue;
                    try {
                        int pid = Integer.parseInt(v[0]); long hwnd = Long.parseLong(v[1]);
                        int left = Integer.parseInt(v[2]), top = Integer.parseInt(v[3]);
                        int right = Integer.parseInt(v[4]), bottom = Integer.parseInt(v[5]);
                        if (right > left && bottom > top) found.put(pid, new WindowInfo(hwnd, new Rectangle(left, top, right-left, bottom-top)));
                    } catch (NumberFormatException ignored) {}
                }
            }
        } catch (Exception ignored) {}
        return found;
    }

    private static void refreshWindowPreviews() {
        Map<Integer, WindowInfo> windows = findMinecraftWindows();
        for (Account a : accounts) {
            if (a.preview == null) continue;
            WindowInfo info = null;
            Set<Long> ids = new HashSet<>();
            if (a.launcher != null) ids.add(a.launcher.pid());
            for (ProcessHandle child : a.children) if (child.isAlive()) ids.add(child.pid());
            if (a.launcher != null && a.launcher.isAlive())
                a.launcher.toHandle().descendants().forEach(ph -> ids.add(ph.pid()));
            for (Long pid : ids) { info = windows.get(pid.intValue()); if (info != null) break; }
            if (info == null) {
                a.windowHandle = 0; a.windowBounds = null;
                SwingUtilities.invokeLater(() -> {
                    if (a.preview != null && a.windowHandle == 0) { a.preview.setIcon(null); a.preview.setText(a.running() ? "Окно ещё загружается…" : "Не запущен"); }
                });
                continue;
            }
            a.windowHandle = info.handle; a.windowBounds = info.bounds;
            try {
                Rectangle b = info.bounds;
                Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
                Rectangle clipped = b.intersection(new Rectangle(0, 0,
                        Toolkit.getDefaultToolkit().getScreenSize().width, Toolkit.getDefaultToolkit().getScreenSize().height));
                if (clipped.width < 40 || clipped.height < 40) continue;
                BufferedImage shot = new Robot().createScreenCapture(clipped);
                Image scaled = shot.getScaledInstance(290, 108, Image.SCALE_FAST);
                ImageIcon icon = new ImageIcon(scaled);
                SwingUtilities.invokeLater(() -> {
                    if (a.preview != null && a.windowHandle == info.handle) {
                        a.preview.setText(""); a.preview.setIcon(icon);
                    }
                });
            } catch (Exception ignored) {}
        }
    }

    private static void focusAccount(Account a) {
        long hwnd = a.windowHandle;
        if (hwnd == 0) {
            JOptionPane.showMessageDialog(frame, "Окно Minecraft ещё не найдено. Подожди загрузки клиента.",
                    "Окно не найдено", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String script = "Add-Type -Name MCSyncFocus -Namespace Native -MemberDefinition '[System.Runtime.InteropServices.DllImport(\"user32.dll\")] public static extern bool ShowWindow(System.IntPtr hWnd,int nCmdShow); [System.Runtime.InteropServices.DllImport(\"user32.dll\")] public static extern bool SetForegroundWindow(System.IntPtr hWnd);'; "
                + "[Native.MCSyncFocus]::ShowWindow([IntPtr]" + hwnd + ",9)|Out-Null; "
                + "[Native.MCSyncFocus]::SetForegroundWindow([IntPtr]" + hwnd + ")|Out-Null";
        try { new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script).start(); }
        catch (IOException ex) { JOptionPane.showMessageDialog(frame, ex.getMessage(), "Не удалось переключить окно", JOptionPane.ERROR_MESSAGE); }
    }

    private static void refreshStatuses() {
        for (Account a : accounts) updateStatus(a);
    }

    private static void updateStatus(Account a) {
        if (a.status == null) return;
        boolean running = a.running();
        a.status.setText(running ? "● Процесс запущен" : "● Не запущен");
        a.status.setForeground(running ? new Color(105, 220, 157) : MUTED);
    }
}
