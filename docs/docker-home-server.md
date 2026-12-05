# SimplxDMS auf einem Ubuntu-Heimserver mit Docker Compose

Diese Konfiguration setzt einen **separat laufenden Caddy-Dienst auf demselben Ubuntu-Host** voraus. Compose startet nur die Java-Anwendung. Caddy nimmt HTTPS-Anfragen entgegen und verbindet sich über `127.0.0.1` mit dem von Docker veröffentlichten HTTP-Port. Auf dem Server werden nur `compose.yaml` und eine lokale, nicht versionierte `.env` benötigt; `compose.yaml` verwendet ein vorgebautes Image aus der GitHub Container Registry.

Die technische Beschreibung der Entwicklungs- und Veröffentlichungs-Pipeline steht in der [CI/CD-Entwicklerdokumentation](ci-cd-pipeline.md).

```text
Browser -- HTTPS --> bestehender Caddy-Dienst -- HTTP an 127.0.0.1:8080 --> Docker-Port --> Java-App:8080
                                                                    |
                                                           simplxdms_app_data
```

## Was die Dateien tun

- `Dockerfile` baut bei einer Veröffentlichung die Java-Anwendung in einem Maven/JDK-21-Build-Container und kopiert nur die fertige Web-JAR in ein kleineres JRE-21-Laufzeitimage. Im laufenden Container arbeitet ein eigener Benutzer mit UID 10001.
- Die CI-Automatisierung baut das Image bei Pull Requests und Commits. Nach einem erfolgreichen Commit auf `master` veröffentlicht sie `latest` sowie ein unveränderliches Commit-Tag; Versionstags wie `v1.2.3` werden als unveränderliche Versions-Tags veröffentlicht.
- `compose.yaml` lädt dieses Image automatisch, startet den Container nach einem Neustart, bindet den in `.env` konfigurierten Host-Port ausschließlich an `127.0.0.1`, setzt die Laufzeitvariablen und bindet das benannte Datenvolume nach `/data` ein. Das Dateisystem des Containers ist sonst schreibgeschützt; `/tmp` ist ein flüchtiges tmpfs.
- `simplxdms_app_data` enthält `accounts.mv.db` und `users/` und überlebt Container-Neuerstellung und `docker compose down`. Der separate Caddy-Dienst, seine Zertifikate und seine Konfiguration gehören nicht zu diesem Compose-Projekt.

## Image veröffentlichen

Die Workflow-Datei `.github/workflows/ci.yml` testet jeden Pull Request und jeden Commit auf `master`, baut danach das Image und veröffentlicht es nur für vertrauenswürdige Pushes. Ein Commit auf `master` erhält `latest` und ein unveränderliches `sha-...`-Tag. Ein Git-Tag wie `v1.2.3` erhält `1.2.3` und `1.2` als Versions-Tags. Pull Requests bauen das Image nur zur Prüfung und veröffentlichen nichts.

Das Image muss in den GitHub-Package-Einstellungen einmalig auf **public** gestellt werden, damit der Heimserver es ohne `docker login` laden kann. Bei einem privaten Image ist vor dem ersten Start stattdessen eine Anmeldung an GHCR nötig. Die Pipeline aktiviert außerdem den GitHub Actions Build-Cache, erzeugt ein SBOM und hängt Build-Provenance an das Image.

## Erstinstallation

Auf dem Ubuntu-Server Docker Engine und das Compose-Plugin installieren. Danach `compose.yaml` und `.env.example` auf den Server kopieren, `.env.example` in `.env` umbenennen, die Werte in `.env` anpassen und im Verzeichnis dieser Dateien ausführen:

```bash
cp .env.example .env
chmod 600 .env
docker compose up -d
docker compose ps
curl -fsS http://127.0.0.1:8080/api/auth/config  # replace 8080 with SIMPLXDMS_LOCAL_PORT
```

