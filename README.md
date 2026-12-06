# Hip-Hop Vault 2.0

Native Android-App zur privaten Verwaltung einer Hip-Hop-Sammlung (CD, Vinyl, Tape). Nur der Branch `vault-2.0` enthält diese Version. Die ZIP-Dateien der früheren Versionen sind unveränderte Archive.

## Installation und Sammlung

- Android 8.0 oder neuer. Paket: `de.vault.hiphop.vault20`. Die reguläre Alt-App (`de.vault.hiphop`) und die frühere Vorschau (`de.vault.hiphop.next`) können parallel installiert bleiben. Vault 2.0 liest keine ihrer Datenbanken oder Dateien. Keine der älteren Apps muss deinstalliert werden.
- In der bisherigen App freiwillig exportierte JSON-Backups lassen sich über **Menü → JSON importieren** in die neue App **kopieren**. Vault 2.0 unterstützt das alte Album-Array und die Hülle mit `albums`. Import fügt Einträge hinzu, überspringt Dubletten und überschreibt keine vorhandenen Einträge. Keine Zugangsdaten sind im Export enthalten.
- **Album finden** startet die Suche nach Künstler und Albumtitel, **Manuell** erfasst eine bestimmte eigene Ausgabe und ergänzt fehlende Felder auf Wunsch im Hintergrund. Unterschiedliche Formate, Pressungen und die Wunschliste bleiben separat. Metadaten ergänzen leere Felder; eigene Fotos werden nicht ersetzt.
- **Aufträge** zeigt Suchfortschritt und Fehler. Android WorkManager führt netzgebundene Arbeiten auch ohne sichtbare App aus. Datenbank und WorkManager behalten Aufträge bei einem Prozessabbruch oder Neustart. Netzprobleme werden mit exponentieller Wartezeit bis zu sechs Mal versucht; anschließend kann der Auftrag manuell erneut gestartet werden. Android kann Arbeit bei Doze, fehlendem Netz oder restriktiven Akku-Einstellungen verschieben. Nach einem expliziten Force Stop muss die App einmal wieder geöffnet werden.

## Datenquellen

- MusicBrainz, Cover Art Archive (250/500/1200, je nach Veröffentlichung) und iTunes (Katalogdaten, keine Apple-Werbegrafiken). Discogs ergänzt Katalogfelder nach Eingabe eines persönlichen Tokens in der App. Der Token liegt mit einem Android-Keystore-Schlüssel verschlüsselt auf dem Gerät. Suchanfragen übermitteln Künstler und Albumtitel an die benötigten Kataloge, nicht die ganze Sammlung oder private Notizen. Cover, die man selbst zu einem Album hinzufügt, können im privaten Backup enthalten sein.
- This application uses Discogs’ API but is not affiliated with, sponsored or endorsed by Discogs. ‘Discogs’ is a trademark of Zink Media, LLC. [Discogs API Terms of Use](https://support.discogs.com/hc/en-us/articles/360009334593-API-Terms-of-Use). Keine Discogs-Bilder oder Marktplatzdaten werden importiert.
- [iTunes Search API](https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/index.html). Ein Datenkatalog kann fehlen, offline sein oder je nach Land andere Daten liefern. Angaben zu einer konkreten Pressung sollten geprüft werden.

## Bauen und prüfen

JDK 17, Gradle 8.9, Android SDK Platform 35 und Build Tools 35.0.0:

```sh
gradle --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
gradle --no-daemon :app:connectedDebugAndroidTest  # verbundenes Testgerät/Emulator
```

Der [GitHub-Actions-Workflow](.github/workflows/build.yml) beschränkt sich auf `vault-2.0`, baut und prüft auf Android 35. Debug-APKs sind ausschließlich Test-Artefakte, keine dauerhaften Versionen.

## Dauerhafte Release-Signatur

Für sämtliche Release-Updates bleibt **derselbe** private Schlüssel beim Eigentümer. Verschlüsselte Sicherheitskopie und Passwort getrennt aufbewahren. Einen vorhandenen Release-Schlüssel nutzen, falls bereits eine regulär signierte Vault-2.0-APK verteilt wurde. Ansonsten einen neuen, nur für Vault 2.0 bestimmen (Beispiel mit interaktiver Passworteingabe):

```sh
umask 077
keytool -genkeypair -storetype PKCS12 -keystore /sicherer/privater/pfad/vault20.p12 \
  -alias vault20 -keyalg RSA -keysize 3072 -validity 12000 -dname 'CN=Hip-Hop Vault 2.0'
```

In **Settings → Environments** die Umgebung `vault-2.0-signing` auf den Branch `vault-2.0` beschränken. Dort als verschlüsselte Environment Secrets hinterlegen: `VAULT_KEYSTORE_BASE64` (Base64 der Keystore-Datei), `VAULT_KEYSTORE_PASSWORD`, `VAULT_KEY_ALIAS`, `VAULT_KEY_PASSWORD`. PKCS12 nutzt dasselbe Schlüssel- und Store-Passwort. Für einen bestehenden JKS-Schlüssel zusätzlich `VAULT_KEYSTORE_TYPE=JKS`. Lokal wird statt der Base64-Zeichenfolge `VAULT_KEYSTORE_PATH` gesetzt. Schlüssel, Base64 und Passwörter niemals in das Repo, in Protokolle oder Chats übernehmen. Base64 ist keine Verschlüsselung.

Ohne Schlüssel gibt es keinen Release-Build. Nach erfolgreichen Tests und sicherer Einrichtung baut GitHub die Release-APK, prüft Paket und Zertifikat und stellt die geprüfte APK samt SHA-256-Prüfsumme als Actions-Artefakt bereit. Keine Veröffentlichung im Play Store.
