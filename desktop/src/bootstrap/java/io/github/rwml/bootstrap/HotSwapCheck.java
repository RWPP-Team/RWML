/*
 * Copyright (c) 2026 RWPP-Team. All rights reserved.
 *
 * Licensed under the RWPP-Team Shield License 1.0.0.
 * Full license text: https://github.com/RWPP-Team/RWML/blob/master/LICENSE.md
 */

package io.github.rwml.bootstrap;

import java.io.File;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Probes the actual packaged agent on the selected Java executable before starting the host. */
public final class HotSwapCheck {
    private HotSwapCheck() {}

    static boolean supported(File javaHome, File agent) {
        File executable = Archives.javaExecutable(javaHome);
        if (executable == null) { return false; }
        Process child = null;
        try {
            child = new ProcessBuilder(Arrays.asList(executable.getAbsolutePath(),
                "-javaagent:" + agent.getAbsolutePath() + "=hot-swap-check",
                "-cp", agent.getAbsolutePath(), HotSwapCheck.class.getName()))
                .inheritIO().start();
            return child.waitFor(15, TimeUnit.SECONDS) && child.exitValue() == 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.io.IOException failure) {
            BootstrapLog.debug(failure);
            return false;
        } finally {
            if (child != null && child.isAlive()) { child.destroyForcibly(); }
        }
    }

    public static void main(String[] args) {
        if (!Boolean.getBoolean(Relauncher.AGENT_INSTALLED_PROPERTY)) { System.exit(1); }
    }

    static int requireDownload(int required, File javaHome) {
        String url = "https://adoptium.net/temurin/releases/?version=" + required;
        String message = "Java at " + javaHome + " cannot create the RWML agent with HotSwap support.\n"
            + "Download and install a Temurin JDK " + required + " or later, then launch RWML with that Java.\n"
            + url;
        BootstrapLog.error(message);
        try {
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    Object[] buttons = {"Download JDK", "Close"};
                    int option = javax.swing.JOptionPane.showOptionDialog(null, message, "RWML Java runtime",
                        javax.swing.JOptionPane.DEFAULT_OPTION, javax.swing.JOptionPane.ERROR_MESSAGE,
                        null, buttons, buttons[0]);
                    if (option == 0 && java.awt.Desktop.isDesktopSupported()) {
                        try { java.awt.Desktop.getDesktop().browse(java.net.URI.create(url)); }
                        catch (Exception failure) { BootstrapLog.debug(failure); }
                    }
                });
            }
        } catch (Exception | LinkageError failure) { BootstrapLog.debug(failure); }
        return 1;
    }
}
