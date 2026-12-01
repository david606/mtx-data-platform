package com.mtx.rdp.worker.devonly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
    void productionScriptHasNoCommandOverride() throws Exception {
        String source = Files.readString(script());
        assertFalse(source.contains("RDP_DEVONLY_LAUNCHER"));
        assertFalse(source.contains("RDP_DEVONLY_ENV_FILE"));
        assertFalse(source.contains("spring-boot:run"));
    }

    @Test
    void loadsDotEnvWithoutExecutingItsContents() throws Exception {
        Path sentinel = directory.resolve("sentinel");
        Launch launch = run(validEnv(sentinel), Map.of(), Mode.OWNER_ONLY);

        assertEquals(0, launch.exitCode);
        assertTrue(launch.launched);
        assertEquals("192.0.2.10", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertEquals(MYSQL_PASSWORD + "; touch " + sentinel, launch.env.get("MTX_RDP_DEV_MYSQL_PASSWORD"));
        assertEquals("192.0.2.20:8040, 192.0.2.21:8040", launch.env.get("MTX_RDP_DEV_DORIS_BE"));
        assertFalse(launch.env.containsKey("MTX_RDP_ODS_MYSQL_USER"));
        assertFalse(launch.env.containsKey("EVIL"));
        assertFalse(Files.exists(sentinel));
        assertNoSecrets(launch.output);
        assertTrue(launch.mvnw.contains("install"));
        assertTrue(launch.mvnw.contains("dependency:build-classpath"));
        assertFalse(launch.javaArgs.contains("WorkerApplication"));
    }

    @Test
    void callerEnvironmentOverridesDotEnv() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")),
            Map.of("MTX_RDP_DEV_MYSQL_HOST", "198.51.100.20"), Mode.OWNER_ONLY);

        assertEquals(0, launch.exitCode);
        assertEquals("198.51.100.20", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertEquals("192.0.2.10", launch.env.get("MTX_RDP_DEV_DORIS_HOST"));
    }

    @Test
    void exportedEnvironmentIsEnoughWhenEnvFileIsAbsent() throws Exception {
        Launch launch = run(null, validCallerEnv(), Mode.ABSENT);

        assertEquals(0, launch.exitCode);
        assertTrue(launch.launched);
        assertEquals("192.0.2.10:9092", launch.env.get("MTX_RDP_DEV_KAFKA_BOOTSTRAP"));
        assertFalse(launch.env.containsKey("MTX_RDP_DEV_MYSQL_DATABASE"));
    }

    @Test
    void ignoresCommandOverrideVariables() throws Exception {
        Path sentinel = directory.resolve("override-sentinel");
        Path decoy = directory.resolve("decoy.env");
        Files.writeString(decoy, "MTX_RDP_DEV_MYSQL_HOST=203.0.113.10\n");
        Files.setPosixFilePermissions(decoy, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.OTHERS_READ));
        Path trap = directory.resolve("trap.sh");
        Files.writeString(trap, "#!/bin/sh\ntouch " + sentinel + "\n");
        Files.setPosixFilePermissions(trap, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        Launch launch = run(validEnv(sentinel), Map.of(
            "RDP_DEVONLY_ENV_FILE", decoy.toString(),
            "RDP_DEVONLY_LAUNCHER", trap.toString()), Mode.OWNER_ONLY);

        assertEquals(0, launch.exitCode);
        assertEquals("192.0.2.10", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertFalse(Files.exists(sentinel));
        assertTrue(launch.javaArgs.contains(MAIN_CLASS));
    }

    @Test
    void rejectsEnvFileThatIsNotOwnerOnly() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")), Map.of(), Mode.WORLD_READABLE);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("拒绝加载"));
        assertNoSecrets(launch.output);
    }

    @Test
    void rejectsSymlinkEnvFile() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")), Map.of(), Mode.SYMLINK);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("符号链接"));
    }

    @Test
    void rejectsAclOnOwnerOnlyFile() throws Exception {
        Launch launch = run(validEnv(directory.resolve("acl")), Map.of(), Mode.ACL);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("ACL"));
    }

    @Test
    void rejectsMissingRequiredVariable() throws Exception {
        String env = validEnv(directory.resolve("sentinel")).replace("MTX_RDP_DEV_DORIS_BE=192.0.2.20:8040, 192.0.2.21:8040\n", "");
        Launch launch = run(env, Map.of(), Mode.OWNER_ONLY);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("缺少环境变量: MTX_RDP_DEV_DORIS_BE"));
    }

    @Test
    void rejectsRootAccounts() throws Exception {
        Launch mysqlRoot = run(validEnv(directory.resolve("mysql-sentinel")).replace("MTX_RDP_DEV_MYSQL_USER=mtx_rdp_dev",
            "MTX_RDP_DEV_MYSQL_USER=root"), Map.of(), Mode.OWNER_ONLY);
        assertEquals(1, mysqlRoot.exitCode);
        assertFalse(mysqlRoot.launched);
        assertTrue(mysqlRoot.output.contains("MTX_RDP_DEV_MYSQL_USER 不能使用 root"));

        Launch dorisRoot = run(validEnv(directory.resolve("doris-sentinel")).replace("MTX_RDP_DEV_DORIS_USER=mtx_rdp_dev",
            "MTX_RDP_DEV_DORIS_USER=ROOT"), Map.of(), Mode.OWNER_ONLY);
        assertEquals(1, dorisRoot.exitCode);
        assertFalse(dorisRoot.launched);
        assertTrue(dorisRoot.output.contains("MTX_RDP_DEV_DORIS_USER 不能使用 root"));
    }

    @Test
    void rejectsOtherDatabaseNames() throws Exception {
        Launch launch = run(validEnv(directory.resolve("sentinel")) + "MTX_RDP_DEV_MYSQL_DATABASE=trade_flow\n",
            Map.of(), Mode.OWNER_ONLY);

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("MTX_RDP_DEV_MYSQL_DATABASE 只允许 mtx_rdp_dev_only"));
    }

    @Test
    void passesRunAndRerunArguments() throws Exception {
        Launch once = run(validEnv(directory.resolve("once")), Map.of(), Mode.OWNER_ONLY);
        assertEquals(MAIN_CLASS, once.javaArgs.get(2));
        assertEquals(3, once.javaArgs.size());
        assertFalse(String.join("\n", once.javaArgs).contains("WorkerApplication"));

        Launch rerun = run(validEnv(directory.resolve("rerun")), Map.of(), Mode.OWNER_ONLY, "rerun-failed", "task123");
        assertEquals(List.of(MAIN_CLASS, "rerun-failed", "task123"), rerun.javaArgs.subList(2, 5));

        Launch missingId = run(validEnv(directory.resolve("missing")), Map.of(), Mode.OWNER_ONLY, "rerun-failed");
        assertEquals(2, missingId.exitCode);
        assertFalse(missingId.launched);
    }

    @Test
    void localModeUsesEnvLocalAndIgnoresCompanyEnv() throws Exception {
        Path sentinel = directory.resolve("local-sentinel");
        Launch launch = runLocal(localEnv(sentinel), validEnv(directory.resolve("company-sentinel")), Map.of());

        assertEquals(0, launch.exitCode, launch.output);
        assertTrue(launch.launched);
        assertEquals("127.0.0.1", launch.env.get("MTX_RDP_DEV_MYSQL_HOST"));
        assertEquals("127.0.0.1:8040", launch.env.get("MTX_RDP_DEV_DORIS_BE"));
        assertEquals("LOCAL", launch.env.get("MTX_RDP_DEV_PLACEMENT"));
        assertFalse(launch.env.get("MTX_RDP_DEV_DORIS_HOST").contains("192.0.2."));
        assertTrue(launch.output.contains("配置文件: .env.local"));
        assertNoSecrets(launch.output);
    }

    @Test
    void localModeDoesNotFallBackToCompanyFile() throws Exception {
        Launch launch = runLocal(null, validEnv(directory.resolve("company-sentinel")), Map.of());

        assertEquals(1, launch.exitCode);
        assertFalse(launch.launched);
        assertTrue(launch.output.contains("缺少 .env.local，拒绝读取 .env"));
        assertNoSecrets(launch.output);
    }

    @Test
    void localModeRejectsCompanyBackendAndCallerOverride() throws Exception {
        Path sentinel = directory.resolve("be-sentinel");
        String companyBackend = localEnv(sentinel).replace("MTX_RDP_DEV_DORIS_BE=127.0.0.1:8040\n",
                "MTX_RDP_DEV_DORIS_BE=192.0.2.20:8040\n");
        Launch backend = runLocal(companyBackend, null, Map.of());
        assertEquals(1, backend.exitCode);
        assertFalse(backend.launched);
        assertTrue(backend.output.contains("local 的 Doris BE 只能使用 127.0.0.1"));

        Launch caller = runLocal(localEnv(directory.resolve("caller-sentinel")), null,
                Map.of("MTX_RDP_DEV_MYSQL_HOST", "192.0.2.10"));
        assertEquals(1, caller.exitCode);
        assertFalse(caller.launched);
        assertTrue(caller.output.contains("local 的 MySQL 只能使用 127.0.0.1"));
        assertNoSecrets(backend.output);
        assertNoSecrets(caller.output);
    }

    private Launch runLocal(String localBody, String companyBody, Map<String, String> caller, String... args)
            throws Exception {
        Path workspace = Files.createTempDirectory(directory, "local-repo");
        Path recordDir = workspace.resolve("record");
        Files.createDirectories(recordDir);
        Files.createDirectories(workspace.resolve("scripts"));
        Files.copy(script(), workspace.resolve("scripts/run-devonly-chain.sh"), StandardCopyOption.REPLACE_EXISTING);
        if (companyBody != null) {
            writePrivate(workspace.resolve(".env"), companyBody);
        }
        if (localBody != null) {
            writePrivate(workspace.resolve(".env.local"), localBody);
        }
        Path mvnw = workspace.resolve("mvnw");
        Files.writeString(mvnw, """
            #!/bin/sh
            printf '%%s\\n' "$*" >> "%s"
            for arg in "$@"; do
              case "$arg" in
                -Dmdep.outputFile=*)
                  printf 'recorded.jar' > "${arg#-Dmdep.outputFile=}"
                  ;;
              esac
            done
            exit 0
            """.formatted(recordDir.resolve("mvnw.txt")));
        Files.setPosixFilePermissions(mvnw, executable());
        Path javaHome = workspace.resolve("java-home");
        Path javaBin = javaHome.resolve("bin");
        Files.createDirectories(javaBin);
        Files.writeString(javaBin.resolve("java"), """
            #!/bin/sh
            printf '%%s\\n' "$@" > "%s"
            env > "%s"
            exit 0
            """.formatted(recordDir.resolve("java.txt"), recordDir.resolve("env.txt")));
        Files.setPosixFilePermissions(javaBin.resolve("java"), executable());
        Path stdout = workspace.resolve("stdout.txt");
        Path stderr = workspace.resolve("stderr.txt");
        ArrayList<String> command = new ArrayList<>();
        command.add("sh");
        command.add(workspace.resolve("scripts/run-devonly-chain.sh").toString());
        command.add("local");
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(name -> name.startsWith("MTX_RDP_"));
        environment.put("JAVA_HOME", javaHome.toString());
        environment.putAll(caller);
        builder.redirectOutput(stdout.toFile());
        builder.redirectError(stderr.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "启动脚本没有在限时内结束");
        String output = Files.readString(stdout) + Files.readString(stderr);
        Path javaFile = recordDir.resolve("java.txt");
        Path envDump = recordDir.resolve("env.txt");
        Path mvnwFile = recordDir.resolve("mvnw.txt");
        List<String> javaArgs = Files.exists(javaFile) ? Files.readAllLines(javaFile) : List.of();
        Map<String, String> recordedEnv = Files.exists(envDump) ? parseEnv(envDump) : Map.of();
        String mvnwLog = Files.exists(mvnwFile) ? Files.readString(mvnwFile) : "";
        return new Launch(process.exitValue(), Files.exists(javaFile), javaArgs, recordedEnv, mvnwLog, output);
    }

    private static void writePrivate(Path file, String body) throws IOException {
        Files.writeString(file, body);
        Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
    }

    private static String localEnv(Path sentinel) {
        return validEnv(sentinel)
                .replace("MTX_RDP_DEV_DORIS_BE=192.0.2.20:8040, 192.0.2.21:8040\n",
                        "MTX_RDP_DEV_DORIS_BE=127.0.0.1:8040\n")
                .replace("192.0.2.10", "127.0.0.1");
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

    private Launch run(String envBody, Map<String, String> caller, Mode mode, String... args) throws Exception {
        Path workspace = Files.createTempDirectory(directory, "repo");
        Path recordDir = workspace.resolve("record");
        Files.createDirectories(recordDir);
        Files.createDirectories(workspace.resolve("scripts"));
        Files.copy(script(), workspace.resolve("scripts/run-devonly-chain.sh"), StandardCopyOption.REPLACE_EXISTING);
        Path envFile = workspace.resolve(".env");
        if (envBody != null) {
            Path target = mode == Mode.SYMLINK ? workspace.resolve("env-target") : envFile;
            Files.writeString(target, envBody);
            Files.setPosixFilePermissions(target, mode == Mode.WORLD_READABLE
                ? Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ)
                : Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            if (mode == Mode.SYMLINK) {
                Files.createSymbolicLink(envFile, target);
            }
            if (mode == Mode.ACL) {
                Process chmod = new ProcessBuilder("chmod", "+a", "group:staff allow read", target.toString()).start();
                assertEquals(0, chmod.waitFor(), "无法在临时 .env 上设置 ACL");
            }
        }
        Path mvnw = workspace.resolve("mvnw");
        Files.writeString(mvnw, """
            #!/bin/sh
            printf '%%s\\n' "$*" >> "%s"
            for arg in "$@"; do
              case "$arg" in
                -Dmdep.outputFile=*)
                  printf 'recorded.jar' > "${arg#-Dmdep.outputFile=}"
                  ;;
              esac
            done
            exit 0
            """.formatted(recordDir.resolve("mvnw.txt")));
        Files.setPosixFilePermissions(mvnw, executable());
        Path javaHome = workspace.resolve("java-home");
        Path javaBin = javaHome.resolve("bin");
        Files.createDirectories(javaBin);
        Files.writeString(javaBin.resolve("java"), """
            #!/bin/sh
            printf '%%s\\n' "$@" > "%s"
            env > "%s"
            exit 0
            """.formatted(recordDir.resolve("java.txt"), recordDir.resolve("env.txt")));
        Files.setPosixFilePermissions(javaBin.resolve("java"), executable());
        Path stdout = workspace.resolve("stdout.txt");
        Path stderr = workspace.resolve("stderr.txt");
        ProcessBuilder builder = new ProcessBuilder();
        builder.command(command(workspace, args));
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(name -> name.startsWith("MTX_RDP_"));
        environment.put("JAVA_HOME", javaHome.toString());
        environment.putAll(caller);
        builder.redirectOutput(stdout.toFile());
        builder.redirectError(stderr.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "启动脚本没有在限时内结束");
        String output = Files.readString(stdout) + Files.readString(stderr);
        Path javaFile = recordDir.resolve("java.txt");
        Path envDump = recordDir.resolve("env.txt");
        Path mvnwFile = recordDir.resolve("mvnw.txt");
        List<String> javaArgs = Files.exists(javaFile) ? Files.readAllLines(javaFile) : List.of();
        Map<String, String> recordedEnv = Files.exists(envDump) ? parseEnv(envDump) : Map.of();
        String mvnwLog = Files.exists(mvnwFile) ? Files.readString(mvnwFile) : "";
        return new Launch(process.exitValue(), Files.exists(javaFile), javaArgs, recordedEnv, mvnwLog, output);
    }

    private static Set<PosixFilePermission> executable() {
        return Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
    }

    private static List<String> command(Path workspace, String... args) {
        ArrayList<String> command = new ArrayList<>();
        command.add("sh");
        command.add(workspace.resolve("scripts/run-devonly-chain.sh").toString());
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

    private enum Mode {
        OWNER_ONLY,
        WORLD_READABLE,
        SYMLINK,
        ACL,
        ABSENT
    }

    private record Launch(int exitCode, boolean launched, List<String> javaArgs, Map<String, String> env, String mvnw,
        String output) {
    }
}