`SIMPLXDMS_PUBLIC_URL` muss exakt der im Browser verwendeten HTTPS-Origin entsprechen, zum Beispiel `https://dms.example.com` oder `https://dms.example.com:8443`. Kein Pfad und kein abschließender Schrägstrich. Der Java-Server verwendet diese URL für den Herkunftscheck und sichere Cookies. `SIMPLXDMS_LOCAL_PORT` ist der Host-Port für Caddy; der Container verwendet intern immer Port 8080. Google OAuth bleibt optional; Client-ID und Secret gehören in `.env`.

`docker compose up -d` liest zuerst `compose.yaml` und lädt automatisch `.env` aus demselben Verzeichnis. Compose ersetzt die `${...}`-Platzhalter durch diese Werte. Weil dort `image` statt `build` steht, wird der Quellcode nicht benötigt. Docker lädt das veröffentlichte Image aus GHCR, erstellt bei Bedarf das benannte Volume und startet daraus den Container. `pull_policy: always` prüft bei jedem Start, ob eine neuere Version des `latest`-Images veröffentlicht wurde.

## Bestehenden Caddy-Dienst einrichten

Diesen Site-Block in die **bereits vorhandene** Caddy-Konfiguration auf demselben Host übernehmen. Domain muss zu `SIMPLXDMS_PUBLIC_URL` in `.env` passen; der Upstream-Port muss zu `SIMPLXDMS_LOCAL_PORT` in `.env` passen:

```caddyfile
dms.example.com {
    request_body {
        max_size 11MB
    }
    # Replace 8080 with the SIMPLXDMS_LOCAL_PORT value from .env if changed.
    reverse_proxy 127.0.0.1:8080 {
        transport http {
            response_header_timeout 600s
        }
    }
}
```

Die Site muss unter `/` erreichbar sein, damit Caddy auch `/api/` und `/auth/google/` an die App weiterleitet. Caddy verwaltet HTTPS und Zertifikate in seiner eigenen Installation. Nach Änderung die bestehende Caddy-Konfiguration prüfen und den Dienst auf dem Host neu laden. Dann `SIMPLXDMS_PUBLIC_URL` im Browser öffnen und Kontoerstellung sowie Anmeldung testen. Bei „Anfrage von anderer Herkunft abgelehnt“ Browser-Adresse und `SIMPLXDMS_PUBLIC_URL` in `.env` Zeichen für Zeichen vergleichen und `docker compose up -d` erneut ausführen.

Wenn der **separate Caddy-Dienst selbst in einem anderen Container** läuft, zeigt dessen `127.0.0.1` auf den Caddy-Container und nicht auf den Ubuntu-Host. In diesem Fall müssen beide Container ein gemeinsames Docker-Netz verwenden und Caddy den App-Container über dessen Netzwerkadresse erreichen; die hier gezeigte Loopback-Konfiguration gilt für Caddy direkt auf dem Host. Dasselbe gilt, wenn Caddy auf einem anderen Rechner läuft: dessen `127.0.0.1` ist nicht dieser Docker-Host.

Docker veröffentlicht den Port nur auf der IPv4-Loopback-Adresse. Bei Docker Engine vor Version 28 konnten Rechner im gleichen LAN solche Ports unter Umständen dennoch erreichen; für diese Konfiguration eine aktuelle Docker-Version verwenden. Eine Portweiterleitung für den App-Port am Router ist nicht nötig.

## Port bereits belegt

Wenn `docker compose up -d` mit `Bind for ...:8080 failed: port is already allocated` abbricht, verwendet ein anderer Prozess oder Container den konfigurierten Host-Port. Der Container-Port bleibt immer `8080`; nur der Host-Port muss geändert werden.

Den Besitzer des Ports prüfen:

```bash
sudo ss -ltnp | grep ':8080 '
docker ps --format 'table {{.Names}}\t{{.Ports}}'
```

Dann in `.env` einen freien Host-Port eintragen, zum Beispiel:

```dotenv
SIMPLXDMS_LOCAL_PORT=8081
```

