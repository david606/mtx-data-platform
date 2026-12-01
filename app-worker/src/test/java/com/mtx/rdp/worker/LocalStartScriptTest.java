package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalStartScriptTest {

    private static final String LOCAL_PASSWORD = "invalid-password";

    @TempDir
    Path directory;

    @Test
    void scriptsKeepLocalAndCompanyFilesApart() throws Exception {
        String local = Files.readString(script("start-local.sh"));
        String company = Files.readString(script("start-company.sh"));
        String devOnly = Files.readString(script("run-devonly-chain.sh"));
        assertTrue(local.contains("\"$ROOT/.env.local\""));
        assertFalse(local.contains("\"$ROOT/.env\""));
        assertTrue(local.contains("MTX_RDP_CONFIG_LOCAL_FALLBACK=true"));
        assertTrue(company.contains("\"$ROOT/.env\""));
        assertFalse(company.contains(".env.local"));
        assertTrue(devOnly.contains("ENV_FILE=$ROOT/.env.local"));
        assertTrue(devOnly.contains("ENV_FILE=$ROOT/.env\n"));
        assertFalse(devOnly.contains("RDP_DEVONLY_ENV_FILE"));
    }

    @Test
    void localStartRequiresEnvLocalAndDoesNotReadCompanyEnv() throws Exception {
        Path workspace = workspace();
        writePrivate(workspace.resolve(".env"), """
                MTX_RDP_DEV_MYSQL_USER=company-user
                MTX_RDP_DEV_MYSQL_PASSWORD=company-secret
                MTX_RDP_DEV_DORIS_USER=company-user
                MTX_RDP_DEV_DORIS_PASSWORD=company-secret
                MTX_RDP_DEV_DORIS_BE=192.168.1.50:8040
                """);
        Launch missing = run(workspace, Map.of(
                "MTX_RDP_DEV_MYSQL_USER", "company-user",
                "MTX_RDP_DEV_MYSQL_PASSWORD", "company-secret",
                "MTX_RDP_DEV_DORIS_USER", "company-user",
                "MTX_RDP_DEV_DORIS_PASSWORD", "company-secret"));
        assertEquals(1, missing.exitCode);
        assertFalse(missing.started);
        assertTrue(missing.output.contains("缺少 .env.local，拒绝读取 .env"));
        assertFalse(missing.output.contains("company-secret"));
        assertFalse(missing.output.contains(LOCAL_PASSWORD));

        writePrivate(workspace.resolve(".env.local"), """
                MTX_RDP_DEV_MYSQL_USER=local-user
                MTX_RDP_DEV_MYSQL_PASSWORD=%s
                MTX_RDP_DEV_DORIS_USER=local-user
                MTX_RDP_DEV_DORIS_PASSWORD=%s
                MTX_RDP_DEV_DORIS_BE=192.168.1.52:8040
                """.formatted(LOCAL_PASSWORD, LOCAL_PASSWORD));
        Launch started = run(workspace, Map.of(
                "MTX_RDP_DEV_MYSQL_USER", "company-user",
                "MTX_RDP_DEV_MYSQL_PASSWORD", "company-secret",
                "MTX_RDP_DEV_DORIS_USER", "company-user",
                "MTX_RDP_DEV_DORIS_PASSWORD", "company-secret",
                "MTX_RDP_DEV_MYSQL_HOST", "192.168.1.50",
                "MTX_RDP_DEV_DORIS_BE", "192.168.1.50:8040",
                "MTX_RDP_ODS_DORIS_BE_ALLOWLIST", "192.168.1.52:8040"));
        assertEquals(0, started.exitCode, started.output);
        assertTrue(started.started);
        assertEquals("local-user", started.env.get("MTX_RDP_DEV_MYSQL_USER"));
        assertEquals("local", started.env.get("SPRING_PROFILES_ACTIVE"));
        assertEquals("true", started.env.get("MTX_RDP_CONFIG_LOCAL_FALLBACK"));
        assertFalse(started.env.containsKey("MTX_RDP_DEV_MYSQL_HOST"));
        assertFalse(started.env.containsKey("MTX_RDP_DEV_DORIS_BE"));
        assertFalse(started.env.containsKey("MTX_RDP_ODS_DORIS_BE_ALLOWLIST"));
        assertTrue(started.output.contains("开发环境: LOCAL"));
        assertTrue(started.output.contains("配置来源: .env.local"));
        assertFalse(started.output.contains(LOCAL_PASSWORD));
        assertFalse(started.output.contains("company-secret"));
    }

    private Launch run(Path workspace, Map<String, String> caller) throws Exception {
        Path stdout = workspace.resolve("stdout.txt");
        Path stderr = workspace.resolve("stderr.txt");
        ProcessBuilder builder = new ProcessBuilder("sh", workspace.resolve("scripts/start-local.sh").toString(), "admin");
        builder.environment().keySet().removeIf(name -> name.startsWith("MTX_RDP_") || name.equals("SPRING_PROFILES_ACTIVE"));
        builder.environment().putAll(caller);
        builder.redirectOutput(stdout.toFile());
        builder.redirectError(stderr.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "start-local.sh 没有在限时内结束");
        String output = Files.readString(stdout) + Files.readString(stderr);
        Path envFile = workspace.resolve("record/env.txt");
        return new Launch(process.exitValue(), Files.exists(envFile), output, parseEnv(envFile));
    }

    private Path workspace() throws Exception {
        Path workspace = Files.createTempDirectory(directory, "local-start");
        Files.createDirectories(workspace.resolve("scripts"));
        Files.createDirectories(workspace.resolve("record"));
        Files.copy(script("start-local.sh"), workspace.resolve("scripts/start-local.sh"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(workspace.resolve("mvnw"), """
                #!/bin/sh
                env > "%s"
                exit 0
                """.formatted(workspace.resolve("record/env.txt")));
        Files.setPosixFilePermissions(workspace.resolve("mvnw"), Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        return workspace;
    }

    private static Path script(String name) {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 4 && dir != null; i++) {
            Path candidate = dir.resolve("scripts").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到脚本 " + name);
    }

    private static void writePrivate(Path file, String body) throws Exception {
        Files.writeString(file, body);
        Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
    }

    private static Map<String, String> parseEnv(Path file) throws Exception {
        if (!Files.exists(file)) {
            return Map.of();
        }
        Map<String, String> values = new java.util.HashMap<>();
        for (String line : Files.readAllLines(file)) {
            int split = line.indexOf('=');
            if (split > 0) {
                values.put(line.substring(0, split), line.substring(split + 1));
            }
        }
        return values;
    }

    private record Launch(int exitCode, boolean started, String output, Map<String, String> env) {
    }
}
