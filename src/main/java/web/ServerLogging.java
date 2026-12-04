package web;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.ConsoleHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Server events can be read in a terminal or collected as JSON lines. */
final class ServerLogging {
    private static final Logger LOG = Logger.getLogger("web.WebServer");

    private ServerLogging() { }

    static void configure() {
        String configured = System.getenv().getOrDefault("SIMPLXDMS_LOG_LEVEL", "INFO");
        Level level;
        try {
            level = Level.parse(configured.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Ungültiger SIMPLXDMS_LOG_LEVEL: " + configured, e);
        }
        String format = System.getenv().getOrDefault("SIMPLXDMS_LOG_FORMAT", "text");
        if (!format.equals("text") && !format.equals("json"))
            throw new IllegalArgumentException("SIMPLXDMS_LOG_FORMAT muss text oder json sein.");
        Logger logger = Logger.getLogger("web");
        logger.setUseParentHandlers(false);
        for (var handler : logger.getHandlers()) logger.removeHandler(handler);
        ConsoleHandler console = new ConsoleHandler();
        console.setFormatter(format.equals("json") ? new JsonFormatter() : new TextFormatter());
        console.setLevel(level);
        logger.addHandler(console);
        logger.setLevel(level);
    }

    static void started(String bindAddress, int port, String publicUrl, String dataDirectory) {
        event(Level.INFO, "started", Map.of("bind", bindAddress + ":" + port,
                "publicUrl", publicUrl, "dataDirectory", dataDirectory), null);
    }

    static void stopping() {
        event(Level.INFO, "stopping", Map.of(), null);
    }

    static void request(String id, String method, String path, int status, long durationMs, String remote) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("requestId", id);
        fields.put("method", method);
        fields.put("path", path);
        fields.put("status", status);
        fields.put("durationMs", durationMs);
        fields.put("remote", remote);
        event(Level.INFO, "request", fields, null);
    }

    static void rejectedOrigin(String id, String origin, String expected) {
        event(Level.WARNING, "origin_rejected", Map.of("requestId", id,
                "origin", origin == null ? "(missing)" : origin, "expected", expected), null);
    }

    static void failure(String id, String message, Exception cause) {
        event(Level.SEVERE, "error", Map.of("requestId", id, "message", message), cause);
    }

    private static void event(Level level, String name, Map<String, Object> fields, Throwable error) {
        LogRecord record = new LogRecord(level, name);
        record.setLoggerName(LOG.getName());
        record.setParameters(new Object[] { new Event(fields) });
        record.setThrown(error);
        LOG.log(record);
    }

    private record Event(Map<String, Object> fields) { }

    private static Event event(LogRecord record) {
        Object[] values = record.getParameters();
        return values != null && values.length == 1 && values[0] instanceof Event value ? value : null;
    }

    private static final class TextFormatter extends Formatter {
        @Override
        public String format(LogRecord record) {
            Event event = event(record);
            StringBuilder line = new StringBuilder();
            line.append(DateTimeFormatter.ISO_INSTANT.format(record.getInstant())).append(' ')
                    .append(switch (record.getLevel().getName()) {
                        case "SEVERE" -> "ERROR";
                        case "WARNING" -> "WARN ";
                        default -> "INFO ";
                    }).append(' ');
            if (event == null) line.append(formatMessage(record));
            else {
                Map<String, Object> fields = event.fields();
                switch (record.getMessage()) {
                    case "started" -> line.append("Server started on ").append(fields.get("bind"))
                            .append(" (public URL: ").append(fields.get("publicUrl"))
                            .append(", data: ").append(fields.get("dataDirectory")).append(')');
                    case "stopping" -> line.append("Server stopping");
                    case "request" -> line.append(fields.get("method")).append(' ')
                            .append(quote((String) fields.get("path"))).append(" → ")
                            .append(fields.get("status")).append(" in ").append(fields.get("durationMs"))
                            .append(" ms from ").append(fields.get("remote"))
                            .append(" [").append(fields.get("requestId")).append(']');
                    case "origin_rejected" -> line.append("Rejected origin ")
                            .append(quote((String) fields.get("origin"))).append("; expected ")
                            .append(quote((String) fields.get("expected")))
                            .append(" [").append(fields.get("requestId")).append(']');
                    case "error" -> line.append(fields.get("message"))
                            .append(" [").append(fields.get("requestId")).append(']');
                    default -> line.append(formatMessage(record));
                }
            }
            if (record.getThrown() != null) line.append("\n").append(stack(record.getThrown()).stripTrailing());
            return line.append('\n').toString();
        }
    }

    private static final class JsonFormatter extends Formatter {
        @Override
        public String format(LogRecord record) {
            StringBuilder line = new StringBuilder(256);
            line.append("{\"timestamp\":").append(quote(DateTimeFormatter.ISO_INSTANT.format(record.getInstant())))
                    .append(",\"level\":").append(quote(record.getLevel().getName()))
                    .append(",\"event\":").append(quote(record.getMessage()));
            Event event = event(record);
            if (event != null) for (var entry : event.fields().entrySet())
                line.append(',').append(quote(entry.getKey())).append(':').append(jsonValue(entry.getValue()));
            if (record.getThrown() != null)
                line.append(",\"exception\":").append(quote(stack(record.getThrown())));
            return line.append("}\n").toString();
        }
    }

    private static String stack(Throwable error) {
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    private static String jsonValue(Object value) {
        return value instanceof Number || value instanceof Boolean ? value.toString() : quote((String) value);
    }

    private static String quote(String text) {
        if (text == null) return "null";
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            switch (character) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (character < 0x20) result.append(String.format("\\u%04x", (int) character));
                    else result.append(character);
                }
            }
        }
        return result.append('"').toString();
    }
}
