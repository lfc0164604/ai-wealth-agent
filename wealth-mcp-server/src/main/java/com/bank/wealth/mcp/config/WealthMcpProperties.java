package com.bank.wealth.mcp.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("wealth.mcp")
public class WealthMcpProperties {
    /** 测试数据目录。 */
    private String dataDir = "./data";
    /** 工具调用留痕库。 */
    private String auditDb = "./data/runtime/mcp-audit.db";
    private String serverName = "wealth-mcp";
    private String serverVersion = "1.0.0";

    public Path dataPath() {
        return resolve(dataDir);
    }

    public Path auditDbPath() {
        return resolve(auditDb);
    }

    /**
     * 解析配置中的路径。相对路径先按启动时的工作目录解析；IDEA、Maven 的工作目录可能是模块目录，
     * 此时若路径的第一级目录只存在于上一级（工程根目录），改按工程根目录解析。
     */
    static Path resolve(String configured) {
        // 先规范化，去掉 "./" 前缀，否则路径的第一段会解析成 "."
        Path given = Path.of(configured).normalize();
        if (given.isAbsolute()) {
            return given.normalize();
        }
        Path p = given.toAbsolutePath().normalize();
        Path first = given.getName(0).toAbsolutePath();
        if (Files.exists(p) || Files.exists(first)) {
            return p;
        }
        Path projectRoot = Path.of("").toAbsolutePath().getParent();
        if (projectRoot != null && Files.exists(projectRoot.resolve(given.getName(0)))) {
            return projectRoot.resolve(given).normalize();
        }
        return p;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public String getAuditDb() {
        return auditDb;
    }

    public void setAuditDb(String auditDb) {
        this.auditDb = auditDb;
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public void setServerVersion(String serverVersion) {
        this.serverVersion = serverVersion;
    }
}
