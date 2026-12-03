package io.github.rwml.api.repository;

/** A reusable, versioned ZIP fragment of an extension. A blank target works on every architecture. */
public record ExtensionPart(String name, String version, String target, String url, String sha256, long size) {
    public boolean appliesTo(String system) {
        return target.isEmpty() || target.equals(system);
    }

    public boolean usable() {
        return !name.isBlank() && !version.isBlank() && !url.isBlank() &&
            sha256.matches("[0-9a-fA-F]{64}") && size > 0;
    }
}
