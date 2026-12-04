package web;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.DriverManager;

/** Offline, one-time import of a pre-account web/desktop H2 database into an empty account. */
public final class LegacyDataMigration {
    private LegacyDataMigration() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("Usage: web.LegacyDataMigration EMAIL SOURCE_DATABASE_BASE WEB_DATA_DIR");
            System.exit(2);
        }
        Path source = Path.of(args[1] + ".mv.db").toAbsolutePath().normalize();
        Path directory = Path.of(args[2]).toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) throw new IllegalArgumentException("Quelldatenbank fehlt: " + source);
        AccountStore.User user = new AccountStore(directory).byEmail(args[0]);
        if (user == null) throw new IllegalArgumentException("Konto nicht gefunden: " + args[0]);
        Path target = directory.resolve("users").resolve(user.id() + ".mv.db");
        Files.createDirectories(target.getParent());
        if (Files.exists(target)) {
            try (var db = DriverManager.getConnection("jdbc:h2:file:" + target.toString().replaceFirst("\\.mv\\.db$", ""), "sa", "");
                 var statement = db.createStatement()) {
                for (String table : new String[]{"verein", "schwimmer", "mannschaft"}) {
                    try (var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                        rows.next();
                        if (rows.getLong(1) != 0) throw new IllegalStateException("Zielkonto enthält bereits Daten; Migration abgebrochen.");
                    }
                }
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM wettkampf WHERE name <> 'DMS2025'")) {
                    rows.next();
                    if (rows.getLong(1) != 0) throw new IllegalStateException("Zielkonto enthält bereits Wettkämpfe; Migration abgebrochen.");
                }
            }
        }
        try (var db = DriverManager.getConnection("jdbc:h2:file:" + source.toString().replaceFirst("\\.mv\\.db$", ""), "sa", "");
             var statement = db.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM wettkampf")) {
            rows.next(); // Verify that the source is a readable SimplxDMS database.
        }
        Path temporary = Files.createTempFile(target.getParent(), ".legacy-", ".mv.db");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        System.out.println("Datenbank für " + user.email() + " übernommen: " + target);
    }
}
