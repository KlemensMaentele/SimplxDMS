# SimplxDMS

Desktop-Programm zur Planung von Mannschaftsaufstellungen für den Deutschen Mannschaftswettbewerb Schwimmen (DMS). Es läuft unter Windows, Linux und macOS und braucht keine Java-Installation.

## Web-Anwendung selbst hosten

Die Web-Oberfläche nutzt denselben Java-Optimierer. Jedes Konto erhält eine eigene H2-Datenbank auf dem Server; Turniere, Vereine, Schwimmer, Zeiten, Mannschaften und Starts bleiben zwischen Logins erhalten und sind für andere Konten nicht sichtbar. Voraussetzung auf dem Server: JDK 21 oder neuer und Maven. Aus dem Projektverzeichnis zuerst das JAR bauen:

```bash
mvn clean package -Dmain.class=web.WebServer
```

Nach Abschluss des Builds den Server mit einem **zweiten, separaten Befehl** lokal starten:

```bash
java -Dsimplxdms.port=8080 -jar target/SimplxDMS-1.0-SNAPSHOT.jar
```

Danach ist die Anwendung unter <http://127.0.0.1:8080/> erreichbar. Für den Betrieb hinter nginx beim Start stattdessen Datenverzeichnis und öffentliche URL setzen:

```bash
SIMPLXDMS_DATA_DIR=/var/lib/simplxdms SIMPLXDMS_PUBLIC_URL=https://dms.example.org \
  java -Dsimplxdms.port=8080 -jar target/SimplxDMS-1.0-SNAPSHOT.jar
```

`SIMPLXDMS_DATA_DIR` muss für den Java-Prozess beschreibbar sein; ohne diese Variable wird `~/.simplxdms-web` verwendet. Darin liegen `accounts.mv.db` und `users/<KONTO-ID>.mv.db`. Diesen Ordner regelmäßig sichern und nur für das Serverkonto lesbar machen. `SIMPLXDMS_PUBLIC_URL` muss exakt die öffentliche HTTPS-Adresse ohne abschließenden Schrägstrich sein. Lokal ohne nginx ist der Standard `http://127.0.0.1:8080`; `localhost` mit demselben Port funktioniert ebenfalls. Wenn eine öffentliche URL konfiguriert ist, die Anwendung über genau diese URL öffnen. Der Java-Server lauscht standardmäßig nur auf `127.0.0.1`; nginx übernimmt die Verbindung aus dem LAN. Beispiel (Domain und Zertifikat anpassen):

```nginx
server {
    listen 443 ssl;
    server_name dms.example.org;
    ssl_certificate /etc/letsencrypt/live/dms.example.org/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/dms.example.org/privkey.pem;

    client_max_body_size 10m;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 600s;
    }
}
```

Der Server schreibt standardmäßig lesbare Logs nach stderr. Mit `SIMPLXDMS_LOG_FORMAT=json` werden dieselben Ereignisse als JSON-Zeilen ausgegeben. `SIMPLXDMS_LOG_LEVEL` setzt den Java-Loglevel (Standard `INFO`, z. B. `WARNING` für weniger Zugriffslogs). Jede Anfrage erhält eine `X-Request-ID`, die auch im Zugriffslog und bei unerwarteten Fehlern erscheint. Pro Anfrage werden Methode, Pfad **ohne Query-String**, Status, Dauer und die Adresse des direkten Clients geloggt. Hinter nginx ist das normalerweise `127.0.0.1`; die tatsächliche Client-IP steht im nginx-Zugriffslog. Passwörter, Cookies und Formularinhalte werden nicht geloggt.

### Linux-Serverpaket (Debian/Ubuntu)

Das separate Paket `simplxdms-web` installiert den Web-Server als systemd-Dienst. Es benötigt eine Java-21-Laufzeit und setzt diese als Paketabhängigkeit voraus. Es wird bei Releases zusätzlich zum Desktop-Installer bereitgestellt. Aus dem Quellcode lokal bauen:

```bash
mvn clean package -Dmain.class=web.WebServer
bash packaging/linux/build-deb.sh 1.0.1
sudo apt install ./dist/simplxdms-web_1.0.1_amd64.deb
```

