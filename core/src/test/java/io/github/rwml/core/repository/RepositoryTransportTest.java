/*
 * Copyright (c) 2026 RWPP-Team. All rights reserved.
 *
 * Licensed under the RWPP-Team Shield License 1.0.0.
 * Full license text: https://github.com/RWPP-Team/RWML/blob/master/LICENSE.md
 */

package io.github.rwml.core.repository;

import io.github.rwml.api.extensions.ExtensionEntry;
import io.github.rwml.api.extensions.ExtensionLibrary;
import io.github.rwml.api.repository.InstallReport;
import io.github.rwml.api.repository.RepositoryException;
import io.github.rwml.api.repository.TransferListener;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证仓库传输层可在没有 java.net.http 的平台上完成读取与安装。 */
class RepositoryTransportTest {

    private static final URI INDEX = URI.create("https://registry.example/api/v1/index.json");
    private static final URI ARCHIVE = URI.create("https://registry.example/alpha.jar");

    @Test
    void stableAndPreviewInstallOnlyTheRequestedChannel(@TempDir Path temporary) throws Exception {
        var transport = new FakeTransport();
        var library = new RecordingLibrary();
        URI previewUrl = URI.create("https://registry.example/alpha-preview.jar");
        byte[] stable = zip(Map.of("META-INF/extension.properties", "id=io.example.alpha\nversion=2.0.0\n"));
        byte[] preview = zip(Map.of("META-INF/extension.properties", "id=io.example.alpha\nversion=2.1.0-beta.2\n"));
        transport.documents.put(ARCHIVE, stable);
        transport.documents.put(previewUrl, preview);
        transport.documents.put(INDEX, """
            {"extensions": [{"id":"io.example.alpha","version":"2.0.0","artifacts":[
              {"platform":"android","url":"%s","sha256":"%s","size":%d}]}],
             "previews":[{"id":"io.example.alpha","version":"2.1.0-beta.1"},
              {"id":"io.example.alpha","version":"2.1.0-beta.2","artifacts":[
              {"platform":"android","url":"%s","sha256":"%s","size":%d}]}]}
            """.formatted(ARCHIVE, hex(MessageDigest.getInstance("SHA-256").digest(stable)), stable.length,
                previewUrl, hex(MessageDigest.getInstance("SHA-256").digest(preview)), preview.length)
            .getBytes(StandardCharsets.UTF_8));
        RepositoryClient repository = client(transport, temporary, library);

        assertEquals("2.0.0", repository.install("io.example.alpha", TransferListener.NOOP).version());
        assertArrayEquals(stable, library.imported);
        assertThrows(RepositoryException.class, () -> repository.installPreview("io.example.alpha", "2.1.0-beta.1", null));
        assertEquals(0, transport.requests.getOrDefault(previewUrl, 0));
        assertEquals("2.1.0-beta.2", repository.installPreview("io.example.alpha", "2.1.0-beta.2", null).version());
        assertArrayEquals(preview, library.imported);
        assertEquals("2.0.0", repository.install("io.example.alpha", TransferListener.NOOP).version());
        assertArrayEquals(stable, library.imported);
    }

