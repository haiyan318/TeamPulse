package org.example.teampulse.repository;

import org.example.teampulse.domain.Evidence;

public interface EvidenceStorage {
    Evidence.StoredFile store(long projectId, long taskId, String originalFileName, String contentType, byte[] bytes);
    byte[] read(String storageKey);
    void deleteQuietly(String storageKey);
}
