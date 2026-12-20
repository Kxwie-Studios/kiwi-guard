package dev.kxwie.studios.kxwieguard.log;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;

public class Logger {
    private static final Supplier<String> timeString = () -> {
        var date = LocalDateTime.now();
        var formatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
        return "[" + date.format(formatter) + "]";
    };

    private static void log(LogLevel level, String msg, Object... args) {
        var formatted = (args == null || args.length == 0) ? String.valueOf(msg) : String.format(msg, args);
        System.out.printf("%s%s %s %s%s%n", level.color(), timeString.get(), level.tag(), formatted, ConsoleColors.RESET);
    }

    public static void success(String msg, Object... args) {
        log(LogLevel.SUCCESS, msg, args);
    }

    public static void warn(String msg, Object... args) {
        log(LogLevel.WARN, msg, args);
    }

    public static void error(String msg, Object... args) {
        log(LogLevel.ERROR, msg, args);
    }

    public static void info(String msg, Object... args) {
        log(LogLevel.INFO, msg, args);
    }
}
