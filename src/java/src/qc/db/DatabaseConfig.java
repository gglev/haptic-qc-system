package qc.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

public final class DatabaseConfig {
    private DatabaseConfig() { }

    public static Connection connect() throws SQLException {
        String url = System.getenv("QC_DB_URL");
        String user = System.getenv("QC_DB_USER");
        String password = System.getenv("QC_DB_PASSWORD");
        if (url == null || user == null || password == null || user.isBlank()) {
            throw new IllegalArgumentException("Задайте QC_DB_URL, QC_DB_USER и QC_DB_PASSWORD");
        }
        if (!url.startsWith("jdbc:postgresql:") || url.contains("password=") || url.contains("user=")) {
            throw new IllegalArgumentException("Нужен JDBC URL PostgreSQL без логина и пароля");
        }
        Properties options = new Properties();
        options.setProperty("user", user);
        options.setProperty("password", password);
        options.setProperty("connectTimeout", "5");
        options.setProperty("socketTimeout", "30");
        options.setProperty("ApplicationName", "haptic-qc");
        return DriverManager.getConnection(url, options);
    }
}
