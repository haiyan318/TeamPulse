package org.example.teampulse.api;

public record PageQuery(int pageNum, int pageSize) {
    public PageQuery {
        if (pageNum < 1 || pageSize < 1) {
            throw new IllegalArgumentException("pageNum 和 pageSize 必须为正整数");
        }
    }
}