    @Test
    void splitInstallReusesUnchangedLibrariesAndRetiresOlderComposeParts(@TempDir Path data) throws Exception {
        var fake = new FakeTransport();
        var library = new RecordingLibrary();
        var app = zip(Map.of("META-INF/extension.properties",
            "id=io.example.alpha\nversion=2.0.0\nmainClass=example.App\n", "classes.dex", "app"));
        var old = zip(Map.of("androidx/fixture.class", "old", "classes.dex", "old dex"));
        var updated = zip(Map.of("androidx/fixture.class", "new", "classes.dex", "new dex"));
        var compose = URI.create("https://registry.example/compose.zip");
        fake.documents.put(ARCHIVE, app);
        fake.documents.put(compose, old);
        fake.documents.put(INDEX, splitIndex(app, compose, "1", old));
        Path temporary = data.resolve("repository-tmp");
        client(fake, temporary, library).install("io.example.alpha", TransferListener.NOOP);
        assertEquals(Map.of("classes.dex", "app", "classes2.dex", "old dex", "androidx/fixture.class", "old"),
            splitContents(library.imported));
        assertEquals(1, fake.requests.get(compose));

        client(fake, temporary, library).install("io.example.alpha", TransferListener.NOOP);
        assertEquals(1, fake.requests.get(compose));

        fake.documents.put(compose, updated);
        fake.documents.put(INDEX, splitIndex(app, compose, "2", updated));
        client(fake, temporary, library).install("io.example.alpha", TransferListener.NOOP);
        assertEquals(Map.of("classes.dex", "app", "classes2.dex", "new dex", "androidx/fixture.class", "new"),
            splitContents(library.imported));
        assertEquals(2, fake.requests.get(compose));
        try (var files = Files.walk(data.resolve("repository-parts"))) {
            assertEquals(1, files.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void variantSelectionRequiresExactlyOneNativeLibraryForTheSystem() throws Exception {
        var linux = new io.github.rwml.api.repository.ExtensionPart("skiko", "1", "linux-x64",
            "https://registry.example/linux.zip", "1".repeat(64), 128);
        var windows = new io.github.rwml.api.repository.ExtensionPart("skiko", "1", "windows-x64",
            "https://registry.example/windows.zip", "2".repeat(64), 128);
        assertEquals(List.of(windows), SplitExtensionArchive.select(List.of(linux, windows), "windows-x64"));
        assertThrows(RepositoryException.class, () -> SplitExtensionArchive.select(List.of(linux), "linux-arm64"));
        assertThrows(RepositoryException.class, () -> SplitExtensionArchive.select(List.of(linux, linux), "linux-x64"));
    }

    private static byte[] splitIndex(byte[] app, URI compose, String version, byte[] bytes) throws Exception {
        return """
            {"extensions":[{"id":"io.example.alpha","version":"2.0.0","platforms":["android"],
              "artifacts":[{"platform":"android","url":"%s","sha256":"%s","size":%d,
                "parts":[{"name":"compose","version":"%s","url":"%s","sha256":"%s","size":%d}]}]}]}
            """.formatted(ARCHIVE, hex(MessageDigest.getInstance("SHA-256").digest(app)), app.length,
                version, compose, hex(MessageDigest.getInstance("SHA-256").digest(bytes)), bytes.length)
            .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, String> splitContents(byte[] archive) throws IOException {
        var contents = new LinkedHashMap<String, String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.getName().startsWith("META-INF/")) {
                    contents.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return contents;
    }

    @Test
    void transportRejectsInsecureAddressesBeforeOpeningAConnection() {
        RepositoryException failure = assertThrows(RepositoryException.class,
            () -> RepositoryTransport.system().get(URI.create("http://registry.example/index.json"),
                "application/json", 1000, 1000));
        assertTrue(failure.getMessage().contains("insecure"));
    }

    @Test
    void indexReadReportsHttpFailures() {
        FakeTransport transport = new FakeTransport();
        transport.status = 503;
        RepositoryClient client = client(transport, null, new RecordingLibrary());
        RepositoryException failure = assertThrows(RepositoryException.class, client::catalog);
        assertTrue(failure.getMessage().contains("HTTP 503"));
    }

    @Test
    void installDownloadsVerifiesDigestAndCleansUpTheHostsTemporaryDirectory() throws Exception {
        byte[] archive = "rwml-repository-test-archive".getBytes(StandardCharsets.UTF_8);
        String digest = hex(MessageDigest.getInstance("SHA-256").digest(archive));
        String index = """
            {"name":"Test","extensions":[{
              "id":"io.example.alpha","name":"Alpha","version":"2.0.0","platforms":["android"],
              "artifacts":[{"platform":"android","url":"%s","sha256":"%s","size":%d}]
            }]}
            """.formatted(ARCHIVE, digest, archive.length);

        FakeTransport transport = new FakeTransport();
        transport.documents.put(INDEX, index.getBytes(StandardCharsets.UTF_8));
        transport.documents.put(ARCHIVE, archive);
        Path temporary = Files.createTempDirectory("rwml-repository-test");
        RecordingLibrary library = new RecordingLibrary();
        RepositoryClient client = client(transport, temporary, library);

        InstallReport report = client.install("io.example.alpha", TransferListener.NOOP);

        assertEquals("2.0.0", report.version());
        assertTrue(report.complete());
        assertTrue(report.requiresRestart());
        assertEquals(1, report.imported().size());
        assertArrayEquals(archive, library.imported);
        try (Stream<Path> files = Files.list(temporary)) {
            assertEquals(0, files.count(), "The downloaded archive must not remain in the host directory");
        }
    }

    @Test
    void installDiscardsAnArchiveThatFailsItsDeclaredDigest() throws Exception {
        byte[] archive = "rwml-repository-test-archive".getBytes(StandardCharsets.UTF_8);
        String index = """
            {"extensions":[{
              "id":"io.example.alpha","name":"Alpha","version":"2.0.0","platforms":["android"],
              "artifacts":[{"platform":"android","url":"%s","sha256":"%s","size":%d}]
            }]}
            """.formatted(ARCHIVE, "0".repeat(64), archive.length);

        FakeTransport transport = new FakeTransport();
        transport.documents.put(INDEX, index.getBytes(StandardCharsets.UTF_8));
        transport.documents.put(ARCHIVE, archive);
        Path temporary = Files.createTempDirectory("rwml-repository-test");
        RecordingLibrary library = new RecordingLibrary();

        RepositoryException failure = assertThrows(RepositoryException.class,
            () -> client(transport, temporary, library).install("io.example.alpha", TransferListener.NOOP));
        assertTrue(failure.getMessage().contains("SHA-256"));
        assertEquals(0, library.calls);
        try (Stream<Path> files = Files.list(temporary)) {
            assertEquals(0, files.count());
        }
    }

    private static RepositoryClient client(FakeTransport transport, Path temporary,
                                           RecordingLibrary library) {
        try {
            return new RepositoryClient(INDEX, library, "android", transport, temporary);
        } catch (RepositoryException invalid) {
            throw new AssertionError(invalid);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format("%02x", value & 0xFF));
        }
        return result.toString();
    }

    private static final class FakeTransport implements RepositoryTransport {
        final Map<URI, byte[]> documents = new LinkedHashMap<>();
        final Map<URI, Integer> requests = new LinkedHashMap<>();
        int status = 200;

        @Override
        public Response get(URI uri, String accept, int connectMillis, int readMillis) {
            requests.merge(uri, 1, Integer::sum);
            byte[] body = documents.getOrDefault(uri, new byte[0]);
            return new Response(uri.equals(INDEX) ? status : 200, uri, body.length,
                new ByteArrayInputStream(body));
        }
    }

    private static final class RecordingLibrary implements ExtensionLibrary {
        byte[] imported;
        int calls;

        @Override public Path directory() { return Path.of("."); }
        @Override public List<ExtensionEntry> entries() { return List.of(); }
        @Override public void setEnabled(String id, boolean enabled) { }
        @Override public void remove(String id) { }
        @Override public void removeArchive(Path archive) { }
        @Override public boolean restartRequired() { return false; }

        @Override
        public ExtensionEntry importArchive(InputStream input, boolean replace) throws IOException {
            calls++;
            imported = input.readAllBytes();
            return new ExtensionEntry("io.example.alpha", "Alpha", "2.0.0", "", List.of(), List.of(),
                null, false, true, false, "");
        }
    }
}
