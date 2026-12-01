package com.mtx.rdp.worker.devonly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DevOnlyChainLaunchScriptTest {

    private static final String MYSQL_PASSWORD = "test-mysql-secret";
    private static final String DORIS_PASSWORD = "test-doris-secret";
    private static final String MAIN_CLASS = "com.mtx.rdp.worker.devonly.DevOnlyChainMain";

    @TempDir
    Path directory;

    @Test
    void loadsDotEnvWithoutExecutingItsContents() throws Exception {
        Path sentinel = directory.resolve("sentinel");
        Launch launch = run(validEnv(sentinel), Map.of(), true);

        assertEquals(0, launch.exitCode);
        assertTrue(launch.launched);
        assertEquals("192.0.2.10", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertEquals(MYSQL_PASSWORD + "; touch " + sentinel, launch.env.get("MTX_RDP_DEV_MYSQL_PASSWORD"));
        assertEquals("192.0.2.20:8040, 192.0.2.21:8040", launch.env.get("MTX_RDP_DEV_DORIS_BE"));
        assertFalse(launch.env.containsKey("MTX_RDP_ODS_MYSQL_USER"));
        assertFalse(launch.env.containsKey("EVIL"));
        assertFalse(launch.env.get("RDP_DEVONLY_LAUNCHER").contains("should-not-run"));
        assertFalse(Files.exists(sentinel));
        assertNoSecrets(launch.output);
    }

    @Test
    void callerEnvironmentOverridesDotEnv() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")),
            Map.of("MTX_RDP_DEV_MYSQL_HOST", "198.51.100.20"), true);

        assertEquals(0, launch.exitCode);
        assertEquals("198.51.100.20", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertEquals("192.0.2.10", launch.env.get("MTX_RDP_DEV_DORIS_HOST"));
    }

    @Test
    void exportedEnvironmentIsEnoughWhenEnvFileIsAbsent() throws Exception {
        Launch launch = run(null, validCallerEnv(), false);

        assertEquals(0, launch.exitCode);
        assertTrue(launch.launched);
        assertEquals("192.0.2.10:9092", launch.env.get("MTX_RDP_DEV_KAFKA_BOOTSTRAP"));
        assertFalse(launch.env.containsKey("MTX_RDP_DEV_MYSQL_DATABASE"));
    }

    @Test
    void rejectsEnvFileThatIsNotOwnerOnly() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")), Map.of(), false);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("拒绝加载"));
        assertNoSecrets(launch.output);
    }

    @Test
    void rejectsMissingRequiredVariable() throws Exception {
        String env = validEnv(directory.resolve("sentinel")).replace("MTX_RDP_DEV_DORIS_BE=192.0.2.20:8040, 192.0.2.21:8040\n", "");
        Launch launch = run(env, Map.of(), true);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("缺少环境变量: MTX_RDP_DEV_DORIS_BE"));
    }

    @Test
    void rejectsRootAccounts() throws Exception {
        Launch mysqlRoot = run(validEnv(directory.resolve("mysql-sentinel")).replace("MTX_RDP_DEV_MYSQL_USER=mtx_rdp_dev",
            "MTX_RDP_DEV_MYSQL_USER=root"), Map.of(), true);
        assertEquals(1, mysqlRoot.exitCode);
        assertFalse(mysqlRoot.launched);
        assertTrue(mysqlRoot.output.contains("MTX_RDP_DEV_MYSQL_USER 不能使用 root"));

        Launch dorisRoot = run(validEnv(directory.resolve("doris-sentinel")).replace("MTX_RDP_DEV_DORIS_USER=mtx_rdp_dev",
            "MTX_RDP_DEV_DORIS_USER=ROOT"), Map.of(), true);
        assertEquals(1, dorisRoot.exitCode);
        assertFalse(dorisRoot.launched);
        assertTrue(dorisRoot.output.contains("MTX_RDP_DEV_DORIS_USER 不能使用 root"));
    }

    @Test
    void rejectsOtherDatabaseNames() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")) + "MTX_RDP_DEV_MYSQL_DATABASE=trade_flow\n", Map.of(), true);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("MTX_RDP_DEV_MYSQL_DATABASE 只允许 mtx_rdp_dev_only"));
    }

    @Test
    void passesRunAndRerunArguments() throws Exception {
        Launch once = run(validEnv(directory.resolve("once")), Map.of(), true);
        assertEquals(List.of(
            "./mvnw",
            "-pl",
            "app-worker",
            "-am",
            "spring-boot:run",
            "-Dspring-boot.run.main-class=" + MAIN_CLASS), once.args);
        assertFalse(String.join("\n", once.args).contains("WorkerApplication"));

        Launch rerun = run(validEnv(directory.resolve("rerun")), Map.of(), true, "rerun-failed", "task123");
        assertEquals("-Dspring-boot.run.arguments=rerun-failed task123", rerun.args.get(rerun.args.size() - 1));
        assertTrue(rerun.args.contains("-Dspring-boot.run.main-class=" + MAIN_CLASS));

        Launch missingId = run(validEnv(directory.resolve("missing")), Map.of(), true, "rerun-failed");
        assertEquals(2, missingId.exitCode);
        assertFalse(missingId.launched);
    }

    private static String validEnv(Path sentinel) {
        return """
            # comment

            MTX_RDP_DEV_KAFKA_BOOTSTRAP=192.0.2.10:9092
            MTX_RDP_DEV_MYSQL_HOST=192.0.2.10
            MTX_RDP_DEV_MYSQL_PORT=3306
            MTX_RDP_DEV_MYSQL_USER=mtx_rdp_dev
            MTX_RDP_DEV_MYSQL_PASSWORD=%s; touch %s
            MTX_RDP_DEV_DORIS_HOST=192.0.2.10
            MTX_RDP_DEV_DORIS_HTTP_PORT=8030
            MTX_RDP_DEV_DORIS_QUERY_PORT=9030
            MTX_RDP_DEV_DORIS_USER=mtx_rdp_dev
            MTX_RDP_DEV_DORIS_PASSWORD=%s
            MTX_RDP_DEV_DORIS_BE=192.0.2.20:8040, 192.0.2.21:8040
            MTX_RDP_ODS_MYSQL_USER=leak
            RDP_DEVONLY_LAUNCHER=/tmp/should-not-run
            EVIL=injected
            touch %s
            $(touch %s)
            """.formatted(MYSQL_PASSWORD, sentinel, DORIS_PASSWORD, sentinel, sentinel);
    }

    private static Map<String, String> validCallerEnv() {
        return Map.ofEntries(
            Map.entry("MTX_RDP_DEV_KAFKA_BOOTSTRAP", "192.0.2.10:9092"),
            Map.entry("MTX_RDP_DEV_MYSQL_HOST", "192.0.2.10"),
            Map.entry("MTX_RDP_DEV_MYSQL_PORT", "3306"),
            Map.entry("MTX_RDP_DEV_MYSQL_USER", "mtx_rdp_dev"),
            Map.entry("MTX_RDP_DEV_MYSQL_PASSWORD", MYSQL_PASSWORD),
            Map.entry("MTX_RDP_DEV_DORIS_HOST", "192.0.2.10"),
            Map.entry("MTX_RDP_DEV_DORIS_HTTP_PORT", "8030"),
            Map.entry("MTX_RDP_DEV_DORIS_QUERY_PORT", "9030"),
            Map.entry("MTX_RDP_DEV_DORIS_USER", "mtx_rdp_dev"),
            Map.entry("MTX_RDP_DEV_DORIS_PASSWORD", DORIS_PASSWORD),
            Map.entry("MTX_RDP_DEV_DORIS_BE", "192.0.2.20:8040"));
    }

    private Launch run(String envBody, Map<String, String> caller, boolean ownerOnly, String... args) throws Exception {
        Path workspace = Files.createTempDirectory(directory, "case");
        Path envFile = workspace.resolve("dev.env");
        Path recordDir = workspace.resolve("record");
        Files.createDirectory(recordDir);
        if (envBody != null) {
            Files.writeString(envFile, envBody);
            if (ownerOnly) {
                Files.setPosixFilePermissions(envFile, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
            } else {
                Files.setPosixFilePermissions(envFile, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_READ));
            }
        }
        Path recorder = workspace.resolve("recorder.sh");
        Files.writeString(recorder, """
            #!/bin/sh
            set -eu
            printf '%s\\n' "$@" > "$RDP_DEVONLY_RECORD_DIR/args"
            env > "$RDP_DEVONLY_RECORD_DIR/env"
            """);
        Files.setPosixFilePermissions(recorder, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        Path stdout = workspace.resolve("stdout.txt");
        Path stderr = workspace.resolve("stderr.txt");
        ProcessBuilder builder = new ProcessBuilder();
        builder.command(command(args));
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(name -> name.startsWith("MTX_RDP_") || name.startsWith("RDP_DEVONLY_"));
        environment.put("RDP_DEVONLY_ENV_FILE", envFile.toString());
        environment.put("RDP_DEVONLY_LAUNCHER", recorder.toString());
        environment.put("RDP_DEVONLY_RECORD_DIR", recordDir.toString());
        environment.putAll(caller);
        builder.redirectOutput(stdout.toFile());
        builder.redirectError(stderr.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "启动脚本没有在限时内结束");
        String output = Files.readString(stdout) + Files.readString(stderr);
        Path argsFile = recordDir.resolve("args");
        Path envDump = recordDir.resolve("env");
        List<String> recordedArgs = Files.exists(argsFile) ? Files.readAllLines(argsFile) : List.of();
        Map<String, String> recordedEnv = Files.exists(envDump) ? parseEnv(envDump) : Map.of();
        return new Launch(process.exitValue(), Files.exists(argsFile), recordedArgs, recordedEnv, output);
    }

    private static List<String> command(String... args) {
        ArrayList<String> command = new ArrayList<>();
        command.add("sh");
        command.add(script().toString());
        command.addAll(List.of(args));
        return command;
    }

    private static Path script() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 4 && dir != null; i++) {
            Path candidate = dir.resolve("scripts/run-devonly-chain.sh");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到 DEV_ONLY 启动脚本");
    }

    private static Map<String, String> parseEnv(Path file) throws IOException {
        HashMap<String, String> values = new HashMap<>();
        for (String line : Files.readAllLines(file)) {
            int split = line.indexOf('=');
            if (split > 0) {
                values.put(line.substring(0, split), line.substring(split + 1));
            }
        }
        return values;
    }

    private static void assertNoSecrets(String output) {
        assertFalse(output.contains(MYSQL_PASSWORD));
        assertFalse(output.contains(DORIS_PASSWORD));
    }

    private record Launch(int exitCode, boolean launched, List<String> args, Map<String, String> env, String output) {
    }
}
