package com.mtx.rdp.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DevelopmentProfileFilesTest {

    @Test
    void adminAndWorkerUseTheSameProfileFiles() throws Exception {
        Path root = reactorRoot();
        assertEquals(
                Files.readString(root.resolve("app-admin/src/main/resources/application-company.yml")),
                Files.readString(root.resolve("app-worker/src/main/resources/application-company.yml")));
        String local = Files.readString(root.resolve("app-admin/src/main/resources/application-local.yml"));
        String company = Files.readString(root.resolve("app-admin/src/main/resources/application-company.yml"));
        assertEquals(local, Files.readString(root.resolve("app-worker/src/main/resources/application-local.yml")));
        assertEquals(company, Files.readString(root.resolve("app-worker/src/main/resources/application-company.yml")));
        assertFalse(local.contains("192.168."));
        assertTrue(local.contains("127.0.0.1"));
        assertTrue(company.contains("192.168.1.50"));
        assertFalse(company.contains("127.0.0.1"));
    }

    @Test
    void gitIgnoresSecretEnvFilesButNotTheExample() throws Exception {
        Path root = reactorRoot();
        assertEquals(0, git(root, "check-ignore", "-q", "--no-index", ".env"));
        assertEquals(0, git(root, "check-ignore", "-q", "--no-index", ".env.company"));
        assertEquals(0, git(root, "check-ignore", "-q", "--no-index", ".env.local"));
        assertEquals(0, git(root, "check-ignore", "-q", "--no-index", ".env.backup"));
        assertNotEquals(0, git(root, "check-ignore", "-q", "--no-index", ".env.example"));
        assertNotEquals(0, git(root, "ls-files", "--error-unmatch", ".env"));
        assertNotEquals(0, git(root, "ls-files", "--error-unmatch", ".env.company"));
        assertNotEquals(0, git(root, "ls-files", "--error-unmatch", ".env.local"));
        assertEquals(0, git(root, "ls-files", "--error-unmatch", ".env.example"));
    }

    @Test
    void exampleEnvContainsOnlyInvalidPlaceholders() throws Exception {
        String example = Files.readString(reactorRoot().resolve(".env.example"));
        assertFalse(example.contains("jdbc:"));
        for (String line : example.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int separator = trimmed.indexOf('=');
            assertNotEquals(-1, separator);
            String key = trimmed.substring(0, separator);
            String value = trimmed.substring(separator + 1);
            assertEquals(switch (key) {
                case "MTX_RDP_DEV_MYSQL_USER", "MTX_RDP_DEV_DORIS_USER" -> "invalid-user";
                case "MTX_RDP_DEV_MYSQL_PASSWORD", "MTX_RDP_DEV_DORIS_PASSWORD" -> "invalid-password";
                default -> "";
            }, value);
        }
    }

    private static int git(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(root.toFile()).start();
        process.getInputStream().readAllBytes();
        process.getErrorStream().readAllBytes();
        return process.waitFor();
    }

    private static Path reactorRoot() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("app-admin")) && Files.isDirectory(dir.resolve("platform-common"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到 mtx-data-platform 根 POM");
    }
}
