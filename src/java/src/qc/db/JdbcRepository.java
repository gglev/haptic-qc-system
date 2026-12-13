package qc.db;

import qc.app.Batch;
import qc.model.*;
import qc.analysis.MovingAverageAnalyzer;
import qc.analysis.RawResponseAnalyzer;
import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;

public final class JdbcRepository {
    private final Connection connection;

    public JdbcRepository(Connection connection) {
        this.connection = connection;
    }

    public Batch loadBatch(String lotId, boolean lock) throws SQLException {
        Map<String, ProductModel> models = new LinkedHashMap<>();
        Map<String, Lot> lots = new LinkedHashMap<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT l.*, m.name FROM lot l JOIN product_model m USING (model_id) WHERE lot_id = ?"
                        + (lock ? " FOR UPDATE OF l" : ""))) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalArgumentException("Партия не найдена: " + lotId);
                }
                ProductModel model = new ProductModel(rows.getString("model_id"), rows.getString("name"));
                models.put(model.getId(), model);
                lots.put(lotId, new Lot(lotId, model, rows.getString("lot_number")));
            }
        }
        Map<String, Product> products = new LinkedHashMap<>();
        try (PreparedStatement query = connection.prepareStatement("SELECT * FROM product WHERE lot_id = ? ORDER BY product_id COLLATE \"C\"")) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString("product_id");
                    products.put(id, new Product(id, lots.get(lotId), rows.getString("serial_number")));
                }
            }
        }
        Map<String, Employee> employees = new LinkedHashMap<>();
        try (PreparedStatement query = connection.prepareStatement("SELECT * FROM employee"); ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString("employee_id");
                Employee person = rows.getString("role").equals("METROLOG")
                        ? new Metrolog(id, rows.getString("login"), rows.getString("full_name"))
                        : new Employee(id, rows.getString("login"), rows.getString("full_name"));
                employees.put(id, person);
            }
        }
        Map<String, Recipe> recipes = new LinkedHashMap<>();
        // Включаем и ошибочно выбранные методики: их модель проверит TestRun.
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT DISTINCT r.*, m.name AS model_name FROM recipe r
                JOIN product_model m USING (model_id)
                JOIN test_run t USING (recipe_id) JOIN product p USING (product_id)
                WHERE p.lot_id = ? ORDER BY r.recipe_id
                """)) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString("recipe_id");
                    String modelId = rows.getString("model_id");
                    ProductModel model = models.get(modelId);
                    if (model == null) {
                        model = new ProductModel(modelId, rows.getString("model_name"));
                        models.put(modelId, model);
                    }
                    int window = rows.getInt("window_size");
                    ResponseAnalyzer analyzer = window == 1 ? new RawResponseAnalyzer() : new MovingAverageAnalyzer(window);
                    recipes.put(id, new Recipe(id, model, rows.getString("version"), employees.get(rows.getString("approved_by")),
                            rows.getObject("approved_at", OffsetDateTime.class).toInstant().toString(), window, analyzer));
                }
            }
        }
        Map<String, Parameter> parameters = new LinkedHashMap<>();
        Map<String, RecipeLimit> limits = new LinkedHashMap<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT l.*, p.code, p.name, p.unit FROM recipe_limit l
                JOIN parameter p USING (parameter_id) WHERE p.code = ?
                """)) {
            query.setString(1, "peak_frequency_hz");
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    Recipe recipe = recipes.get(rows.getString("recipe_id"));
                    if (recipe == null) { continue; }
                    if (!rows.getString("unit").equals("Гц")) {
                        throw new IllegalArgumentException("Для частоты нужна единица Гц");
                    }
                    String id = rows.getString("parameter_id");
                    Parameter parameter = new Parameter(id, rows.getString("code"), rows.getString("name"), rows.getString("unit"));
                    parameters.put(id, parameter);
                    limits.put(recipe.getId(), new RecipeLimit(recipe, parameter, rows.getDouble("lower_limit"), rows.getDouble("upper_limit")));
                }
            }
        }
        Map<String, List<Measurement>> points = new LinkedHashMap<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT m.* FROM measurement m JOIN test_run t USING (run_id)
                JOIN product p USING (product_id) WHERE p.lot_id = ?
                ORDER BY m.run_id COLLATE "C", m.point_no
                """)) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    points.computeIfAbsent(rows.getString("run_id"), key -> new ArrayList<>())
                            .add(new Measurement(rows.getBigDecimal("point_no").toBigIntegerExact(),
                                    rows.getDouble("frequency_hz"), rows.getDouble("acceleration_m_s2")));
                }
            }
        }
        List<TestRun> runs = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT t.* FROM test_run t JOIN product p USING (product_id)
                WHERE p.lot_id = ? ORDER BY t.run_id COLLATE "C"
                """)) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString("run_id");
                    Recipe recipe = recipes.get(rows.getString("recipe_id"));
                    RecipeLimit limit = limits.get(recipe.getId());
                    if (limit == null) { throw new IllegalArgumentException("Не найден допуск частоты: " + recipe.getId()); }
                    runs.add(new TestRun(id, products.get(rows.getString("product_id")), recipe,
                            employees.get(rows.getString("operator_id")), rows.getObject("started_at", OffsetDateTime.class).toInstant().toString(),
                            limit, points.getOrDefault(id, List.of())));
                }
            }
        }
        return new Batch(models, lots, products, employees, recipes, parameters, new ArrayList<>(limits.values()), runs);
    }

    public void saveProtocols(List<TestRun> runs) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE test_run SET status = ?, peak_frequency_hz = ?, reason = ? WHERE run_id = ?")) {
            for (TestRun run : runs) {
                Map<String, Object> protocol = run.toProtocol();
                update.setString(1, run.getStatus());
                update.setObject(2, protocol.get("peak_frequency_hz"), Types.DOUBLE);
                update.setString(3, (String) protocol.get("reason"));
                update.setString(4, run.getId());
                if (update.executeUpdate() != 1) { throw new SQLException("Проверка исчезла при сохранении"); }
            }
        }
    }

    public List<Map<String, Object>> readProtocols(String lotId) throws SQLException {
        // Читаем именно сохраненные значения. Расчета и UPDATE здесь нет.
        loadLotExists(lotId);
        List<Map<String, Object>> protocols = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT t.*, p.serial_number, l.lower_limit, l.upper_limit
                FROM test_run t JOIN product p USING (product_id)
                JOIN recipe_limit l USING (recipe_id) JOIN parameter a USING (parameter_id)
                WHERE p.lot_id = ? AND a.code = ? ORDER BY t.run_id COLLATE "C"
                """)) {
            query.setString(1, lotId); query.setString(2, "peak_frequency_hz");
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    Map<String, Object> record = new LinkedHashMap<>();
                    for (String column : List.of("run_id", "product_id", "recipe_id", "serial_number", "status", "reason")) {
                        record.put(column, rows.getString(column));
                    }
                    record.put("started_at", rows.getObject("started_at", OffsetDateTime.class).toInstant().toString());
                    record.put("peak_frequency_hz", rows.getObject("peak_frequency_hz"));
                    record.put("lower_limit", rows.getDouble("lower_limit"));
                    record.put("upper_limit", rows.getDouble("upper_limit"));
                    protocols.add(record);
                }
            }
        }
        return protocols;
    }

    private void loadLotExists(String lotId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT lot_id FROM lot WHERE lot_id = ?")) {
            query.setString(1, lotId);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) { throw new IllegalArgumentException("Партия не найдена: " + lotId); }
            }
        }
    }
}
