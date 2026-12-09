package com.samiya.gallery;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Vault {
    record Media(String hash, File file, boolean video) {}

    static List<Media> list(Context context) {
        List<Media> result = new ArrayList<>();
        File[] entries = new File(context.getFilesDir(), "gallery").listFiles();
        if (entries == null) return result;
        for (File entry : entries) {
            if (!entry.getName().matches("[a-f0-9]{64}")) continue;
            File[] files = new File(entry, "photo").listFiles();
            boolean video = files == null;
            if (video) files = new File(entry, "video").listFiles();
            if (files != null && files.length == 1 && files[0].isFile()) {
                result.add(new Media(entry.getName(), files[0], video));
            }
        }
        result.sort(Comparator.comparingLong((Media media) -> media.file().lastModified()).reversed());
        return result;
    }

    static boolean move(Context context, Uri uri) throws Exception {
        var resolver = context.getContentResolver();
        String mime = resolver.getType(uri);
        if (mime == null || !(mime.startsWith("image/") || mime.startsWith("video/"))) {
            throw new IOException("Choose a photo or video.");
        }
        String name = "media";
        long expectedSize = -1;
        try (Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                if (!cursor.isNull(0)) name = cursor.getString(0);
                if (!cursor.isNull(1)) expectedSize = cursor.getLong(1);
            }
        }
        name = new File(name.replace('\\', '_').replaceAll("[\\p{Cntrl}]", "_")).getName();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "media";

        File root = new File(context.getFilesDir(), "gallery");
        Files.createDirectories(root.toPath());
        File stage = Files.createTempDirectory(root.toPath(), ".import-").toFile();
        File type = new File(stage, mime.startsWith("video/") ? "video" : "photo");
        File data = new File(type, name);
        try {
            Files.createDirectory(type.toPath());
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = resolver.openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(data)) {
                if (input == null) throw new IOException("Could not read the selected media.");
                byte[] buffer = new byte[128 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                }
                output.getFD().sync();
            }
            if (expectedSize >= 0 && data.length() != expectedSize) {
                throw new IOException("The selected file changed during import.");
            }
            String hash = hex(digest.digest());
            File destination = new File(root, hash);
            if (destination.exists()) {
                Media existing = list(context).stream().filter(item -> item.hash().equals(hash))
                        .findFirst().orElseThrow(() -> new IOException("Existing gallery entry is incomplete."));
                if (!hash.equals(hashFile(existing.file()))) {
                    throw new IOException("An existing gallery entry failed verification.");
                }
            } else {
                if (!hash.equals(hashFile(data))) throw new IOException("Copy verification failed.");
                Files.move(stage.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE);
            }
            try {
                return DocumentsContract.isDocumentUri(context, uri)
                        && DocumentsContract.deleteDocument(resolver, uri);
            } catch (Exception unsupported) {
                return false;
            }
        } finally {
            data.delete();
            type.delete();
            stage.delete();
        }
    }

    static String hashFile(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(file.toPath())) {
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = digits[(bytes[i] & 0xff) >>> 4];
            result[i * 2 + 1] = digits[bytes[i] & 0xf];
        }
        return new String(result);
    }
}
