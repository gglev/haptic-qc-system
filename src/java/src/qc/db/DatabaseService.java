package qc.db;

import qc.app.Batch;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

public final class DatabaseService {
    private DatabaseService() { }

    public static Map<String, Object> execute(String operation, String lotId) throws SQLException {
        try (Connection connection = DatabaseConfig.connect()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            try {
                JdbcRepository repository = new JdbcRepository(connection);
                Map<String, Object> result;
                switch (operation) {
                    case "check" -> {
                        Batch batch = repository.loadBatch(lotId, false);
                        result = Map.of("lot_id", lotId, "valid", true, "runs", batch.getRuns().size());
                    }
                    case "analyze" -> {
                        Batch batch = repository.loadBatch(lotId, true);
                        result = batch.analyze();
                        repository.saveProtocols(batch.getRuns());
                    }
                    case "show" -> result = Map.of("test_runs", repository.readProtocols(lotId));
                    default -> throw new IllegalArgumentException("Команда должна быть check, analyze или show");
                }
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                connection.rollback();
                throw error;
            }
        }
    }
}
