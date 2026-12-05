# SimplxDMS

SimplxDMS plant Mannschaftsaufstellungen für den Deutschen Mannschaftswettbewerb Schwimmen (DMS). Die Web-Anwendung verwendet denselben Java-Optimierer wie das Desktop-Programm. Jeder Account speichert seine Wettkämpfe, Schwimmer, Zeiten, Mannschaften und Starts dauerhaft auf dem Server.

## Web-Anwendung auf einem Ubuntu-Heimserver

Auf dem Server werden Docker Engine, das Docker-Compose-Plugin und ein bereits laufender Caddy-Dienst benötigt. Caddy muss **auf demselben Host** wie Docker laufen. Für den Server werden `compose.yaml` und eine lokale, nicht versionierte `.env` benötigt; das Docker-Image wird bei jedem Start aus der GitHub Container Registry geladen. Die CI-Pipeline testet Pull Requests und veröffentlicht erfolgreiche Commits auf `master` als Docker-Image. Den Reverse Proxy in der bestehenden Caddy-Konfiguration ergänzen.

```bash
cp .env.example .env
chmod 600 .env
docker compose up -d
docker compose ps
```

Vor dem ersten Start in `.env` `SIMPLXDMS_PUBLIC_URL` auf die **exakte HTTPS-Adresse im Browser** setzen, zum Beispiel `https://dms.example.com`, ohne abschließenden Schrägstrich. Compose veröffentlicht den Container ausschließlich auf `127.0.0.1:<SIMPLXDMS_LOCAL_PORT>`; andere Rechner erreichen diesen HTTP-Port nicht direkt. Caddy nimmt HTTPS-Anfragen entgegen und leitet sie lokal an diesen Port weiter.

Beispiel für einen Block in der **bestehenden** Caddyfile auf dem Docker-Host (`dms.example.com` und Port an `.env` anpassen):

```caddyfile
dms.example.com {
    request_body {
        max_size 11MB
    }
    reverse_proxy 127.0.0.1:8080 {
        transport http {
            response_header_timeout 600s
        }
    }
}
```

Caddy übernimmt TLS und Zertifikate in seiner bestehenden Installation. Bei einem internen Hostnamen die DNS-Auflösung und das Vertrauen in dessen Zertifikat wie bisher dort einrichten. Caddy muss die komplette Anwendung unter `/` weiterleiten, einschließlich `/api/` und `/auth/google/`. Eine andere Browser-Adresse als `SIMPLXDMS_PUBLIC_URL` verursacht beim Anmelden die Herkunftsfehlermeldung. Test des Backends: `curl http://127.0.0.1:<SIMPLXDMS_LOCAL_PORT>/api/auth/config`. Weitere Schritte stehen im [Docker-Leitfaden](docs/docker-home-server.md); der vollständige Ablauf ist in der [CI/CD-Entwicklerdokumentation](docs/ci-cd-pipeline.md) beschrieben.

### Konfiguration und Betrieb

| `.env`-Wert | Bedeutung |
|---|---|
| `SIMPLXDMS_LOCAL_PORT` | Host-Port für Caddy, nur an `127.0.0.1` gebunden; Standard `8080`. |
| `SIMPLXDMS_PUBLIC_URL` | Exakte öffentliche HTTPS-Origin; wichtig für Login und Google OAuth. |
| `SIMPLXDMS_LOG_FORMAT` / `SIMPLXDMS_LOG_LEVEL` | Logging-Format und Java-Loglevel. |
| `SIMPLXDMS_GOOGLE_CLIENT_ID` / `SIMPLXDMS_GOOGLE_CLIENT_SECRET` | Optionale Google-Anmeldung. |
| `JAVA_TOOL_OPTIONS` | Optionale JVM-Einstellungen; standardmäßig wird der Heap auf 75 % des Container-Speichers begrenzt. |

```bash
docker compose logs -f app
docker compose stop
docker compose start
docker compose up -d
```

Nach einer Änderung an `.env` `docker compose up -d` ausführen. `pull_policy: always` sorgt dafür, dass Docker das aktuelle veröffentlichte Image prüft und bei Bedarf lädt. Die Account-Datenbanken liegen im Docker-Volume `simplxdms_app_data`. Der bestehende Caddy-Dienst und dessen Zertifikate werden durch Compose nicht verwaltet. `docker compose down` erhält das App-Volume; `docker compose down -v` **löscht es**. Ein konsistentes Backup und die Wiederherstellung sind im [Docker-Leitfaden](docs/docker-home-server.md) beschrieben.

Der Server schreibt Anfragen und Fehler auf stderr. Das Textformat ist für `docker compose logs` gedacht, JSON-Zeilen für zentrale Log-Sammler. Jede Anfrage erhält eine `X-Request-ID`. Zugangsdaten, Cookies und Formularinhalte werden nicht protokolliert.

### Konten und Google-Anmeldung

Konten werden mit E-Mail-Adresse und Passwort (mindestens 12 Zeichen) erstellt. Passwörter werden mit eigenem zufälligem Salt und PBKDF2-HMAC-SHA256 (310.000 Iterationen) gespeichert. Sitzungen liegen serverseitig und laufen nach 30 Tagen ab. Google-Anmeldung ist optional: In der Google Cloud Console einen OAuth-Client vom Typ **Webanwendung** erstellen, `<SIMPLXDMS_PUBLIC_URL>/auth/google/callback` als autorisierte Weiterleitungs-URI eintragen, ID und Secret in `.env` setzen und `docker compose up -d` ausführen. Google verlangt für OAuth in der Regel eine registrierte Domain; eine private LAN-IP oder ein interner Name kann für die Weiterleitungs-URI ungeeignet sein. Ohne Google-Konfiguration funktioniert die Anmeldung per Passwort. Ein vorhandenes Passwortkonto kann Google im angemeldeten Zustand verknüpfen.

Die Anwendung verschickt keine Bestätigungs-E-Mails und hat keine automatische Passwortwiederherstellung. Sichere deshalb die Daten regelmäßig. Sie bietet Verein anlegen, CSV-Import von Schwimmern und Zeiten, DSV7-Import, Optimierung, Ergebnisansicht und CSV-Export.

### Vorhandene Web-Daten übernehmen

Die Container-Daten liegen unter `/data`. Wer bereits ein Web-Datenverzeichnis besitzt, stoppt die App und kopiert dessen **Inhalt** (`accounts.mv.db` und `users/`) in das neue Volume `app_data`. Der [Docker-Leitfaden](docs/docker-home-server.md) enthält den genauen Ablauf. Die alte gemeinsame Desktop-Datenbank wird nicht automatisch einem Konto zugeordnet; dafür gibt es `web.LegacyDataMigration` im JAR.

## Desktop-Anwendung

Desktop-Installer für Windows (`.msi`) und macOS (`.dmg`) stehen unter [Releases](../../releases). Die Installer bringen ihre eigene Java-Laufzeit mit. Unter Linux kann das Desktop-Programm mit JDK 21 und Maven aus dem Quellcode gestartet werden; ein Linux-Installationspaket wird nicht mehr gebaut.

```bash
mvn clean package
```

Die JAR liegt danach in `target/`. Die Web-JAR lässt sich für Entwicklungszwecke mit `mvn clean package -Dmain.class=web.WebServer` bauen. Auf einem Server ist Compose der vorgesehene Betriebsweg.

## Fehler melden und Lizenz

Für Fehler oder Wünsche bitte ein [Issue](../../issues) anlegen. Die Lizenz steht in [LICENSE](LICENSE).
