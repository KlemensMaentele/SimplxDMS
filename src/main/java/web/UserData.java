package web;

import database.dao.DisziplinDao;
import service.StartupService;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One persistent H2 tournament database per account. IDs never come from request parameters. */
final class UserData {
    private final Path directory;
    private final Set<Long> initialized = ConcurrentHashMap.newKeySet();

    UserData(Path directory) throws java.io.IOException {
        this.directory = directory.resolve("users");
        Files.createDirectories(this.directory);
    }

    Connection open(long userId) throws Exception {
        if (userId <= 0) throw new IllegalArgumentException("Ungültiges Benutzerkonto");
        String url = "jdbc:h2:file:" + directory.resolve(Long.toString(userId)).toAbsolutePath();
        Connection connection = DriverManager.getConnection(url, "sa", "");
        try {
            if (!initialized.contains(userId)) initialize(userId, connection);
            return connection;
        } catch (Exception e) {
            connection.close();
            throw e;
        }
    }

    private synchronized void initialize(long userId, Connection connection) throws Exception {
        if (initialized.contains(userId)) return;
        try (InputStream input = UserData.class.getResourceAsStream("/db/schema.sql")) {
            if (input == null) throw new IllegalStateException("Datenbankschema fehlt.");
            try (var statement = connection.createStatement()) {
                statement.execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        new DisziplinDao(connection).initDefaultDisziplinen();
        StartupService startup = new StartupService(connection);
        startup.importBundledReferenceTimesIfMissing();
        startup.importBundledIfEmpty();
        initialized.add(userId);
    }
}
