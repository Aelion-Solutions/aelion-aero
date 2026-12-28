package com.aelion.aero.common.module;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * A module JAR, read from disk once. The checksum, the manifest and the classes all come from these
 * bytes, so nobody can swap the file in between, and the file does not stay open.
 */
final class ModuleJar {

    static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final int MAX_CONTENT_BYTES = 256 * 1024 * 1024;

    private final byte[] bytes;

    private ModuleJar(byte[] bytes) {
        this.bytes = bytes;
    }

    static ModuleJar read(Path file) throws ModuleException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = readLimited(in, MAX_BYTES);
            if (bytes == null) {
                throw new ModuleException("The JAR is larger than " + MAX_BYTES / (1024 * 1024) + " MB");
            }
            return new ModuleJar(bytes);
        } catch (IOException e) {
            throw new ModuleException("The JAR cannot be read", e);
        }
    }

    String sha256() throws ModuleException {
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new ModuleException("This Java has no SHA-256", e);
        }
    }

    /** Content of one file, or {@code null} if the JAR does not have it. */
    byte[] file(String name, int maxBytes) throws ModuleException {
        try (ZipInputStream zip = open()) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (name.equals(entry.getName())) {
                    byte[] content = readLimited(zip, maxBytes);
                    if (content == null) {
                        throw new ModuleException(name + " is larger than " + maxBytes + " bytes");
                    }
                    return content;
                }
            }
            return null;
        } catch (IOException | IllegalArgumentException e) {
            throw new ModuleException("The JAR is damaged", e);
        }
    }

    /** All files by name. */
    Map<String, byte[]> files() throws ModuleException {
        Map<String, byte[]> files = new HashMap<String, byte[]>();
        int left = MAX_CONTENT_BYTES;
        try (ZipInputStream zip = open()) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] content = readLimited(zip, left);
                if (content == null) {
                    throw new ModuleException("The JAR unpacks to more than "
                            + MAX_CONTENT_BYTES / (1024 * 1024) + " MB");
                }
                left -= content.length;
                if (!files.containsKey(entry.getName())) {
                    files.put(entry.getName(), content);
                }
            }
            return files;
        } catch (IOException | IllegalArgumentException e) {
            throw new ModuleException("The JAR is damaged", e);
        }
    }

    private ZipInputStream open() {
        return new ZipInputStream(new ByteArrayInputStream(bytes));
    }

    /** Everything in the stream, or {@code null} if it is longer than {@code maxBytes}. */
    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (read > maxBytes - out.size()) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
