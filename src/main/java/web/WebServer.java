package web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import database.dao.MannschaftDao;
import database.dao.SchwimmerDao;
import database.dao.VereinDao;
import database.dao.WettkampfDao;
import database.model.Geschlecht;
import database.model.Mannschaft;
import database.model.Verein;
import database.model.Wettkampf;
import service.MannschaftExportService;
import service.SchwimmerCsvImportService;
import service.TeamOptimizationService;
import service.WettkampfAnsichtService;
import service.WettkampfImportService;
import service.WettkampfService;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.nio.file.attribute.PosixFilePermission;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small same-origin web front end for the existing optimization services. */
public final class WebServer {
    private static final int MAX_UPLOAD = 10 * 1024 * 1024;
    private final Connection connection;
    private final AccountStore accounts;
    private final UserData userData;
    private final GoogleLogin google;
    private final String publicUrl;

    private WebServer(Connection connection) {
        this.connection = connection;
        this.accounts = null;
        this.userData = null;
        this.google = null;
        this.publicUrl = null;
    }

    private WebServer(AccountStore accounts, UserData userData, GoogleLogin google, String publicUrl) {
        this.connection = null;
        this.accounts = accounts;
        this.userData = userData;
        this.google = google;
        this.publicUrl = publicUrl;
    }

