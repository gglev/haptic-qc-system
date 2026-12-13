package qc;

import qc.db.*;
import com.google.gson.*;
import java.sql.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.time.*;
import java.util.*;

public final class DbChecks {
    private static final List<String> rows = new ArrayList<>();
    private static int failed;
    private static int number;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    @FunctionalInterface
    private interface Scenario { String run() throws Exception; }
    private DbChecks() { }

    private static void sql(String command) throws SQLException {
        try (Connection c = DatabaseConfig.connect(); Statement s = c.createStatement()) { s.execute(command); }
    }
    private static String value(String command) throws SQLException {
        try (Connection c = DatabaseConfig.connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(command)) {
            r.next(); return r.getString(1);
        }
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
    private static void reset() throws Exception {
        sql("DROP TRIGGER IF EXISTS qc_test_fail ON test_run");
        sql("DROP FUNCTION IF EXISTS qc_test_fail()");
        sql("TRUNCATE measurement, test_run, recipe_limit, recipe, parameter, employee, product, lot, product_model CASCADE");
        sql(Files.readString(Path.of("../../db/seed.sql")));
    }
    private static String fresh() throws SQLException {
        return value("SELECT count(*) FROM test_run WHERE status='NEW'");
    }
    private static String state(String command, String expected) throws Exception {
        try { sql(command); throw new AssertionError("SQL ошибочно принят"); }
        catch (SQLException e) {
            require(expected.equals(e.getSQLState()), "SQLSTATE=" + e.getSQLState());
            require(fresh().equals("4"), "Исходные статусы изменились");
            return "SQLSTATE=" + e.getSQLState() + "; NEW=4";
        }
    }
    private static String rejected() throws Exception {
        try { DatabaseService.execute("analyze", "L1"); throw new AssertionError("Неверные данные приняты"); }
        catch (IllegalArgumentException e) {
            require(fresh().equals("4"), "Результаты изменились после ошибки");
            return e.getMessage() + "; NEW=4";
        }
    }
    private static JsonObject analyze() throws SQLException {
        return GSON.toJsonTree(DatabaseService.execute("analyze", "L1")).getAsJsonObject();
    }
    private static JsonObject normalized(JsonObject object) {
        JsonObject copy = object.deepCopy();
        for (JsonElement element : copy.getAsJsonArray("test_runs")) {
            JsonObject row = element.getAsJsonObject();
            row.addProperty("started_at", OffsetDateTime.parse(row.get("started_at").getAsString()).toInstant().toString());
        }
        return copy;
    }
    private static void scenario(String name, String operation, String action, String expected, Scenario test) throws Exception {
        number++;
        reset();
        String fact;
        boolean passed;
        try { fact = test.run(); passed = true; }
        catch (Exception | AssertionError e) { fact = e.getClass().getSimpleName() + ": " + e.getMessage(); passed = false; failed++; }
        String id = "T-%02d".formatted(number);
        rows.add("| " + id + " " + name + " | " + operation + "; " + action + " | " + expected + " | "
                + fact.replace("|", "/").replace("\n", " ") + " | " + (passed ? "PASS" : "FAIL") + " |");
        System.out.println(id + " " + (passed ? "PASS" : "FAIL") + " " + name + ": " + fact);
    }
    public static void main(String[] args) throws Exception {
        require(value("SELECT current_database()").equals("haptic_qc_test"), "Тесты разрешены только на отдельной БД haptic_qc_test");
        String version = value("SHOW server_version");
        scenario("Структура", "Хранение", "schema.sql и seed.sql", "9 таблиц; 4 проверки; 28 точек", () -> {
            require(value("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE'").equals("9"), "Число таблиц");
            require(fresh().equals("4") && value("SELECT count(*) FROM measurement").equals("28"), "Количество данных");
            return "9 таблиц; NEW=4; измерений=28";
        });
        scenario("Валидация", "check_response", "check L1", "valid=true, runs=4; без UPDATE", () -> {
            Map<String,Object> result = DatabaseService.execute("check", "L1");
            require(Boolean.TRUE.equals(result.get("valid")) && result.get("runs").equals(4) && fresh().equals("4"), "Проверка данных");
            return "valid=true; runs=4; NEW=4";
        });
        scenario("Сравнение с КТ3", "Обе функции расчета и save_protocol", "analyze L1", "Полный JSON совпадает после приведения времени к UTC", () -> {
            JsonObject actual = normalized(analyze());
            JsonObject expected = normalized(JsonParser.parseString(Files.readString(Path.of("examples/repeated_expected.json"))).getAsJsonObject());
            require(actual.equals(expected), "Результат не совпал с КТ3");
            require(value("SELECT string_agg(run_id||':'||status, ',' ORDER BY run_id) FROM test_run").equals("T1:PASS,T2:FAIL,T3:REVIEW,T4:PASS"), "Сохраненные статусы");
            return "JSON совпал";
        });
        scenario("Новый процесс", "Чтение сохраненного протокола", "analyze; новый JVM show L1", "T1 PASS 170; T2 FAIL 190; T3 REVIEW; T4 PASS 170", () -> {
            JsonArray expected = analyze().getAsJsonArray("test_runs");
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "qc.db.DatabaseMain", "show", "L1")
                    .redirectErrorStream(true).start();
            String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            require(child.waitFor() == 0, output);
            require(JsonParser.parseString(output).getAsJsonObject().getAsJsonArray("test_runs").equals(expected), "Сохраненные значения изменились");
            return "Новый JVM прочитал 4 протокола; значения совпали";
        });
        scenario("Повторный запуск", "analyze_response и save_protocol", "Два раза analyze L1", "Результат тот же; строк по-прежнему 4", () -> {
            JsonObject first = analyze(); require(first.equals(analyze()), "Результат изменился");
            require(value("SELECT count(*) FROM test_run").equals("4"), "Дубликаты"); return "Повторный результат совпал; строк=4";
        });
        scenario("Окно 1", "analyze_response", "UPDATE recipe SET window_size=1; analyze", "Частота T1=170", () -> {
            sql("UPDATE recipe SET window_size=1"); analyze();
            String frequency=value("SELECT peak_frequency_hz FROM test_run WHERE run_id='T1'"); require(frequency.equals("170"), frequency); return "T1 PASS 170 Гц";
        });
        scenario("Границы допуска", "analyze_response", "Допуск [170,170]; окно 3; analyze", "T1 PASS 170; T2 FAIL 190", () -> {
            sql("UPDATE recipe_limit SET lower_limit=170, upper_limit=170"); analyze();
            require(value("SELECT status FROM test_run WHERE run_id='T1'").equals("PASS"), "Нижняя/верхняя граница");
            require(value("SELECT status FROM test_run WHERE run_id='T2'").equals("FAIL"), "Выход за допуск"); return "T1 PASS 170; T2 FAIL 190";
        });
        scenario("Пустая партия", "summarize_batch", "INSERT lot L0 без изделий; analyze L0", "total=0; доли=null", () -> {
            sql("INSERT INTO lot VALUES ('L0','M1','EMPTY')");
            JsonObject summary = GSON.toJsonTree(DatabaseService.execute("analyze", "L0")).getAsJsonObject().getAsJsonObject("summary");
            require(summary.get("total").getAsInt()==0 && summary.get("pass_percent").isJsonNull() && summary.get("final_pass_percent").isJsonNull(), summary.toString());
            return "total=0; pass_percent=null; final_pass_percent=null";
        });
        scenario("Сетка частот", "check_response", "У T1 точки 1 frequency_hz=151", "Отказ; NEW=4", () -> {sql("UPDATE measurement SET frequency_hz=151 WHERE run_id='T1' AND point_no=1");return rejected();});
        scenario("Недостаточно точек", "check_response", "У T4 удалить точки с номером >3", "Отказ; NEW=4", () -> {sql("DELETE FROM measurement WHERE run_id='T4' AND point_no>3");return rejected();});
        scenario("Отрицательное ускорение", "CHECK", "У T1 ускорение точки 1 = -1", "SQLSTATE=23514; NEW=4", () -> state("UPDATE measurement SET acceleration_m_s2=-1 WHERE run_id='T1' AND point_no=1", "23514"));
        scenario("Дубликат точки", "PRIMARY KEY", "Повтор точки T1,1", "SQLSTATE=23505", () -> state("INSERT INTO measurement VALUES ('T1',1,999,1)", "23505"));
        scenario("Потерянная связь", "FOREIGN KEY", "У T1 product_id=missing", "SQLSTATE=23503", () -> state("UPDATE test_run SET product_id='missing' WHERE run_id='T1'", "23503"));
        scenario("Четное окно", "CHECK", "window_size=2", "SQLSTATE=23514", () -> state("UPDATE recipe SET window_size=2", "23514"));
        scenario("Неизвестный статус", "CHECK", "status=OK", "SQLSTATE=23514", () -> state("UPDATE test_run SET status='OK' WHERE run_id='T1'", "23514"));
        scenario("Нет партии", "Ввод", "analyze missing", "Понятная ошибка; NEW=4", () -> {
            try {DatabaseService.execute("analyze", "missing");throw new AssertionError("Нет отказа");}
            catch (IllegalArgumentException e) {require(fresh().equals("4"), "Статусы");return e.getMessage()+"; NEW=4";}
        });
        scenario("Параметризованный запрос", "Ввод", "ID партии L1' OR '1'='1", "Не найдена; NEW=4", () -> {
            try {DatabaseService.execute("analyze", "L1' OR '1'='1");throw new AssertionError("SQL интерпретирован");}
            catch (IllegalArgumentException e) {require(fresh().equals("4"), "Статусы");return "Партия не найдена; NEW=4";}
        });
        scenario("Роль метролога", "Бизнес-правило", "approved_by=E1 (OPERATOR)", "Отказ; NEW=4", () -> {sql("UPDATE recipe SET approved_by='E1'");return rejected();});
        scenario("Другая модель", "Бизнес-правило", "Методика R1 относится к M2", "Отказ; NEW=4", () -> {
            sql("INSERT INTO product_model VALUES ('M2','Другой LRA'); UPDATE recipe SET model_id='M2'");return rejected();
        });
        scenario("Откат сохранения", "save_protocol", "Тестовый триггер запрещает UPDATE T4 после T1–T3", "SQLSTATE=P0001; все 4 NEW", () -> {
            sql("CREATE FUNCTION qc_test_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.run_id='T4' THEN RAISE EXCEPTION 'test failure'; END IF; RETURN NEW; END $$; CREATE TRIGGER qc_test_fail BEFORE UPDATE ON test_run FOR EACH ROW EXECUTE FUNCTION qc_test_fail()");
            try {analyze();throw new AssertionError("Сбой не сработал");}
            catch(SQLException e) {require(e.getSQLState().equals("P0001") && fresh().equals("4"), "Неполный откат"); return "SQLSTATE=P0001; NEW=4; частично сохраненных строк=0";}
        });
        scenario("Ошибка файла после COMMIT", "Экспорт", "analyze L1 с недоступным каталогом результата", "Код 2; результаты есть в БД", () -> {
            Path directory=Files.createTempDirectory("qc-export-");
            try (PrintStream output=new PrintStream(new ByteArrayOutputStream())) {
                int code=DatabaseMain.run(new String[]{"analyze","L1",directory.resolve("missing/result.json").toString()},output);
                require(code==2 && fresh().equals("0"), "Не различаются БД и экспорт");return "Код 2; NEW=0; БД сохранена";
            } finally {Files.delete(directory);}
        });
        scenario("Удаление родителя", "ON DELETE RESTRICT", "DELETE product P2, у которого есть проверки", "SQLSTATE=23503", () -> state("DELETE FROM product WHERE product_id='P2'", "23503"));
        scenario("Удаление точек проверки", "ON DELETE CASCADE", "DELETE test_run T1", "Останется 21 точка; сирот нет", () -> {
            sql("DELETE FROM test_run WHERE run_id='T1'"); require(value("SELECT count(*) FROM measurement").equals("21"), "Точки не удалились");return "Точек=21; точек T1=0";
        });
        scenario("Дробный номер точки", "CHECK", "INSERT measurement ('T1',99.5,999,1)", "SQLSTATE=23514, без округления", () -> state("INSERT INTO measurement VALUES ('T1',99.5,999,1)", "23514"));
        scenario("Единица частоты", "Бизнес-правило", "unit=м вместо Гц", "Отказ; NEW=4", () -> {sql("UPDATE parameter SET unit='м'");return rejected();});
        scenario("Нет допуска", "Бизнес-правило", "DELETE recipe_limit", "Отказ; NEW=4", () -> {sql("DELETE FROM recipe_limit");return rejected();});
        scenario("NaN", "CHECK", "Ускорение NaN", "SQLSTATE=23514", () -> state("UPDATE measurement SET acceleration_m_s2='NaN' WHERE run_id='T1' AND point_no=1", "23514"));
        reset();
        String report = "# Тестовые сценарии КТ4\n\nДата прогона: " + LocalDate.now(ZoneId.of("Europe/Moscow"))
                + ". PostgreSQL " + version + ", Java " + System.getProperty("java.version") + ".\n\n"
                + "Все сценарии реально выполнены на отдельной БД haptic_qc_test. Перед каждым сценарием выполняются TRUNCATE девяти учебных таблиц и db/seed.sql. Исходное состояние: 4 NEW, 28 точек, окно 3, допуск 160–180 Гц. После прогона восстановлен seed. Команды запуска и создание отдельной БД приведены в src/java/README.md.\n\n"
                + "| ID и сценарий | Операция и действие | Ожидается | Фактически | Итог |\n| --- | --- | --- | --- | --- |\n"
                + String.join("\n",rows) + "\n\nПройдено: " + (number-failed) + " из " + number + ".\n\n"
                + "## Отладка\n\nD-01. В первой схеме point_no имел тип numeric(38,0). Проба INSERT ('T1',99.5,999,1) вернула point_no=100 вместо отказа. Тип заменен на numeric с CHECK: значение положительное, целое и меньше 1e38. Повторный сценарий T-24 проверяет отказ SQLSTATE=23514. Остальные сценарии выполнены повторно на исправленной схеме.\n\n"
                + "БД хранит started_at как timestamptz. При сравнении JSON оба времени приводятся к одному Instant UTC: 10:01+03:00 и 07:01Z обозначают одно событие. Числа, статусы, причины и все счетчики сравниваются без округления. T-20 намеренно вызывает отказ последнего UPDATE и проверяет откат предыдущих записей. T-21 проверяет отдельно успешный COMMIT и неудачный экспорт файла.\n";
        Path target=Path.of(args.length==0 ? "../../tests/test_cases.md" : args[0]);
        Files.writeString(target,report,StandardCharsets.UTF_8);
        System.out.println("Пройдено: "+(number-failed)+" из "+number);
        if(failed!=0) {System.exit(1);}
    }
}
