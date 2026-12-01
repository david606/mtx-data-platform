package com.mtx.rdp.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DevInfrastructureTest {

    @Test
    void descriptionOmitsAccountsAndPasswords() {
        DevInfrastructure infrastructure = configured("db.internal", 3307, "db.internal:19092");
        String description = infrastructure.publicDescription();

        assertFalse(description.contains("dev_only_user"));
        assertFalse(description.contains("invalid-example"));
        assertFalse(description.contains("jdbc:"));
        assertTrue(description.contains("db.internal:3307"));
    }

    @Test
    void addressAndPortComeFromConfiguration() {
        DevInfrastructure infrastructure = configured("10.8.8.8", 13306, "kafka.internal:19092");
        infrastructure.getDoris().setFeSqlHost("fe.internal");
        infrastructure.getDoris().setFeSqlPort(19030);
        infrastructure.getDoris().setFeHttpHost("fe.internal");
        infrastructure.getDoris().setFeHttpPort(18030);
        infrastructure.getDoris().setBeAllowlist("be-a.internal:18040,be-b.internal:18041");

        infrastructure.requireFor(DevelopmentPlacement.COMPANY);

        assertEquals("10.8.8.8", infrastructure.getMysql().getHost());
        assertEquals(13306, infrastructure.getMysql().getPort());
        assertEquals("kafka.internal:19092", infrastructure.getKafka().getBootstrapServers());
        assertEquals("be-a.internal:18040,be-b.internal:18041", infrastructure.getDoris().getBeAllowlist());
    }

    @Test
    void localAcceptsLoopbackAndRejectsCompanyAddresses() {
        DevInfrastructure local = configured("127.0.0.1", 3306, "127.0.0.1:9092");
        local.setPlacement("LOCAL");
        local.requireFor(DevelopmentPlacement.LOCAL);
        assertEquals("127.0.0.1:8040", local.getDoris().getBeAllowlist());

        DevInfrastructure companyHost = configured("127.0.0.1", 3306, "127.0.0.1:9092");
        companyHost.setPlacement("LOCAL");
        companyHost.getMysql().setHost("192.168.1.50");
        assertEquals("local 的 MySQL 只能使用 127.0.0.1", assertThrows(PlatformConfigurationException.class,
                () -> companyHost.requireFor(DevelopmentPlacement.LOCAL)).getMessage());

        DevInfrastructure companyBe = configured("127.0.0.1", 3306, "127.0.0.1:9092");
        companyBe.setPlacement("LOCAL");
        companyBe.getDoris().setBeAllowlist("127.0.0.1:8040,192.168.1.52:8040");
        assertEquals("local 的 Doris BE 只能使用 127.0.0.1", assertThrows(PlatformConfigurationException.class,
                () -> companyBe.requireFor(DevelopmentPlacement.LOCAL)).getMessage());
    }

    @Test
    void blankHostAndInvalidPortAreRejected() {
        DevInfrastructure blankHost = configured("db.internal", 3306, "db.internal:9092");
        blankHost.getMysql().setHost(" ");
        assertEquals("MySQL 主机不能为空", assertThrows(PlatformConfigurationException.class,
                () -> blankHost.requireFor(DevelopmentPlacement.COMPANY)).getMessage());

        DevInfrastructure invalidPort = configured("db.internal", 0, "db.internal:9092");
        assertEquals("MySQL 端口无效", assertThrows(PlatformConfigurationException.class,
                () -> invalidPort.requireFor(DevelopmentPlacement.COMPANY)).getMessage());
    }

    @Test
    void rootAccountIsRejected() {
        DevInfrastructure infrastructure = configured("db.internal", 3306, "db.internal:9092");
        infrastructure.getMysql().setUsername("root");

        PlatformConfigurationException exception = assertThrows(
                PlatformConfigurationException.class,
                () -> infrastructure.requireFor(DevelopmentPlacement.COMPANY));
        assertEquals("MySQL 账号不能为空，也不能使用 root", exception.getMessage());
        assertFalse(exception.getMessage().contains("invalid-example"));
    }

    @Test
    void blankPasswordFailsWithoutEchoingIt() {
        DevInfrastructure infrastructure = configured("db.internal", 3306, "db.internal:9092");
        infrastructure.getMysql().setPassword("   ");

        PlatformConfigurationException exception = assertThrows(
                PlatformConfigurationException.class,
                () -> infrastructure.requireFor(DevelopmentPlacement.COMPANY));

        assertEquals("MySQL 密码不能为空", exception.getMessage());
        assertFalse(exception.getMessage().contains("invalid-example"));
    }

    private static DevInfrastructure configured(String host, int mysqlPort, String kafkaBootstrap) {
        DevInfrastructure infrastructure = new DevInfrastructure();
        infrastructure.setPlacement("COMPANY");
        infrastructure.setScope(DevInfrastructure.SCOPE);
        DevInfrastructure.Mysql mysql = infrastructure.getMysql();
        mysql.setHost(host);
        mysql.setPort(mysqlPort);
        mysql.setDatabase("mtx_rdp_dev_only");
        mysql.setUsername("dev_only_user");
        mysql.setPassword("invalid-example");
        mysql.setConnectTimeout(Duration.ofSeconds(5));
        mysql.getPool().setMaximumSize(2);
        mysql.getPool().setMinimumIdle(0);
        DevInfrastructure.Kafka kafka = infrastructure.getKafka();
        kafka.setBootstrapServers(kafkaBootstrap);
        kafka.setConsumerGroup("");
        kafka.setSecurityProtocol("PLAINTEXT");
        kafka.getProducer().setAcks("all");
        kafka.getConsumer().setEnableAutoCommit(false);
        DevInfrastructure.Doris doris = infrastructure.getDoris();
        doris.setFeSqlHost(host);
        doris.setFeSqlPort(9030);
        doris.setFeHttpHost(host);
        doris.setFeHttpPort(8030);
        doris.setBeAllowlist(host + ":8040");
        doris.setDatabase("mtx_rdp_dev_only");
        doris.setUsername("dev_only_user");
        doris.setPassword("invalid-example");
        doris.setStreamLoadTimeout(Duration.ofSeconds(30));
        return infrastructure;
    }
}
