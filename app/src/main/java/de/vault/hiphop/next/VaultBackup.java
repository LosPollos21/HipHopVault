package de.vault.hiphop.next;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class VaultBackup {
    private VaultBackup() {}

    static int exportTo(VaultStore store, File cache, ContentResolver resolver, Uri document)
            throws IOException {
        File staged = File.createTempFile("vault-export-", ".json", cache);
        try {
            int albums;
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(staged), StandardCharsets.UTF_8))) {
                albums = store.writeBackup(writer);
            }
            // The complete JSON is ready before the chosen destination is opened.
            long expectedSize = staged.length();
            MessageDigest expected = sha256();
            byte[] buffer = new byte[32 * 1024];
            try (InputStream input = new DigestInputStream(new FileInputStream(staged), expected);
                    OutputStream output = resolver.openOutputStream(document)) {
                if (output == null) throw new IOException("Backup destination unavailable");
                int n;
                while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
            }
            // Some document providers create a 0-byte file even when writing fails.
            // Verify the actual saved content after closing the output.
            MessageDigest actual = sha256();
            long size = 0;
            try (InputStream input = resolver.openInputStream(document)) {
                if (input == null) throw new IOException("Backup verification unavailable");
                int n;
                while ((n = input.read(buffer)) != -1) {
                    size += n;
                    if (size > expectedSize) throw new IOException("Backup size mismatch");
                    actual.update(buffer, 0, n);
                }
            }
            if (size != expectedSize || !MessageDigest.isEqual(expected.digest(), actual.digest()))
                throw new IOException("Backup verification failed");
            return albums;
        } finally {
            staged.delete();
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
