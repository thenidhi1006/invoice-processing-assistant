package org.cityfinance.invoice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Loads OS environment values first, then ignored local .env files for developer convenience. */
public final class AppConfig {
    private final Map<String, String> fileValues;
    private final Map<String, Path> sources;

    private AppConfig(Map<String, String> fileValues, Map<String, Path> sources) {
        this.fileValues = Map.copyOf(fileValues);
        this.sources = Map.copyOf(sources);
    }

    public static AppConfig load() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        return loadFrom(discoverEnvFiles(cwd, codeLocation()), System.getenv());
    }

    /** Searches from both the process working directory and compiled location. A repository-root
     * .env wins over backend/.env; process environment values still override both. */
    static List<Path> discoverEnvFiles(Path workingDirectory, Path applicationLocation) {
        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        addEnvFilesFrom(candidates, applicationLocation);
        addEnvFilesFrom(candidates, workingDirectory);
        List<Path> ordered = new ArrayList<>(candidates);
        ordered.sort((left, right) -> Boolean.compare(isBackendEnv(left), isBackendEnv(right)));
        return List.copyOf(ordered);
    }

    private static boolean isBackendEnv(Path path) {
        return "backend".equalsIgnoreCase(String.valueOf(path.toAbsolutePath().normalize().getParent().getFileName()));
    }

    private static void addEnvFilesFrom(LinkedHashSet<Path> candidates, Path start) {
        if (start == null) return;
        Path current = start.toAbsolutePath().normalize();
        if (Files.isRegularFile(current)) current = current.getParent();
        while (current != null) {
            if ("backend".equalsIgnoreCase(String.valueOf(current.getFileName()))) {
                candidates.add(current.resolve(".env"));
            }
            Path backendEnv = current.resolve("backend/.env");
            if (Files.isDirectory(current.resolve("backend"))) candidates.add(backendEnv);
            candidates.add(current.resolve(".env"));
            current = current.getParent();
        }
    }

    private static Path codeLocation() {
        try {
            return Path.of(AppConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath().normalize();
        } catch (URISyntaxException | NullPointerException error) {
            return null;
        }
    }

    public Path resolveBackendPath(String configuredPath) {
        return resolveBackendPath(backendDirectory(), configuredPath);
    }

    static Path resolveBackendPath(Path backendDirectory, String configuredPath) {
        Path path = Path.of(configuredPath);
        return (path.isAbsolute() ? path : backendDirectory.resolve(path)).toAbsolutePath().normalize();
    }

    private static Path backendDirectory() {
        for (Path start : List.of(codeLocation() == null ? Path.of("") : codeLocation(), Path.of(""))) {
            Path current = start.toAbsolutePath().normalize();
            if (Files.isRegularFile(current)) current = current.getParent();
            while (current != null) {
                if ("backend".equalsIgnoreCase(String.valueOf(current.getFileName()))) return current;
                current = current.getParent();
            }
        }
        Path cwd = Path.of("").toAbsolutePath().normalize();
        return Files.isDirectory(cwd.resolve("backend")) ? cwd.resolve("backend") : cwd;
    }

    static AppConfig loadFrom(List<Path> candidates, Map<String, String> processEnvironment) {
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, Path> sources = new LinkedHashMap<>();
        for (Path candidate : candidates) {
            Path file = candidate.toAbsolutePath().normalize();
            if (!Files.isRegularFile(file)) continue;
            try {
                for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String line = raw.strip();
                    if (line.startsWith("\uFEFF")) line = line.substring(1).strip();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    if (line.startsWith("export ")) line = line.substring(7).strip();
                    int separator = line.indexOf('=');
                    if (separator <= 0) continue;
                    String name = line.substring(0, separator).strip();
                    String value = unquote(line.substring(separator + 1).strip());
                    if (name.matches("[A-Za-z_][A-Za-z0-9_]*") && !value.isBlank() && !values.containsKey(name)) {
                        values.put(name, value);
                        sources.put(name, file);
                    }
                }
            } catch (IOException ignored) {
                // Do not include file contents or values in config errors/logs.
            }
        }
        for (var entry : processEnvironment.entrySet()) {
            if (entry.getValue() != null && !entry.getValue().isBlank()) {
                values.put(entry.getKey(), entry.getValue());
                sources.remove(entry.getKey());
            }
        }
        return new AppConfig(values, sources);
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0), last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) return value.substring(1, value.length() - 1);
        }
        int inlineComment = value.indexOf(" #");
        return inlineComment >= 0 ? value.substring(0, inlineComment).stripTrailing() : value;
    }

    public String get(String name, String defaultValue) {
        return fileValues.getOrDefault(name, defaultValue);
    }

    public boolean contains(String name) { return fileValues.containsKey(name) && !fileValues.get(name).isBlank(); }

    public String sourceDescription(String name) {
        Path source = sources.get(name);
        return source == null ? "process environment" : source.toString();
    }
}
