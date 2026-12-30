package com.teamtask.app.obs;

import java.util.Set;

final class BizEventTypes {

    static final Set<String> ALLOWED = Set.of(
            "task.created",
            "task.status_changed",
            "task.deadline_changed",
            "task.blocked_changed",
            "task.subtask.created_manually",
            "report.submitted",
            "report.reviewed",
            "ai.draft.created",
            "ai.draft.decided",
            "ai.draft.expired",
            "ui.ai_panel_opened",
            "ui.draft_viewed",
            "ui.report_form_opened",
            "ui.report_form_submitted",
            "ui.ai_result_rendered",
            "ui.simplified_mode_shown");

    private BizEventTypes() {
    }
}
