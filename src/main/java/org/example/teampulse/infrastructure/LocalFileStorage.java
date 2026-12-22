package org.example.teampulse.infrastructure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.repository.FileStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 与成果文件共享根目录，但按 area（appeal/report）和项目分目录存取。 */
@Component
class LocalFileStorage implements FileStorage {
    private final Path root;

    LocalFileStorage(@Value("${teampulse.storage.path:${user.home}/.teampulse/files}") String path) {
        this.root = Path.of(path).toAbsolutePath().normalize();
    }

    @Override
    public Stored store(String area, long projectId, String originalFileName, String contentType, byte[] bytes) {
        String safeName = sanitizeName(originalFileName);
        String ext = extension(safeName);
        String key = area + "/p" + projectId + "/" + UUID.randomUUID() + ext;
        Path target = resolveSafe(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return new Stored(key, safeName, contentType, bytes.length, sha256(bytes));
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "文件写入失败，未生成文件记录", null);
        }
    }

    @Override
    public byte[] read(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            if (!Files.isRegularFile(target)) {
                throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                        "FILE_NOT_FOUND", "文件不存在或已被移除", null);
            }
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "读取文件失败，请稍后重试", null);
        }
    }

    @Override
    public boolean exists(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) return false;
        try {
            return Files.isRegularFile(resolveSafe(storageKey));
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public void deleteQuietly(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) return;
        try {
            Files.deleteIfExists(resolveSafe(storageKey));
        } catch (Exception ignored) {
        }
    }

    private Path resolveSafe(String key) {
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new CollaborationException(CollaborationException.Code.FORBIDDEN, "非法文件路径");
        }
        return resolved;
    }

    private static String sanitizeName(String raw) {
        String name = raw == null ? "file.bin" : Path.of(raw).getFileName().toString().strip();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isBlank()) name = "file.bin";
        if (name.length() > 180) name = name.substring(0, 180);
        return name;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return "";
        String ext = name.substring(dot).toLowerCase();
        return ext.matches("\\.[a-z0-9]{1,10}") ? ext : "";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
