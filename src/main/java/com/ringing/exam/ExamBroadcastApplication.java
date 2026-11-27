package com.ringing.exam;

import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import java.sql.*;

@SpringBootApplication
public class ExamBroadcastApplication {
    public static void main(String[] args) {
        SpringApplication.run(ExamBroadcastApplication.class, args);
    }

    @Bean
    CommandLineRunner checkSqlite() {
        return args -> {
            try (Connection c = DriverManager.getConnection("jdbc:sqlite::memory:");
                 Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("select sqlite_version()")) {
                rs.next();
                LoggerFactory.getLogger(getClass())
                        .info("SQLite OK, version={}", rs.getString(1));
            }
        };
    }
}