Auf ARM64 heißt die Datei entsprechend `simplxdms-web_1.0.1_arm64.deb`. Bei der Installation werden der Dienst `simplxdms-web` und ein eigenes Systemkonto angelegt; der Dienst wird automatisch gestartet. Er lauscht zunächst nur auf `127.0.0.1:8080`. Alle Laufzeiteinstellungen stehen in `/etc/simplxdms-web.conf` (Vorlage: [simplxdms-web.conf](packaging/linux/simplxdms-web.conf)). Diese Datei ist nur für root lesbar; systemd gibt die Werte an den Dienst weiter. Sie bleibt bei Paket-Upgrades erhalten. Mit `sudoedit /etc/simplxdms-web.conf` bearbeiten; die Einträge haben das Format `NAME=Wert` ohne `export`. Danach:

```bash
sudo systemctl restart simplxdms-web
sudo systemctl status simplxdms-web
sudo journalctl -u simplxdms-web -f -o cat
```

Weitere Befehle: `sudo systemctl stop simplxdms-web`, `sudo systemctl start simplxdms-web`, `sudo systemctl enable simplxdms-web` und `sudo systemctl disable simplxdms-web`. journald übernimmt Aufbewahrung und Rotation. Die Daten liegen standardmäßig unter `/var/lib/simplxdms`; sie bleiben bei Paket-Upgrades und Deinstallation erhalten. Werden vorhandene Daten dorthin kopiert, müssen sie dem Dienstkonto gehören (`sudo chown -R simplxdms:simplxdms /var/lib/simplxdms`).

| Einstellung in `/etc/simplxdms-web.conf` | Bedeutung |
|---|---|
| `SIMPLXDMS_BIND_ADDRESS` | Bind-Adresse, standardmäßig `127.0.0.1`. Nur ändern, wenn ein Reverse Proxy auf einem anderen Rechner läuft. |
| `SIMPLXDMS_PORT` | Interner Java-Port, standardmäßig `8080`. |
| `SIMPLXDMS_PUBLIC_URL` | Exakte Browser-URL ohne `/` am Ende; für LAN-Zugriff HTTPS verwenden. |
| `SIMPLXDMS_DATA_DIR` | Speicherort für Konten und Wettkampfdaten, standardmäßig `/var/lib/simplxdms`. Ein anderer Pfad braucht Schreibrechte für `simplxdms`. |
| `SIMPLXDMS_LOG_FORMAT`, `SIMPLXDMS_LOG_LEVEL` | `text` oder `json`; Log-Level standardmäßig `INFO`. |
| `SIMPLXDMS_GOOGLE_CLIENT_ID`, `SIMPLXDMS_GOOGLE_CLIENT_SECRET` | Optionale Google-Anmeldung. |
| `SIMPLXDMS_JAVA_BIN`, `SIMPLXDMS_JAVA_MAX_HEAP` | Optionale Java-Laufzeit und Speichergrenze, z. B. `512m`. |

Für einen Ubuntu-Heimserver gibt es einen [Rollout-Leitfaden](docs/ubuntu-home-server.md) mit LAN-DNS, HTTPS/nginx, Firewall, Backup und Update-Schritten.

Konten werden mit E-Mail-Adresse und Passwort (mindestens 12 Zeichen) erstellt. Passwörter werden mit einem eigenen zufälligen Salt und PBKDF2-HMAC-SHA256 (310.000 Iterationen) gespeichert. Sitzungen liegen serverseitig und laufen nach 30 Tagen ab. Die Anmeldung per Google ist optional: In der Google Cloud Console einen **OAuth-Client vom Typ Webanwendung** erstellen und `https://dms.example.org/auth/google/callback` als autorisierte Weiterleitungs-URI eintragen. Danach `SIMPLXDMS_GOOGLE_CLIENT_ID` und `SIMPLXDMS_GOOGLE_CLIENT_SECRET` in der Umgebung des Java-Prozesses setzen und neu starten. Das Secret nicht ins Repository schreiben. Ein Google-Konto mit derselben E-Mail wie ein vorhandenes Passwortkonto kann im angemeldeten Zustand über **Google verknüpfen** verbunden werden. Ohne Google-Konfiguration bleibt die Passwortanmeldung verfügbar.

