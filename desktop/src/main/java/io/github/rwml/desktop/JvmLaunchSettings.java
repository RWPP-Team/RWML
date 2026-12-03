package io.github.rwml.desktop;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Saved desktop JVM sizes. Zero leaves the corresponding launch option unset. */
public record JvmLaunchSettings(int maximumHeap, int initialHeap, int threadStack) {
    public JvmLaunchSettings {
        if (maximumHeap < 0 || initialHeap < 0 || threadStack < 0 || threadStack > 0 && threadStack < 256
            || maximumHeap > 0 && initialHeap > maximumHeap) {
            throw new IllegalArgumentException("Invalid JVM memory sizes");
        }
    }

    public static JvmLaunchSettings parse(String maximum, String initial, String stack) {
        return new JvmLaunchSettings(size(maximum), size(initial), size(stack));
    }

    public static JvmLaunchSettings load(Path file) throws IOException {
        if (Files.notExists(file)) return new JvmLaunchSettings(0, 0, 0);
        Properties values = new Properties();
        try (var input = Files.newInputStream(file)) {
            values.load(input);
            return parse(values.getProperty("maximumHeap", ""), values.getProperty("initialHeap", ""),
                values.getProperty("threadStack", ""));
        } catch (IllegalArgumentException failure) {
            throw new IOException("Cannot read JVM settings: " + file, failure);
        }
    }

    public void save(Path file) throws IOException {
        Properties values = new Properties();
        values.setProperty("maximumHeap", Integer.toString(maximumHeap));
        values.setProperty("initialHeap", Integer.toString(initialHeap));
        values.setProperty("threadStack", Integer.toString(threadStack));
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "jvm-options-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, "RWML desktop JVM options"); }
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public List<String> options() {
        List<String> options = new ArrayList<>(3);
        if (maximumHeap != 0) options.add("-Xmx" + maximumHeap + "m");
        if (initialHeap != 0) options.add("-Xms" + initialHeap + "m");
        if (threadStack != 0) options.add("-Xss" + threadStack + "k");
        return options;
    }

    private static int size(String text) {
        String value = text.trim();
        return value.isEmpty() ? 0 : Integer.parseInt(value);
    }
}
