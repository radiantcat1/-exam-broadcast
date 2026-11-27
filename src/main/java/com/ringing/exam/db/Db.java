package com.ringing.exam.db;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;

@Component
public class Db {
    private static final Logger log = LoggerFactory.getLogger(Db.class);
    private final String jdbcUrl;

    public Db(@Value("${exam.db.path:data/broadcast.db}") String dbPath) {
        Path path = Path.of(dbPath).toAbsolutePath();
        try {
            Files.createDirectories(path.getParent());
        } catch (Exception e) {
            throw new IllegalStateException("数据库目录创建失败: " + path.getParent(), e);
        }
        this.jdbcUrl = "jdbc:sqlite:" + path;
    }

    public Connection open() throws Exception {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
        return conn;
    }

    @PostConstruct
    public void initSchema() throws Exception {
        String sql;
        try (InputStream in = new ClassPathResource("schema.sql").getInputStream()) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String clean = Arrays.stream(sql.split("\\R"))
                .map(String::strip)
                .filter(line -> !line.startsWith("--"))
                .reduce("", (a, b) -> a + "\n" + b);
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            for (String stmt : clean.split(";")) {
                if (!stmt.isBlank()) st.execute(stmt);
            }
            try (ResultSet rs = st.executeQuery(
                    "select count(*) from sqlite_master where type='table'")) {
                rs.next();
                log.info("数据库就绪: {} （已建 {} 张表）", jdbcUrl, rs.getInt(1));
            }
        }
    }
}
