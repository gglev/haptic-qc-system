package qc.db;

import qc.app.JsonIO;
import com.google.gson.GsonBuilder;
import java.nio.file.Path;
import java.sql.SQLException;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Map;

public final class DatabaseMain {
    private DatabaseMain() { }

    public static int run(String[] args, PrintStream output) {
        if (args.length < 2 || args.length > 3) {
            output.println("Запуск: sh db_run.sh check|analyze|show ID_партии [результат.json]");
            return 1;
        }
        Map<String, Object> result;
        try {
            result = DatabaseService.execute(args[0], args[1]);
        } catch (SQLException error) {
            output.println("Ошибка БД, SQLSTATE=" + error.getSQLState() + ". Операция не сохранена.");
            return 1;
        } catch (IllegalArgumentException error) {
            output.println("Ошибка данных: " + error.getMessage());
            return 1;
        }
        output.println(new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(result));
        if (args.length == 3) {
            try {
                JsonIO.saveProtocol(result, Path.of(args[2]));
            } catch (IOException error) {
                output.println("БД обработана успешно, но файл не сохранен. Повторите show с доступным путем.");
                return 2;
            }
        }
        return 0;
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out));
    }
}
