package io.github.rwml.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JvmLaunchSettingsTest {
    @Test
    void savesAndClearsLauncherOverrides(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("data/jvm-options.properties");
        assertEquals(List.of(), JvmLaunchSettings.load(file).options());
        JvmLaunchSettings.parse(" 896 ", "128", "1024").save(file);
        assertEquals(List.of("-Xmx896m", "-Xms128m", "-Xss1024k"), JvmLaunchSettings.load(file).options());
        JvmLaunchSettings.parse("", "", "").save(file);
        assertEquals(List.of(), JvmLaunchSettings.load(file).options());
    }

    @Test
    void rejectsInconsistentOrNonNumericValues() {
        assertThrows(IllegalArgumentException.class, () -> JvmLaunchSettings.parse("512", "1024", ""));
        assertThrows(IllegalArgumentException.class, () -> JvmLaunchSettings.parse("512m", "", ""));
        assertThrows(IllegalArgumentException.class, () -> JvmLaunchSettings.parse("", "", "128"));
    }
}