Die Anwendung verschickt derzeit keine Bestätigungs-E-Mails und bietet keine automatische Passwortwiederherstellung. Konten mit reinem Passwort brauchen daher eine gesicherte Backup- und Admin-Prozedur für verlorene Passwörter. Sie bietet Verein anlegen, CSV-Import von Schwimmern und Zeiten, DSV7-Import, Optimierung, Ergebnisansicht und CSV-Export. Existierende Schwimmer mit gleichem Vor- und Nachnamen erhalten beim CSV-Import zusätzliche Zeiten. Die Desktop-Anwendung kann weiterhin mit `mvn clean package` gebaut werden.

### Bisherige Daten übernehmen

Die alte gemeinsame Datenbank wird nicht automatisch einem Konto zugeordnet. Erstelle zuerst das Zielkonto, stoppe dann den Web-Server und die Desktop-Anwendung und sichere beide Datenbankdateien. Für ein noch leeres Zielkonto:

```bash
java -cp target/SimplxDMS-1.0-SNAPSHOT.jar web.LegacyDataMigration \
  name@example.org /pfad/zur/alten/database /var/lib/simplxdms
```

Der zweite Pfad ist der alte H2-Dateiname **ohne** `.mv.db`; der dritte ist `SIMPLXDMS_DATA_DIR`. Das Werkzeug verweigert die Übernahme, wenn das Zielkonto bereits eigene Vereine, Schwimmer, Teams oder importierte Wettkämpfe enthält. Danach den Web-Server neu starten.

## 🎥 Videos auf YouTube

**Anleitungen zur Installation und zur Bedienung gibt es als Videos auf meinem YouTube-Kanal:**

👉 **[YouTube-Kanal ansehen](https://www.youtube.com/@SimplxDMS)**

Dort findest du:

- **Installationsvideos** für Windows, Linux und macOS, Schritt für Schritt vom Download bis zum ersten Start (in Bearbeitung)
- **Anwendungsvideos**, die zeigen, wie du  Vereine und Schwimmer/innen verwaltest, FINA-Referenzzeiten pflegst und Mannschaften exportierst

Wenn du das Programm zum ersten Mal benutzt, schau dir am besten zuerst das Installationsvideo für dein Betriebssystem an. (werden noch erstellt)

## Download

Die Installer liegen unter **[Releases](../../releases)**. Lade dort die Datei für dein Betriebssystem aus der neuesten Version herunter:

| Betriebssystem | Datei |
|---|---|
| Windows | `.msi` |
| Linux (Debian, Ubuntu) | `.deb` |
| macOS | `.dmg` |

## Installation in Kurzform

**Windows:** `.msi` doppelklicken und dem Assistenten folgen. Wenn Windows vor einem unbekannten Herausgeber warnt, wähle *Weitere Informationen* und dann *Trotzdem ausführen*. Der Installer ist nicht signiert, das ist normal für Projekte ohne Zertifikat.

**Linux:** Im Ordner mit der Datei im Terminal ausführen:

```bash
sudo apt install ./SimplxDMS_*.deb
```

Danach startest du das Programm über das Anwendungsmenü oder mit `/opt/simplxdms/bin/SimplxDMS`.

**macOS:** `.dmg` öffnen und das Programm in den Ordner *Programme* ziehen. (Funktionsweise noch nicht bestätigt, weil ich mir keinen Mac leisten kann...)

Das Programm bringt seine eigene Java-Laufzeit mit. Du musst nichts weiter installieren.

## Funktionen

- Wettkampfdateien (DSV7) einlesen und Wettkämpfe verwalten
- Vereine und Schwimmer/innen anlegen, bearbeiten und per CSV importieren oder exportieren
- FINA-Referenzzeiten bearbeiten
- Mannschaften anzeigen, Punkte berechnen und als CSV exportieren

## Wo werden meine Daten gespeichert?

Die Datenbank liegt im Benutzerverzeichnis und bleibt bei Updates erhalten:

| Betriebssystem | Ordner |
|---|---|
| Windows | `%APPDATA%\SimplxDMS` |
| macOS | `~/Library/Application Support/SimplxDMS` |
| Linux | `~/.simplxdms` |

## Selbst bauen

Voraussetzungen: JDK 21 und Maven.

```bash
mvn clean package
```

Die fertige JAR liegt danach in `target/`. Die Installer werden automatisch über GitHub Actions erzeugt, sobald ein neues Release angelegt wird.

## Fehler melden und Fragen

Für Fehler oder Wünsche lege bitte ein [Issue](../../issues) an oder schreib einen Kommentar unter das passende Video auf YouTube.

## Lizenz

Siehe Datei [LICENSE](LICENSE).
