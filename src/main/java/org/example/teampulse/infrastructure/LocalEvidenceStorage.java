package org.example.teampulse.infrastructure;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.domain.Evidence;
import org.example.teampulse.repository.EvidenceStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class LocalEvidenceStorage implements EvidenceStorage {
    private final Path root;

    LocalEvidenceStorage(@Value("${teampulse.storage.path:${user.home}/.teampulse/files}") String path) {
        this.root = Path.of(path).toAbsolutePath().normalize();
    }

    @Override
    public Evidence.StoredFile store(long projectId, long taskId, String originalFileName, String contentType, byte[] bytes) {
        String safeName = sanitizeName(originalFileName);
        String ext = extension(safeName);
        String key = "p" + projectId + "/t" + taskId + "/" + UUID.randomUUID() + ext;
        Path target = resolveSafe(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return new Evidence.StoredFile(key, safeName, contentType, bytes.length, sha256(bytes));
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "成果文件写入失败，未生成成果版本", null);
        }
    }

    @Override
    public byte[] read(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            if (!Files.isRegularFile(target)) {
                throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                        "FILE_NOT_FOUND", "成果文件不存在或已被移除", null);
            }
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "读取成果文件失败，请稍后重试", null);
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
        String name = raw == null ? "evidence.bin" : Path.of(raw).getFileName().toString().strip();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isBlank()) name = "evidence.bin";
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