    public static void main(String[] args) throws Exception {
        ServerLogging.configure();
        int port = Integer.parseInt(System.getProperty("simplxdms.port",
                System.getenv().getOrDefault("SIMPLXDMS_PORT", "8080")));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Ungültiger Port");
        String bindAddress = System.getenv().getOrDefault("SIMPLXDMS_BIND_ADDRESS", "127.0.0.1");
        if (bindAddress.isBlank()) throw new IllegalArgumentException("SIMPLXDMS_BIND_ADDRESS fehlt.");
        InetAddress bind = InetAddress.getByName(bindAddress);
        String publicUrl = System.getenv().getOrDefault("SIMPLXDMS_PUBLIC_URL", "http://127.0.0.1:" + port);
        if (publicUrl.endsWith("/")) publicUrl = publicUrl.substring(0, publicUrl.length() - 1);
        URI publicUri = URI.create(publicUrl);
        if (publicUri.getHost() == null || publicUri.getRawQuery() != null || publicUri.getRawFragment() != null
                || publicUri.getUserInfo() != null
                || publicUri.getRawPath() != null && !publicUri.getRawPath().isEmpty()
                || !publicUri.getScheme().equals("https") && !(publicUri.getScheme().equals("http")
                && (publicUri.getHost().equals("localhost") || publicUri.getHost().equals("127.0.0.1"))))
            throw new IllegalArgumentException("SIMPLXDMS_PUBLIC_URL muss eine HTTPS-URL ohne Pfad sein.");
        if (!bind.isLoopbackAddress() && !"https".equals(publicUri.getScheme()))
            throw new IllegalArgumentException("Ein LAN-Bind benötigt eine HTTPS-SIMPLXDMS_PUBLIC_URL.");
        String directory = System.getenv().getOrDefault("SIMPLXDMS_DATA_DIR",
                System.getProperty("user.home") + "/.simplxdms-web");
        Path dataDirectory = Path.of(directory).toAbsolutePath().normalize();
        Files.createDirectories(dataDirectory);
        try {
            Files.setPosixFilePermissions(dataDirectory, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // Windows does not provide POSIX permissions.
        }
        AccountStore accounts = new AccountStore(dataDirectory);
        UserData userData = new UserData(dataDirectory);
        GoogleLogin google = new GoogleLogin(publicUrl);
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        server.createContext("/", new WebServer(accounts, userData, google, publicUrl)::handle);
        ExecutorService executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.start();
        ServerLogging.started(bind.getHostAddress(), port, publicUrl, dataDirectory.toString());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            ServerLogging.stopping();
            server.stop(10);
            executor.shutdown();
        }, "simplxdms-shutdown"));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String requestId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        exchange.setAttribute("requestId", requestId);
        exchange.getResponseHeaders().set("X-Request-ID", requestId);
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (method.equals("GET") && (path.equals("/") || path.equals("/app.js")
                    || path.equals("/style.css") || path.equals("/auth.css"))) {
                staticFile(exchange, path.equals("/") ? "index.html" : path.substring(1));
                return;
            }
            if (path.equals("/api/auth/me") && method.equals("GET")) {
                AccountStore.User user = currentUser(exchange);
                if (user == null) throw new ApiError(401, "Bitte anmelden.");
                json(exchange, 200, Map.of("email", user.email(), "hasPassword", user.hasPassword(),
                        "hasGoogle", user.hasGoogle(), "googleEnabled", google.enabled()));
                return;
            }
            if (path.equals("/api/auth/config") && method.equals("GET")) {
                json(exchange, 200, Map.of("googleEnabled", google.enabled()));
                return;
            }
            if (path.startsWith("/auth/google/")) {
                googleRoute(exchange, method, path);
                return;
            }
            if (path.startsWith("/api/auth/")) {
                if (!method.equals("POST")) throw new ApiError(405, "Methode nicht erlaubt.");
                checkOrigin(exchange);
                authRoute(exchange, path);
                return;
            }
            if (!path.startsWith("/api/")) throw new ApiError(404, "Seite nicht gefunden.");
            AccountStore.User user = currentUser(exchange);
            if (user == null) throw new ApiError(401, "Bitte anmelden.");
            if (!method.equals("GET")) checkOrigin(exchange);
            try (Connection db = userData.open(user.id())) {
                new WebServer(db).route(exchange, method, path);
            }
        } catch (ApiError e) {
            json(exchange, e.status, Map.of("error", e.getMessage()));
        } catch (AccountStore.AccountError e) {
            json(exchange, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ServerLogging.failure(requestId, "Unhandled request failure", e);
            json(exchange, 500, Map.of("error", "Serverfehler. Bitte später erneut versuchen."));
        } finally {
            int status = exchange.getResponseCode();
            long durationMs = (System.nanoTime() - started) / 1_000_000;
            String remote = exchange.getRemoteAddress().getAddress().getHostAddress();
            ServerLogging.request(requestId, exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    status, durationMs, remote);
            exchange.close();
        }
    }

    private void authRoute(HttpExchange exchange, String path) throws Exception {
        if (path.equals("/api/auth/logout")) {
            accounts.logout(cookie(exchange, "dms_session"));
            sessionCookie(exchange, "", 0);
            json(exchange, 200, Map.of("message", "Abgemeldet."));
            return;
        }
        Map<String, String> values = form(exchange);
        AccountStore.User user;
        if (path.equals("/api/auth/register"))
            user = accounts.register(required(values, "email"), required(values, "password"));
        else if (path.equals("/api/auth/login"))
            user = accounts.login(required(values, "email"), required(values, "password"));
        else throw new ApiError(404, "Funktion nicht gefunden.");
        accounts.logout(cookie(exchange, "dms_session"));
        AccountStore.Session session = accounts.createSession(user);
        sessionCookie(exchange, session.token(), 30 * 24 * 60 * 60);
        json(exchange, 200, Map.of("email", user.email()));
    }

    private void googleRoute(HttpExchange exchange, String method, String path) throws Exception {
        if (!method.equals("GET")) throw new ApiError(405, "Methode nicht erlaubt.");
        if (path.equals("/auth/google/start") || path.equals("/auth/google/link")) {
            AccountStore.User user = currentUser(exchange);
            if (path.endsWith("/link") && user == null) throw new ApiError(401, "Bitte zuerst anmelden.");
            GoogleLogin.Start flow = google.start(path.endsWith("/link") ? user.id() : null);
            exchange.getResponseHeaders().add("Set-Cookie", "dms_oauth=" + flow.state()
                    + "; Path=/auth/google; Max-Age=600; HttpOnly; SameSite=Lax" + secureCookie());
            redirect(exchange, flow.url());
        } else if (path.equals("/auth/google/callback")) {
            try {
                Map<String, String> values = params(exchange.getRequestURI().getRawQuery());
                GoogleLogin.Identity identity = google.finish(values.get("state"), cookie(exchange, "dms_oauth"), values.get("code"));
                if (identity.linkUserId() != null) {
                    AccountStore.User current = currentUser(exchange);
                    if (current == null || current.id() != identity.linkUserId())
                        throw new AccountStore.AccountError("Sitzung abgelaufen. Bitte erneut anmelden.");
                }
                AccountStore.User user = accounts.googleUser(identity.sub(), identity.email(), identity.linkUserId());
                accounts.logout(cookie(exchange, "dms_session"));
                AccountStore.Session session = accounts.createSession(user);
                sessionCookie(exchange, session.token(), 30 * 24 * 60 * 60);
                exchange.getResponseHeaders().add("Set-Cookie", "dms_oauth=; Path=/auth/google; Max-Age=0; HttpOnly; SameSite=Lax" + secureCookie());
                redirect(exchange, "/");
            } catch (AccountStore.AccountError e) {
                exchange.getResponseHeaders().add("Set-Cookie", "dms_oauth=; Path=/auth/google; Max-Age=0; HttpOnly; SameSite=Lax" + secureCookie());
                redirect(exchange, "/?authError=" + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8));
            } catch (Exception e) {
                ServerLogging.failure((String) exchange.getAttribute("requestId"),
                        "Google login callback failed", e);
                exchange.getResponseHeaders().add("Set-Cookie", "dms_oauth=; Path=/auth/google; Max-Age=0; HttpOnly; SameSite=Lax" + secureCookie());
                redirect(exchange, "/?authError=Google-Anmeldung+ist+fehlgeschlagen.+Bitte+erneut+versuchen.");
            }
        } else throw new ApiError(404, "Funktion nicht gefunden.");
    }

    private AccountStore.User currentUser(HttpExchange exchange) throws SQLException {
        return accounts.sessionUser(cookie(exchange, "dms_session"));
    }

    private static String cookie(HttpExchange exchange, String name) {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header == null) return null;
        for (String part : header.split(";")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && pair[0].equals(name)) return pair[1];
        }
        return null;
    }

    private void sessionCookie(HttpExchange exchange, String token, int age) {
        exchange.getResponseHeaders().add("Set-Cookie", "dms_session=" + token + "; Path=/; Max-Age=" + age
                + "; HttpOnly; SameSite=Lax" + secureCookie());
    }

    private String secureCookie() { return publicUrl.startsWith("https://") ? "; Secure" : ""; }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(302, -1);
    }

    private void route(HttpExchange exchange, String method, String path) throws Exception {
        Map<String, String> query = params(exchange.getRequestURI().getRawQuery());
        if (method.equals("GET") && path.equals("/api/state")) {
            state(exchange, query);
        } else if (method.equals("POST") && path.equals("/api/clubs")) {
            Map<String, String> form = form(exchange);
            String name = required(form, "name").trim();
            if (name.length() > 150) throw new ApiError(400, "Vereinsname ist zu lang.");
            Verein club = new Verein();
            club.setName(name);
            club.setFarbe("#1E90FF");
            new VereinDao(connection).insert(club);
            json(exchange, 201, Map.of("id", club.getId(), "message", "Verein erstellt."));
        } else if (method.equals("POST") && path.equals("/api/swimmers/import")) {
            Verein club = club(requiredId(query, "clubId"));
            byte[] data = body(exchange);
            Path file = Files.createTempFile("simplxdms-import-", ".csv");
            try {
                Files.write(file, data);
                SchwimmerCsvImportService service = new SchwimmerCsvImportService(connection);
                var swimmers = service.parse(file);
                // Repeated names add new times to the existing swimmer, as in the desktop import option.
                Set<Integer> existing = new java.util.HashSet<>();
                for (var swimmer : new SchwimmerDao(connection).findByVerein(club.getId())) existing.add(swimmer.getId());
                var result = service.importSwimmers(club, swimmers, existing);
                json(exchange, 200, Map.of("message", "Import abgeschlossen: " + result.neueSchwimmer()
                        + " neu, " + result.ergaenzteSchwimmer() + " ergänzt, "
                        + result.gespeicherteLeistungen() + " Zeiten gespeichert."));
            } finally {
                Files.deleteIfExists(file);
            }
        } else if (method.equals("POST") && path.equals("/api/competitions/import")) {
            String name = required(query, "name").trim();
            if (name.length() > 150) throw new ApiError(400, "Wettkampfname ist zu lang.");
            var result = new WettkampfImportService(connection).importiere(name, body(exchange));
            json(exchange, 201, Map.of("message", result.wettkampfName() + ": " + result.anzahlLaeufe() + " Läufe importiert."));
        } else if (method.equals("POST") && path.equals("/api/teams/optimize")) {
            Map<String, String> form = form(exchange);
            Verein club = club(requiredId(form, "clubId"));
            Wettkampf competition = competition(requiredId(form, "competitionId"));
            boolean male = gender(form) == Geschlecht.MAENNLICH;
            int gap = requiredId(form, "pauseGap");
            if (gap > 16) throw new ApiError(400, "Pausenlänge darf höchstens 16 sein.");
            String result = new TeamOptimizationService(connection)
                    .generateAndSaveTeamForClub(club, competition, male, gap);
            String message = result.substring(0, result.indexOf('\n') < 0
                    ? result.length() : result.indexOf('\n'));
            String teamName = message.substring("Mannschaft \"".length(), message.lastIndexOf('"'));
            int teamId = new MannschaftDao(connection).findByWettkampfUndVerein(competition.getId(), club.getId())
                    .stream().filter(team -> team.getBezeichnung().equals(teamName)).findFirst()
                    .orElseThrow().getId();
            json(exchange, 200, Map.of("message", message, "teamId", teamId));
        } else if (method.equals("POST") && path.equals("/api/teams/delete")) {
            Map<String, String> form = form(exchange);
            Mannschaft team = team(requiredId(form, "teamId"));
            new WettkampfService(connection).loescheMannschaft(team);
            json(exchange, 200, Map.of("message", "Mannschaft gelöscht."));
        } else if (method.equals("GET") && path.equals("/api/teams/export")) {
            Mannschaft team = team(requiredId(query, "teamId"));
            Wettkampf competition = competition(team.getWettkampfId());
            var rows = new MannschaftExportService(connection).ladeZeilen(team, competition, gender(query));
            if (rows.isEmpty()) throw new ApiError(404, "Keine Zuordnungen für diesen Export vorhanden.");
            StringBuilder csv = new StringBuilder();
            for (var row : rows) {
                for (int i = 0; i < row.size(); i++) {
                    if (i > 0) csv.append(';');
                    String value = row.get(i);
                    if (value.contains(";") || value.contains("\"") || value.contains("\n"))
                        csv.append('"').append(value.replace("\"", "\"\"")).append('"');
                    else csv.append(value);
                }
                csv.append('\n');
            }
            byte[] bytes = csv.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/csv; charset=utf-8");
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=mannschaft.csv");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        } else {
            throw new ApiError(404, "Funktion nicht gefunden.");
        }
    }

    private void state(HttpExchange exchange, Map<String, String> query) throws Exception {
        List<Object> clubs = new ArrayList<>();
        Map<Integer, String> clubNames = new LinkedHashMap<>();
        for (Verein club : new VereinDao(connection).findAll()) {
            clubs.add(Map.of("id", club.getId(), "name", club.getName()));
            clubNames.put(club.getId(), club.getName());
        }
        List<Object> competitions = new ArrayList<>();
        List<Object> overview = new ArrayList<>();
        MannschaftDao allTeams = new MannschaftDao(connection);
        for (Wettkampf competition : new WettkampfDao(connection).findAll()) {
            competitions.add(Map.of("id", competition.getId(), "name", competition.getName()));
            List<Object> tournamentTeams = new ArrayList<>();
            for (Mannschaft team : allTeams.findByWettkampf(competition.getId())) {
                tournamentTeams.add(Map.of("id", team.getId(), "name", team.getBezeichnung(),
                        "clubId", team.getVereinId(), "club", clubNames.getOrDefault(team.getVereinId(), ""),
                        "starts", allTeams.countStarts(team.getId()),
                        "gender", team.getBezeichnung().contains("weiblich") ? "w" : "m"));
            }
            overview.add(Map.of("id", competition.getId(), "name", competition.getName(), "teams", tournamentTeams));
        }
        List<Object> swimmers = new ArrayList<>();
        List<Object> teams = new ArrayList<>();
        Map<String, Object> view = Map.of("sections", List.of(), "runs", List.of());
        int clubId = optionalId(query, "clubId");
        int competitionId = optionalId(query, "competitionId");
        if (clubId > 0 && new VereinDao(connection).findById(clubId) != null) {
            for (var swimmer : new SchwimmerDao(connection).findByVerein(clubId))
                swimmers.add(Map.of("name", swimmer.getVorname() + " " + swimmer.getName(),
                        "gender", swimmer.getGeschlecht()));
            if (competitionId > 0 && new WettkampfDao(connection).findById(competitionId) != null) {
                Mannschaft selected = null;
                int teamId = optionalId(query, "teamId");
                for (Mannschaft team : new MannschaftDao(connection).findByWettkampfUndVerein(competitionId, clubId)) {
                    teams.add(Map.of("id", team.getId(), "name", team.getBezeichnung()));
                    if (team.getId() == teamId) selected = team;
                }
                var schedule = new WettkampfAnsichtService(connection).lade(competitionId, selected, gender(query));
                List<Object> runs = new ArrayList<>();
                for (var run : schedule.laeufe()) runs.add(Map.of("section", run.abschnitt(),
                        "number", run.wettkampfNummer(), "event", run.distanz() + "m " + run.lage(),
                        "assignment", run.zuordnung()));
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("sections", schedule.abschnitte());
                details.put("runs", runs);
                details.put("points", schedule.mannschaftspunkte());
                view = details;
            }
        }
        json(exchange, 200, Map.of("clubs", clubs, "competitions", competitions, "overview", overview,
                "swimmers", swimmers, "teams", teams, "view", view));
    }

    private Verein club(int id) throws SQLException {
        Verein value = new VereinDao(connection).findById(id);
        if (value == null) throw new ApiError(404, "Verein nicht gefunden.");
        return value;
    }

    private Wettkampf competition(int id) throws SQLException {
        Wettkampf value = new WettkampfDao(connection).findById(id);
        if (value == null) throw new ApiError(404, "Wettkampf nicht gefunden.");
        return value;
    }

    private Mannschaft team(int id) throws SQLException {
        // Check the team through its existing DAO without trusting a client supplied club ID.
        try (var statement = connection.prepareStatement("SELECT wettkampf_id FROM mannschaft WHERE id = ?")) {
            statement.setInt(1, id);
            try (var rows = statement.executeQuery()) {
                if (rows.next()) for (Mannschaft value : new MannschaftDao(connection).findByWettkampf(rows.getInt(1)))
                    if (value.getId() == id) return value;
            }
        }
        throw new ApiError(404, "Mannschaft nicht gefunden.");
    }

    private static Geschlecht gender(Map<String, String> values) {
        String value = values.getOrDefault("gender", "m");
        if (value.equals("m")) return Geschlecht.MAENNLICH;
        if (value.equals("w")) return Geschlecht.WEIBLICH;
        throw new ApiError(400, "Geschlecht muss m oder w sein.");
    }

    private static int optionalId(Map<String, String> values, String key) {
        try {
            String raw = values.getOrDefault(key, "");
            int value = raw.isBlank() ? 0 : Integer.parseInt(raw);
            if (value < 0) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new ApiError(400, "Ungültiger Wert: " + key);
        }
    }

    private static int requiredId(Map<String, String> values, String key) {
        int value = optionalId(values, key);
        if (key.equals("pauseGap")) return value;
        if (value == 0) throw new ApiError(400, "Fehlender Wert: " + key);
        return value;
    }

    private static String required(Map<String, String> values, String key) {
        String value = values.getOrDefault(key, "").trim();
        if (value.isEmpty()) throw new ApiError(400, "Fehlender Wert: " + key);
        return value;
    }

    private static Map<String, String> form(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.startsWith("application/x-www-form-urlencoded"))
            throw new ApiError(415, "Formulardaten erwartet.");
        return params(new String(body(exchange), StandardCharsets.UTF_8));
    }

    private static Map<String, String> params(String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw != null && !raw.isEmpty()) for (String part : raw.split("&")) {
            String[] pair = part.split("=", 2);
            result.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.length > 1 ? pair[1] : "", StandardCharsets.UTF_8));
        }
        return result;
    }

    private static byte[] body(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_UPLOAD + 1);
        if (bytes.length > MAX_UPLOAD) throw new ApiError(413, "Datei ist zu groß (maximal 10 MB).");
        return bytes;
    }

    private void checkOrigin(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (!isAllowedOrigin(publicUrl, origin)) {
            ServerLogging.rejectedOrigin((String) exchange.getAttribute("requestId"), origin, publicUrl);
            throw new ApiError(403, "Anfrage von anderer Herkunft abgelehnt.");
        }
    }

    static boolean isAllowedOrigin(String publicUrl, String origin) {
        if (publicUrl.equals(origin)) return true;
        // The local server binds to IPv4 loopback; browsers may use either name for it.
        URI configured = URI.create(publicUrl);
        if (!"http".equals(configured.getScheme()) || configured.getPort() < 1
                || !("localhost".equals(configured.getHost()) || "127.0.0.1".equals(configured.getHost())))
            return false;
        return ("http://localhost:" + configured.getPort()).equals(origin)
                || ("http://127.0.0.1:" + configured.getPort()).equals(origin);
    }

    private static void staticFile(HttpExchange exchange, String name) throws IOException {
        try (var input = WebServer.class.getResourceAsStream("/web/" + name)) {
            if (input == null) throw new ApiError(404, "Seite nicht gefunden.");
            byte[] bytes = input.readAllBytes();
            String type = name.endsWith(".css") ? "text/css" : name.endsWith(".js")
                    ? "text/javascript" : "text/html";
            exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; style-src 'self'; script-src 'self'");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void json(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = encode(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String encode(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            List<String> fields = new ArrayList<>();
            map.forEach((key, item) -> fields.add(encode(key.toString()) + ":" + encode(item)));
            return "{" + String.join(",", fields) + "}";
        }
        if (value instanceof Iterable<?> values) {
            List<String> items = new ArrayList<>();
            values.forEach(item -> items.add(encode(item)));
            return "[" + String.join(",", items) + "]";
        }
        StringBuilder text = new StringBuilder("\"");
        for (char c : value.toString().toCharArray()) {
            switch (c) {
                case '"' -> text.append("\\\"");
                case '\\' -> text.append("\\\\");
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                default -> { if (c < 32) text.append(String.format("\\u%04x", (int) c)); else text.append(c); }
            }
        }
        return text.append('"').toString();
    }

    private static final class ApiError extends RuntimeException {
        final int status;
        ApiError(int status, String message) { super(message); this.status = status; }
    }
}
