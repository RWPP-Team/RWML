package io.github.rwml.core.repository;

import io.github.rwml.api.repository.ExtensionPart;
import io.github.rwml.api.repository.RepositoryException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class SplitExtensionArchive {
    private static final long MAX_EXPANDED = 768L * 1024 * 1024;

    private SplitExtensionArchive() {}

    static String system(String platform) {
        if (!platform.equals("jvm")) return platform;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) os = "windows";
        else if (os.contains("mac") || os.contains("darwin")) os = "macos";
        else if (os.contains("linux")) os = "linux";
        if (arch.equals("amd64") || arch.equals("x86_64")) arch = "x64";
        if (arch.equals("aarch64")) arch = "arm64";
        return os + "-" + arch;
    }

    static List<ExtensionPart> select(List<ExtensionPart> parts, String system) throws IOException {
        var groups = new LinkedHashMap<String, List<ExtensionPart>>();
        for (var part : parts) {
            if (!part.usable()) throw new RepositoryException("Invalid extension fragment");
            groups.computeIfAbsent(part.name(), ignored -> new ArrayList<>()).add(part);
        }
        var selected = new ArrayList<ExtensionPart>();
        for (var group : groups.entrySet()) {
            var matches = new ArrayList<ExtensionPart>();
            for (var part : group.getValue()) if (part.appliesTo(system)) matches.add(part);
            if (matches.size() != 1) {
                throw new RepositoryException("No unique " + group.getKey() + " fragment for " + system);
            }
            selected.add(matches.get(0));
        }
        return selected;
    }

    static void join(List<Path> inputs, Path result, boolean android) throws IOException {
        var seen = new HashSet<String>();
        int dexNumber = 0;
        long remaining = MAX_EXPANDED;
        byte[] buffer = new byte[32 * 1024];
        try (var output = new ZipOutputStream(Files.newOutputStream(result))) {
            for (Path input : inputs) {
                try (var zip = new ZipFile(input.toFile())) {
                    var entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        if (entry.isDirectory()) continue;
                        String name = entry.getName();
                        if (name.startsWith("/") || name.contains("\\") ||
                            List.of(name.split("/")).contains("..") || seen.size() >= 100_000) {
                            throw new RepositoryException("Invalid fragment archive entry");
                        }
                        if (android && name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) {
                            ++dexNumber;
                            name = dexNumber == 1 ? "classes.dex" : "classes" + dexNumber + ".dex";
                        }
                        if (!seen.add(name)) throw new RepositoryException("Duplicate fragment entry " + name);
                        var outEntry = new ZipEntry(name);
                        outEntry.setTime(0);
                        output.putNextEntry(outEntry);
                        try (var data = zip.getInputStream(entry)) {
                            int count;
                            while ((count = data.read(buffer)) != -1) {
                                remaining -= count;
                                if (remaining < 0) throw new RepositoryException("Expanded archive exceeds size limit");
                                output.write(buffer, 0, count);
                            }
                        }
                        output.closeEntry();
                    }
                }
            }
        }
    }
}
