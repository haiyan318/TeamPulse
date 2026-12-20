package org.example.teampulse.repository;

/** 申诉证据与报告文件的隔离存储。key 由调用方按用途生成，不能跨用途读取。 */
public interface FileStorage {
    record Stored(String storageKey, String fileName, String contentType, long size, String sha256) {}

    Stored store(String area, long projectId, String originalFileName, String contentType, byte[] bytes);
    byte[] read(String storageKey);
    boolean exists(String storageKey);
    void deleteQuietly(String storageKey);
}
