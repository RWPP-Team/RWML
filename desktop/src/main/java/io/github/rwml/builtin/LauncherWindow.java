/*
 * Copyright (c) 2026 RWPP-Team. All rights reserved.
 *
 * Licensed under the RWPP-Team Shield License 1.0.0.
 * Full license text: https://github.com/RWPP-Team/RWML/blob/master/LICENSE.md
 */

package io.github.rwml.builtin;

import io.github.rwml.api.ProgressListener;
import io.github.rwml.api.i18n.Messages;
import io.github.rwml.api.ui.UiHooks;
import io.github.rwml.api.ui.UiHost;
import io.github.rwml.desktop.JvmLaunchSettings;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import java.awt.BorderLayout;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

/** 在工作线程准备扩展和游戏期间，宿主引导界面保持可用。 */
public final class LauncherWindow {
    @FunctionalInterface
    public interface Startup {
        void run(ProgressListener progress) throws Exception;
    }

    private final UiHost host;
    private final Startup startup;
    private final Path jvmSettings;
    private final Messages messages;
    private final JFrame window = new JFrame();
    private final JLabel status = new JLabel();
    private final JTextArea log = new JTextArea(10, 60);
    private final JScrollPane diagnostics = new JScrollPane(log);
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final JButton start = new JButton();
    private final JButton extensions = new JButton();
    private final JButton launchOptions = new JButton();
    private final JButton language = new JButton();
    private final JButton restart = new JButton();
    private final JButton exit = new JButton();
    private final JButton updateNotice = new JButton();
    private int pendingUpdates;
    private int updateRequest;
    private boolean busy;
    private boolean failed;