Den gleichen Port im Caddy-Upstream verwenden:

```caddyfile
reverse_proxy 127.0.0.1:8081
```

Danach neu starten:

```bash
docker compose up -d
```

Wenn der Fehler weiterhin `0.0.0.0:8080` nennt, läuft auf dem Server wahrscheinlich eine ältere `compose.yaml`. Prüfe, dass die Port-Zeile genau so beginnt: `127.0.0.1:${SIMPLXDMS_LOCAL_PORT}`. `docker compose config` zeigt die tatsächlich aufgelöste Portzuordnung.

## Betrieb und Daten

```bash
docker compose ps
docker compose logs -f app
docker compose stop
docker compose start
```

Nach einer Änderung an `.env` `docker compose up -d` ausführen. Nach einer neuen Veröffentlichung lädt Docker beim nächsten Start das aktualisierte Image; das benannte Datenvolume bleibt erhalten. `docker compose down` entfernt den Container, aber nicht die Daten. **`docker compose down -v` entfernt auch `simplxdms_app_data` und löscht damit die Konten und Wettkämpfe.**

Die App schreibt lesbare Textlogs auf stderr. `SIMPLXDMS_LOG_FORMAT=json` aktiviert JSON-Zeilen, `SIMPLXDMS_LOG_LEVEL=WARNING` reduziert die Anzahl der Zugriffslogs. Docker speichert und rotiert die Logs mit dem Treiber `local`: maximal fünf Dateien à 10 MB. Caddys Logs werden weiterhin von dessen eigenem Dienst verwaltet.

## Backup und Wiederherstellung

Für ein konsistentes Dateibackup die H2-Datenbanken kurz schließen, indem die App gestoppt wird:

```bash
docker compose stop
docker run --rm -v simplxdms_app_data:/source:ro -v "$PWD":/backup alpine \
  tar -C /source -czf /backup/simplxdms-data.tar.gz .
cp .env simplxdms.env.backup
cp compose.yaml simplxdms-compose.yaml.backup
docker compose start
```

Das Archiv enthält Konten, Passworthashes und alle Nutzerdaten. `.env` kann ein Google-Secret enthalten. Beide Dateien nur geschützt speichern. Caddys Zertifikate separat nach dem Backup-Verfahren des bestehenden Caddy-Dienstes sichern.

Zur Wiederherstellung auf einem neuen Host zuerst `compose.yaml` und `.env` bereitstellen, einmal `docker compose up -d` ausführen, dann stoppen und das **leere** Datenvolume befüllen:

```bash
docker compose stop
docker run --rm -v simplxdms_app_data:/dest -v "$PWD":/backup alpine \
  sh -c 'tar -C /dest -xzf /backup/simplxdms-data.tar.gz && chown -R 10001:10001 /dest'
docker compose start
```

Bei einer Wiederherstellung auf einer bereits genutzten Installation vorher ein Backup erstellen und alte Dateien aus dem Zielvolume entfernen. Verschiedene Datenbestände sollten nicht zusammengemischt werden.

## Vorhandene Web-Daten migrieren

Für ein vorhandenes Web-Datenverzeichnis mit `accounts.mv.db` und `users/` den alten Dienst stoppen, das Compose-Projekt einmal starten und danach `docker compose stop` ausführen. Beispiel mit dem alten Verzeichnis `/var/lib/simplxdms`:

```bash
docker run --rm -v simplxdms_app_data:/dest -v /var/lib/simplxdms:/source:ro alpine \
  sh -c 'cp -a /source/. /dest/ && chown -R 10001:10001 /dest'
docker compose start
```

Vorher eine Sicherung des alten Verzeichnisses erstellen. Das Zielvolume sollte noch keine produktiven Konten enthalten. Die Datenbankdateien und `users/` müssen im Wurzelverzeichnis des Volumes liegen. Die Desktop-Datenbank benötigt die separate Migration mit `web.LegacyDataMigration`.
