# Hip-Hop Vault 2.0

Native Android-App zur privaten Verwaltung einer Hip-Hop-Sammlung (CD, Vinyl, Tape). Nur der Branch `vault-2.0` enthält diese Version. Die ZIP-Dateien der früheren Versionen sind unveränderte Archive.

## Neuerung in 2.1.5

- Die Startseite zeigt zuerst die Sammlung. Katalogsuche, Barcode und Aufträge stehen nicht mehr in der Startansicht.
- Unter **Kategorien ▾ → Neues Album** findest du **Manuell anlegen**, **Album finden**, **Barcode**, **Aufträge** und **Sammlung ergänzen**. „Neues Album“ ändert den aktiven Sammlungsfilter nicht.
- Beim manuellen Anlegen ist die Online-Ergänzung standardmäßig aus. Vorhandene Alben und Cover werden durch das Update nicht geändert.

## Neuerung in 2.1.4

- Ein langsamer Katalogaufruf hält die beiden übrigen Plätze im Suchlauf nicht mehr an. Kataloglimits bleiben unverändert.
- Fehlt nur das Cover, kann Vault eine bereits in der App geprüfte MusicBrainz-Zuordnung für Cover Art Archive wiederverwenden. Bei geänderten oder importierten Zuordnungen prüft Vault neu.
- Unter **Aufträge** und **Letzte Ergebnisse** erscheinen bereits gespeicherte Ergänzungen auch dann, wenn noch ein weiterer Versuch offen ist.

## Neuerung in 2.1.3

- Unter **Aufträge** kannst du einen einzelnen Auftrag oder **alle offenen Suchen abbrechen**. Abgebrochene Aufträge bleiben als Ergebnisse sichtbar und werden nur auf Wunsch neu gestartet. Bereits gespeicherte Alben und Angaben bleiben erhalten.
- Laufende Online-Suchen nach Titel oder Barcode lassen sich direkt im Suchfenster abbrechen. **Zurück in den Hintergrund** beendet dagegen nur den sichtbaren langen Lauf, ohne Aufträge abzubrechen.

## Neuerung in 2.1.2

- **Aufträge → Langen Suchlauf starten** arbeitet gespeicherte Aufträge am Stück ab und zeigt den Fortschritt in einer sichtbaren Android-Benachrichtigung. Der Bildschirm darf aus sein. Du kannst den längeren Lauf beenden, ohne offene Aufträge zu löschen. Die App startet ihn nie automatisch.
- Der längere Lauf endet, wenn gerade keine ausführbaren Aufträge übrig sind, spätestens nach rund 45 Minuten. Spätere Versuche bleiben gespeichert. Androids Energiesparregeln, Netzqualität und Kataloglimits gelten weiter.

## Neuerung in 2.1.1

- Ein gemeinsamer gespeicherter Hintergrundlauf arbeitet neue Aufträge ab, während Wiederholungen warten. Offene Aufträge aus 2.1 bleiben erhalten; ein bereits gespeichertes Album muss nicht erneut importiert werden.
- Die Ergänzung fragt nur noch fehlende Angaben ab, überspringt unnötige Detailaufrufe und nennt vorübergehend nicht erreichbare Quellen. Kataloglimits und vorhandene Angaben bleiben unverändert.

## Neu in 2.1

- Die Sammlungssuche priorisiert genaue Treffer, versteht Varianten wie 2 Pac / 2Pac / Tupac und versucht eine kleine Tippfehlerkorrektur, wenn es keine genauen Treffer gibt. Auch Titelliste, Pressung, Format und Barcode sind durchsuchbar.
- Zwischen Liste und Cover-Raster wechseln; nach Künstler, Album oder Jahr sortieren und z. B. die Wunschliste oder Einträge ohne Cover filtern. Wunschlisten-Ausgaben können in die Sammlung verschoben werden.
- Unter **Album finden** passende Ausgaben in den Katalogen ansehen und ausdrücklich bestätigen, oder eine Suche im Hintergrund starten. Unter **Barcode** EAN/UPC eingeben oder scannen. Ein eindeutiger Katalogtreffer wird direkt gespeichert, bei mehreren Ausgaben wählst du die passende aus. Ein Hintergrundauftrag lädt Titel, Label, Jahr, Format und das Cover der bestätigten Ausgabe, sofern verfügbar. Vorhandene Alben werden beim Scan nicht überschrieben; ohne bestätigten Treffer bleibt der Barcode für manuelles Anlegen verfügbar.
- Die Auftragsliste unterscheidet ergänzte Alben, unveränderte Ergebnisse und fehlgeschlagene Suchen. Unter **Letzte Ergebnisse** steht, welche Angaben ergänzt wurden. Alte Ergebnisse ohne solche Angaben werden nicht nachträglich umgedeutet.

## Installation und Sammlung

- Android 8.0 oder neuer. Paket: `de.vault.hiphop.vault20`. Die reguläre Alt-App (`de.vault.hiphop`) und die frühere Vorschau (`de.vault.hiphop.next`) können parallel installiert bleiben. Vault 2.0 liest keine ihrer Datenbanken oder Dateien. Keine der älteren Apps muss deinstalliert werden.
- In der bisherigen App freiwillig exportierte JSON-Backups lassen sich über **Menü → JSON importieren** in die neue App **kopieren**. Vault 2.0 unterstützt das alte Album-Array und die Hülle mit `albums`. Import fügt Einträge hinzu, überspringt Dubletten und überschreibt keine vorhandenen Einträge. Keine Zugangsdaten sind im Export enthalten.
- **Neues Album → Album finden** startet die Suche nach Künstler und Albumtitel, **Manuell anlegen** erfasst eine bestimmte eigene Ausgabe und ergänzt fehlende Felder auf Wunsch im Hintergrund. Unterschiedliche Formate, Pressungen und die Wunschliste bleiben separat. Metadaten ergänzen leere Felder; eigene Fotos werden nicht ersetzt.
- **Neues Album → Aufträge** zeigt Suchfortschritt und Fehler. Android WorkManager führt netzgebundene Arbeiten auch ohne sichtbare App aus. Datenbank und WorkManager behalten Aufträge bei einem Prozessabbruch oder Neustart. Netzprobleme werden mit exponentieller Wartezeit bis zu sechs Mal versucht; anschließend kann der Auftrag manuell erneut gestartet werden. Android kann Arbeit bei Doze, fehlendem Netz oder restriktiven Akku-Einstellungen verschieben. Nach einem expliziten Force Stop muss die App einmal wieder geöffnet werden.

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
