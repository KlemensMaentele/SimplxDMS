# SimplxDMS Web auf einem Ubuntu-Heimserver

Dieser Ablauf hält die Java-Anwendung auf `127.0.0.1:8080`. Nur nginx nimmt Verbindungen aus dem Heimnetz an. Die öffentliche Browser-Adresse muss exakt mit `SIMPLXDMS_PUBLIC_URL` übereinstimmen, sonst werden Anmeldungen als fremde Herkunft abgelehnt.

## 1. Paket installieren und lokal prüfen

Das Paket auf dem Entwicklungsrechner bauen (oder das Web-`.deb` aus einem Release nehmen):

```bash
mvn clean package -Dmain.class=web.WebServer
bash packaging/linux/build-deb.sh 1.0.1
scp dist/simplxdms-web_1.0.1_amd64.deb USER@HOMESERVER:~/
```

Auf dem Ubuntu-Server:

```bash
sudo apt update
sudo apt install ./simplxdms-web_1.0.1_amd64.deb
sudo systemctl status simplxdms-web
curl -fsS http://127.0.0.1:8080/api/auth/config
```

Das Paket installiert eine Java-21-Laufzeit als Abhängigkeit, sofern sie in den eingerichteten Paketquellen verfügbar ist. Auf ARM64 die Datei mit `_arm64.deb` verwenden. Der Dienst wird beim Installieren aktiviert und gestartet. Falls Port 8080 schon belegt ist, in `/etc/simplxdms-web.conf` `SIMPLXDMS_PORT` ändern und den Dienst neu starten.

Für einen ersten Browser-Test ohne nginx kann man auf dem eigenen Rechner einen SSH-Tunnel öffnen:

```bash
ssh -L 8080:127.0.0.1:8080 USER@HOMESERVER
```

Dann `http://127.0.0.1:8080/` im Browser dieses Rechners öffnen. Der lokale Tunnel-Port muss ebenfalls 8080 sein, damit die Herkunftsprüfung zur lokalen Standard-URL passt. Beim späteren HTTPS-Betrieb den Tunnel-Test nicht als öffentliche URL verwenden.

## 2. LAN-Name und HTTPS vorbereiten

Ein lokaler DNS-Eintrag wie `dms.home.arpa` sollte auf die LAN-IP des Ubuntu-Servers zeigen. `home.arpa` ist für Heimnetze reserviert. Für diesen Namen ein TLS-Zertifikat von einer eigenen, auf den Client-Geräten vertrauten CA bereitstellen. Alternativ einen eigenen Domainnamen mit einem passenden vertrauenswürdigen Zertifikat verwenden. Für `home.arpa` kein öffentliches Let's-Encrypt-Zertifikat erwarten.

Das Beispiel unten nimmt Zertifikat und Schlüssel unter `/etc/ssl/certs/dms.home.arpa.crt` und `/etc/ssl/private/dms.home.arpa.key` an. Der private Schlüssel muss nur für root lesbar sein. Die Einrichtung der lokalen CA und das Vertrauen auf jedem Gerät sind eigene Schritte.

In `/etc/simplxdms-web.conf` per `sudoedit` die Browser-Adresse setzen:

```ini
SIMPLXDMS_BIND_ADDRESS=127.0.0.1
SIMPLXDMS_PORT=8080
SIMPLXDMS_PUBLIC_URL=https://dms.home.arpa
SIMPLXDMS_DATA_DIR=/var/lib/simplxdms
SIMPLXDMS_LOG_FORMAT=text
SIMPLXDMS_LOG_LEVEL=INFO
```

Die Datei wird direkt von systemd gelesen. Keine `export`-Zeilen oder Shell-Befehle einfügen. Google-Anmeldung erst nach funktionierendem HTTPS konfigurieren.

## 3. nginx als Reverse Proxy einrichten

```bash
sudo apt install nginx
sudoedit /etc/nginx/sites-available/simplxdms-web
```

In die nginx-Datei eintragen (Name und Zertifikatspfade anpassen):

```nginx
server {
    listen 443 ssl;
    server_name dms.home.arpa;
    ssl_certificate /etc/ssl/certs/dms.home.arpa.crt;
    ssl_certificate_key /etc/ssl/private/dms.home.arpa.key;

    client_max_body_size 11m;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;
        proxy_read_timeout 600s;
    }
}
```

Danach:

```bash
sudo ln -s /etc/nginx/sites-available/simplxdms-web /etc/nginx/sites-enabled/simplxdms-web
sudo nginx -t
sudo systemctl reload nginx
sudo systemctl restart simplxdms-web
sudo systemctl status simplxdms-web
```

Im Browser `https://dms.home.arpa/` öffnen und ein Testkonto anlegen. Bei einem Fehler `sudo journalctl -u simplxdms-web -n 100 -o cat` prüfen. Im Serverlog ist hinter nginx die direkte Gegenstelle `127.0.0.1`; die tatsächlichen LAN-Clients stehen im nginx-Zugriffslog.

Falls UFW aktiv ist, Port 443 nur für das eigene LAN-Subnetz freigeben, zum Beispiel:

```bash
sudo ufw allow from 192.168.1.0/24 to any port 443 proto tcp
sudo ufw status
```

Das Subnetz an das eigene Heimnetz anpassen. Vor einem erstmaligen `ufw enable` den SSH-Zugriff und andere benötigte Dienste freigeben. Am Router keine Portweiterleitung für 8080 oder 443 einrichten, wenn die App nur im Heimnetz erreichbar sein soll.

## 4. Betrieb, Backup und Update

```bash
sudo systemctl start simplxdms-web
sudo systemctl stop simplxdms-web
sudo systemctl restart simplxdms-web
sudo systemctl status simplxdms-web
sudo journalctl -u simplxdms-web -f -o cat
```

Für einen konsistenten Dateibackup den Dienst kurz stoppen und das Datenverzeichnis sichern:

```bash
sudo systemctl stop simplxdms-web
sudo tar -C /var/lib -czf /var/backups/simplxdms-$(date +%F).tar.gz simplxdms
sudo cp -p /etc/simplxdms-web.conf /var/backups/simplxdms-web.conf.backup
sudo systemctl start simplxdms-web
```

Die Backups enthalten Konten, Passworthashes und gegebenenfalls das Google-Secret; nur geschützt speichern. Vor einem Update ein Backup anlegen, dann das neue `.deb` mit `sudo apt install ./simplxdms-web_VERSION_ARCH.deb` installieren. Die Konfigurationsdatei bleibt bei Upgrades erhalten; anschließend Status, Journal und Anmeldung prüfen. Eine Deinstallation löscht `/var/lib/simplxdms` nicht.

Quellen: [Ubuntu: lokale Pakete installieren](https://ubuntu.com/server/docs/tutorial/managing-software/), [Ubuntu: nginx konfigurieren](https://ubuntu.com/server/docs/how-to/web-services/configure-nginx/), [Ubuntu: Zertifikate](https://ubuntu.com/server/docs/how-to/security/obtain-tls-certificates/), [Ubuntu: UFW](https://ubuntu.com/server/docs/firewalls/), [RFC 8375: home.arpa](https://www.rfc-editor.org/info/rfc8375/).
