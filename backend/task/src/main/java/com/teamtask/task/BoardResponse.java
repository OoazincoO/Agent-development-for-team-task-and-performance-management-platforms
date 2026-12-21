package com.teamtask.task;

import java.util.List;

public record BoardResponse(String dim, List<BoardColumnResponse> columns) {
}
