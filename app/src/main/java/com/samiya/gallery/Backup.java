package com.samiya.gallery;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Backup {
    private static final String ARCHIVE = "backup.zip";
    private static final String PREVIOUS = "samiya-backup.previous.zip";
    private static final String PENDING = "samiya-backup.pending.zip";
    private static final String MARKER = "samiya-format.txt";
    private static final byte[] MARKER_BYTES = "Samiya backup 1\n".getBytes(StandardCharsets.UTF_8);

    static boolean isBackupFolder(Uri tree) {
        return "com.android.externalstorage.documents".equals(tree.getAuthority())
                && "primary:Backup".equals(DocumentsContract.getTreeDocumentId(tree));
    }

    static synchronized void configure(Context context, Uri tree, String password) throws Exception {
        char[] chars = password.toCharArray();
        try {
            update(context, tree, chars);
            Secrets.saveBackup(context, tree.toString(), password);
            BackupJob.schedule(context);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    static synchronized void run(Context context) throws Exception {
        String tree = Secrets.prefs(context).getString("tree", null);
        if (tree == null) throw new IOException("Set up your backup folder first.");
        char[] password = Secrets.backupPassword(context);
        try {
            update(context, Uri.parse(tree), password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static void update(Context context, Uri tree, char[] password) throws Exception {
        if (!isBackupFolder(tree)) throw new IOException("Choose Internal storage / Backup.");
        var resolver = context.getContentResolver();
        String id = DocumentsContract.getTreeDocumentId(tree);
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        Uri archive = find(context, tree, ARCHIVE);
        Uri previous = find(context, tree, PREVIOUS);
        // A stopped job can leave the previous archive here between the two renames.
        if (archive == null && previous != null) {
            archive = rename(context, previous, ARCHIVE);
            previous = null;
        }

        File staging = new File(context.getNoBackupFilesDir(), "pending-backup.zip");
        Files.deleteIfExists(staging.toPath());
        try {
            if (archive != null) {
                try (InputStream input = resolver.openInputStream(archive)) {
                    if (input == null) throw new IOException("Cannot open the existing backup.");
                    Files.copy(input, staging.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            boolean changed = append(Vault.list(context), staging, password, archive == null);
            Uri stale = find(context, tree, PENDING);
            if (stale != null) delete(context, stale);
            if (!changed) {
                if (previous != null) delete(context, previous);
                return;
            }
            Uri pending = DocumentsContract.createDocument(resolver, folder, "application/zip", PENDING);
            if (pending == null) throw new IOException("Cannot write to the Backup folder.");
            ParcelFileDescriptor descriptor = resolver.openFileDescriptor(pending, "wt");
            if (descriptor == null) throw new IOException("Cannot write the backup.");
            MessageDigest expected = MessageDigest.getInstance("SHA-256");
            try (var output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                Files.copy(staging.toPath(), new DigestOutputStream(output, expected));
                output.getFD().sync();
            }
            MessageDigest actual = MessageDigest.getInstance("SHA-256");
            InputStream written = resolver.openInputStream(pending);
            if (written == null) throw new IOException("Cannot verify the written backup.");
            try (DigestInputStream input = new DigestInputStream(written, actual)) {
                drain(input);
            }
            if (!MessageDigest.isEqual(expected.digest(), actual.digest())) {
                throw new IOException("Backup verification failed.");
            }

            if (Thread.currentThread().isInterrupted()) throw new IOException("Backup was interrupted.");
            if (previous != null) delete(context, previous);
            Uri rollback = archive == null ? null : rename(context, archive, PREVIOUS);
            try {
                rename(context, pending, ARCHIVE);
            } catch (IOException | RuntimeException failure) {
                if (rollback != null) {
                    try {
                        rename(context, rollback, ARCHIVE);
                    } catch (IOException | RuntimeException recoveryError) {
                        failure.addSuppressed(recoveryError);
                    }
                }
                throw failure;
            }
            if (rollback != null) delete(context, rollback);
        } finally {
            Files.deleteIfExists(staging.toPath());
        }
    }

    static boolean append(List<Vault.Media> mediaItems, File file, char[] password, boolean newArchive) throws IOException {
        Set<String> entries = new HashSet<>();
        boolean changed = newArchive;
        try (ZipFile zip = new ZipFile(file, password)) {
            if (newArchive) {
                zip.addStream(new ByteArrayInputStream(MARKER_BYTES), parameters(MARKER));
            } else {
                FileHeader marker = zip.getFileHeader(MARKER);
                if (marker == null || !marker.isEncrypted()) {
                    throw new IOException("The existing backup.zip is not a Samiya archive.");
                }
                try (InputStream input = zip.getInputStream(marker)) {
                    for (byte expected : MARKER_BYTES) {
                        if (input.read() != (expected & 0xff)) {
                            throw new IOException("The existing archive could not be verified.");
                        }
                    }
                    if (input.read() != -1) throw new IOException("The existing archive could not be verified.");
                }
                for (FileHeader header : zip.getFileHeaders()) {
                    String name = header.getFileName();
                    if (!header.isEncrypted()) throw new IOException("The archive contains unencrypted entries.");
                    if (name.matches("media/[a-f0-9]{64}/[^/]+")) entries.add(name.split("/", 3)[1]);
                }
            }
            for (Vault.Media media : mediaItems) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Backup was interrupted.");
                if (!entries.add(media.hash())) continue;
                zip.addFile(media.file(), parameters("media/" + media.hash() + "/" + media.file().getName()));
                changed = true;
            }
        }
        return changed;
    }

    private static void drain(InputStream input) throws IOException {
        byte[] buffer = new byte[128 * 1024];
        while (input.read(buffer) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Backup was interrupted.");
        }
    }

    private static ZipParameters parameters(String name) {
        ZipParameters parameters = new ZipParameters();
        parameters.setFileNameInZip(name);
        parameters.setCompressionMethod(CompressionMethod.STORE);
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.AES);
        parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        parameters.setOverrideExistingFilesInZip(false);
        return parameters;
    }

    private static Uri find(Context context, Uri tree, String name) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor cursor = context.getContentResolver().query(children,
                new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) throw new IOException("Cannot read the Backup folder.");
            while (cursor.moveToNext()) {
                if (name.equals(cursor.getString(1))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0));
                }
            }
        }
        return null;
    }

    private static Uri rename(Context context, Uri file, String name) throws IOException {
        Uri renamed = DocumentsContract.renameDocument(context.getContentResolver(), file, name);
        if (renamed == null) throw new IOException("Could not rename backup file to " + name);
        return renamed;
    }

    private static void delete(Context context, Uri file) throws IOException {
        if (!DocumentsContract.deleteDocument(context.getContentResolver(), file)) {
            throw new IOException("Could not remove a temporary backup file.");
        }
    }
}