    private LauncherWindow(UiHost host, Path jvmSettings, Startup startup, Throwable failure, CountDownLatch closed) {
        this.host = host;
        this.startup = startup;
        this.jvmSettings = jvmSettings;
        this.messages = host.services().messages();
        failed = failure != null;
        JPanel content = new JPanel(new BorderLayout(12, 12));
        content.setBorder(new javax.swing.border.EmptyBorder(20, 20, 20, 20));
        JPanel heading = new JPanel(new java.awt.GridLayout(0, 1, 0, 8));
        JLabel headline = new JLabel("RWML");
        headline.setFont(headline.getFont().deriveFont(java.awt.Font.BOLD, 24));
        heading.add(headline);
        heading.add(status);
        JTextField directory = new JTextField(host.services().extensions().directory().toString());
        directory.setEditable(false);
        heading.add(directory);
        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.add(heading, BorderLayout.CENTER);
        top.add(progress, BorderLayout.SOUTH);
        content.add(top, BorderLayout.NORTH);
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        content.add(diagnostics, BorderLayout.CENTER);
        JPanel actions = new JPanel();
        updateNotice.setVisible(false);
        updateNotice.addActionListener(event -> new ExtensionManagementWindow(window, host, true).setVisible(true));
        actions.add(updateNotice);
        for (JButton button : new JButton[]{start, extensions, launchOptions, language, restart, exit}) { actions.add(button); }
        content.add(actions, BorderLayout.SOUTH);
        start.addActionListener(event -> start());
        exit.addActionListener(event -> window.dispose());
        extensions.addActionListener(event -> new ExtensionManagementWindow(window, host).setVisible(true));
        launchOptions.addActionListener(event -> editLaunchOptions());
        language.addActionListener(event -> chooseLanguage());
        restart.addActionListener(event -> {
            try { host.restart(); }
            catch (RuntimeException error) { error(error); }
        });
        AutoCloseable changes = host.services().hooks().subscribe(UiHooks.EXTENSIONS_CHANGED,
            SwingUtilities::invokeLater, ignored -> { labels(); checkRepositoryUpdates(); });
        AutoCloseable languages = host.services().hooks().subscribe(UiHooks.LANGUAGE_CHANGED,
            SwingUtilities::invokeLater, ignored -> labels());
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                try { changes.close(); languages.close(); }
                catch (Exception error) { System.err.println("[rwml] Cannot close UI subscription: " + error); }
                closed.countDown();
            }
        });
        if (failure != null) { appendFailure(failure); }
        labels();
        window.setContentPane(content);
        window.pack();
        window.setMinimumSize(new java.awt.Dimension(700, 380));
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        if (host.services().extensions().versionSelectionRequired()) {
            new ExtensionManagementWindow(window, host).setVisible(true);
        }
        checkRepositoryUpdates();
    }

    /**
     * 后台读取仓库目录并标记可更新的扩展。
     *
     * <p>目录读取只在后台线程发生，失败时静默保留原有界面：仓库不可达不应妨碍启动游戏。</p>
     */
    private void checkRepositoryUpdates() {
        if (!host.services().hasRepository()) {
            return;
        }
        int request = ++updateRequest;
        Thread check = new Thread(() -> {
            int count;
            try {
                count = host.services().repository()
                    .updates(host.services().extensions().entries()).size();
            } catch (Exception failure) {
                System.err.println("[rwml] Cannot check extension updates: " + failure);
                return;
            }
            int pending = count;
            SwingUtilities.invokeLater(() -> {
                if (!window.isDisplayable() || request != updateRequest) {
                    return;
                }
                pendingUpdates = pending;
                labels();
            });
        }, "rwml-repository-check");
        check.setDaemon(true);
        check.start();
    }

    /** 调用任何扩展代码前先创建引导流程；调用线程不会运行在 EDT 上。 */
    public static void launch(UiHost host, Path jvmSettings, Startup startup) {
        boolean unresolved = host.services().extensions().versionSelectionRequired();
        if (GraphicsEnvironment.isHeadless() || (host.arguments().contains("--rwml-no-launcher") && !unresolved)) {
            if (unresolved) { throw new IllegalStateException("Select extension versions in the RWML launcher."); }
            try {
                startup.run((percent, message) -> System.out.println("[rwml] " + percent + "% " + message));
            } catch (Exception failure) {
                throw new IllegalStateException("RWML startup failed", failure);
            }
            return;
        }
        if (SwingUtilities.isEventDispatchThread()) { throw new IllegalStateException("Bootstrap must start off EDT"); }
        CountDownLatch closed = new CountDownLatch(1);
        try {
            SwingUtilities.invokeAndWait(() -> new LauncherWindow(host, jvmSettings, startup, null, closed));
            closed.await();
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (Exception failure) { throw new IllegalStateException("Cannot show RWML bootstrap", failure); }
    }

    /** 也处理初次交接后游戏线程中发生的转换失败。 */
    public static void recover(UiHost host, Path jvmSettings, Throwable failure) {
        if (GraphicsEnvironment.isHeadless()) { failure.printStackTrace(System.err); return; }
        SwingUtilities.invokeLater(() -> new LauncherWindow(host, jvmSettings, null, failure, new CountDownLatch(1)));
    }

    private void start() {
        if (busy || failed || startup == null || host.services().extensions().restartRequired()
            || host.services().extensions().versionSelectionRequired()) { return; }
        busy = true;
        labels();
        new Thread(() -> {
            try {
                startup.run((percent, message) -> SwingUtilities.invokeLater(() -> {
                    if (!window.isDisplayable()) { return; }
                    progress.setIndeterminate(percent <= 0);
                    progress.setValue(Math.max(0, Math.min(100, percent)));
                    log.append(percent + "% " + message + "\n");
                    log.setCaretPosition(log.getDocument().getLength());
                }));
                SwingUtilities.invokeLater(window::dispose);
            } catch (Throwable failure) {
                SwingUtilities.invokeLater(() -> {
                    failed = true;
                    busy = false;
                    appendFailure(failure);
                    labels();
                    window.setVisible(true);
                    window.toFront();
                });
            }
        }, "rwml-bootstrap").start();
    }

    private void labels() {
        window.setTitle(messages.text("launcher.title"));
        diagnostics.setBorder(javax.swing.BorderFactory.createTitledBorder(messages.text("launcher.diagnostics")));
        boolean changed = host.services().extensions().restartRequired();
        boolean pending = host.services().extensions().versionSelectionRequired();
        status.setText(messages.text(busy ? "launcher.loading" : failed
            ? changed ? "launcher.extensionFailure" : "launcher.bootFailure"
            : changed ? "extensions.changed" : pending ? "extensions.chooseVersionRequired" : "launcher.subtitle"));
        start.setText(messages.text("launcher.start"));
        start.setEnabled(!busy && !failed && !changed && !pending && startup != null);
        extensions.setText(messages.text("extensions.title"));
        launchOptions.setText(messages.text("launcher.jvmOptions"));
        updateNotice.setText(messages.text("extensions.updatesAvailable", pendingUpdates));
        updateNotice.setVisible(pendingUpdates > 0);
        updateNotice.setEnabled(!busy);
        language.setText(messages.text("language.title"));
        restart.setText(messages.text("launcher.restart"));
        exit.setText(messages.text("launcher.exit"));
        extensions.setEnabled(!busy);
        launchOptions.setEnabled(!busy);
        language.setEnabled(!busy);
        restart.setEnabled(!busy);
        exit.setEnabled(!busy);
        progress.setVisible(busy);
        window.setDefaultCloseOperation(busy ? JFrame.DO_NOTHING_ON_CLOSE : JFrame.DISPOSE_ON_CLOSE);
    }

    private void appendFailure(Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        log.append(text.toString());
        System.err.print(text);
    }

    private void chooseLanguage() {
        String[] tags = {"system", "en", "zh"};
        String[] names = {messages.text("language.system"), messages.text("language.en"), messages.text("language.zh")};
        Object selected = JOptionPane.showInputDialog(window, messages.text("language.title"),
            messages.text("language.title"), JOptionPane.PLAIN_MESSAGE, null, names,
            names[Math.max(0, Arrays.asList(tags).indexOf(messages.language()))]);
        if (selected == null) { return; }
        try { messages.language(tags[Arrays.asList(names).indexOf(selected)]); }
        catch (IOException failure) { error(failure); }
    }

    private void editLaunchOptions() {
        JvmLaunchSettings current;
        try { current = JvmLaunchSettings.load(jvmSettings); }
        catch (IOException failure) {
            error(failure);
            current = new JvmLaunchSettings(0, 0, 0);
        }
        JTextField maximum = memoryField(current.maximumHeap());
        JTextField initial = memoryField(current.initialHeap());
        JTextField stack = memoryField(current.threadStack());
        JPanel fields = new JPanel(new java.awt.GridLayout(0, 2, 8, 8));
        fields.add(new JLabel(messages.text("launcher.jvmMaxHeap")));
        fields.add(maximum);
        fields.add(new JLabel(messages.text("launcher.jvmInitialHeap")));
        fields.add(initial);
        fields.add(new JLabel(messages.text("launcher.jvmThreadStack")));
        fields.add(stack);
        JPanel form = new JPanel(new BorderLayout(0, 12));
        form.add(new JLabel(messages.text("launcher.jvmHint")), BorderLayout.NORTH);
        form.add(fields, BorderLayout.CENTER);
        Object[] buttons = {messages.text("launcher.jvmSave"), messages.text("common.cancel")};
        while (JOptionPane.showOptionDialog(window, form, messages.text("launcher.jvmOptions"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, buttons, buttons[0]) == 0) {
            try {
                JvmLaunchSettings.parse(maximum.getText(), initial.getText(), stack.getText()).save(jvmSettings);
                return;
            } catch (IllegalArgumentException invalid) {
                error(new IllegalArgumentException(messages.text("launcher.jvmInvalid")));
            } catch (IOException failure) {
                error(failure);
                return;
            }
        }
    }

    private static JTextField memoryField(int value) {
        return new JTextField(value == 0 ? "" : Integer.toString(value), 10);
    }

    private void error(Throwable failure) {
        JOptionPane.showMessageDialog(window, failure.getMessage(), messages.text("common.error"), JOptionPane.ERROR_MESSAGE);
    }
}
