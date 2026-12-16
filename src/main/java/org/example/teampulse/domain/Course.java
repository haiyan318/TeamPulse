package org.example.teampulse.domain;

public record Course(long id, String name, long teacherId, String term, String status, long version) {
    public boolean isOwner(long accountId) {
        return teacherId == accountId;
    }
}
