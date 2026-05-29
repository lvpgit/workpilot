package com.workpilot.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class DotenvLoader {
    private DotenvLoader() {
    }

    public static void load() {
        findDotenvFiles().forEach(DotenvLoader::loadFile);
    }

    private static List<Path> findDotenvFiles() {
        Path userDir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return List.of(
                userDir.resolve(".env"),
                userDir.getParent() == null ? userDir.resolve(".env") : userDir.getParent().resolve(".env")
        ).stream().distinct().filter(Files::isRegularFile).toList();
    }

    private static void loadFile(Path path) {
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                loadLine(line);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取 .env 文件失败：" + path, e);
        }
    }

    private static void loadLine(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return;
        }
        int separatorIndex = trimmed.indexOf('=');
        if (separatorIndex <= 0) {
            return;
        }

        String key = trimmed.substring(0, separatorIndex).trim();
        String value = stripQuotes(trimmed.substring(separatorIndex + 1).trim());
        if (!key.isEmpty() && System.getenv(key) == null && System.getProperty(key) == null) {
            System.setProperty(key, value);
        }
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            boolean doubleQuoted = value.startsWith("\"") && value.endsWith("\"");
            boolean singleQuoted = value.startsWith("'") && value.endsWith("'");
            if (doubleQuoted || singleQuoted) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }
}
