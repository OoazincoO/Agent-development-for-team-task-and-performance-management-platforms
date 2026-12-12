package com.teamtask.common.web;

import java.util.List;

public record PageResponse<T>(List<T> items, long total) {

    public PageResponse {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
