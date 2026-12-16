package org.example.teampulse.api;

import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.ProjectService.Page;
import org.example.teampulse.application.collaboration.TaskService;
import org.example.teampulse.domain.Task;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/teams/{teamId}/tasks")
public class TaskController {
    private final TaskService tasks;

    public TaskController(TaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    public ApiResponse<Page<Task>> board(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long projectId, @PathVariable long teamId,
            @RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.of("OK", "任务看板", tasks.board(user, projectId, teamId, pageNum, pageSize));
    }

    @PostMapping
    public ApiResponse<Task> create(@AuthenticationPrincipal AccountProfile user, @PathVariable long projectId,
            @PathVariable long teamId, @RequestBody TaskService.Command input) {
        return ApiResponse.of("OK", "任务已创建", tasks.save(user, projectId, teamId, null, input));
    }

    @PutMapping("/{id}")
    public ApiResponse<Task> edit(@AuthenticationPrincipal AccountProfile user, @PathVariable long projectId,
            @PathVariable long teamId, @PathVariable long id, @RequestBody TaskService.Command input) {
        return ApiResponse.of("OK", "任务已更新", tasks.save(user, projectId, teamId, id, input));
    }

    @GetMapping("/open/{memberId}")
    public ApiResponse<List<Long>> open(@AuthenticationPrincipal AccountProfile user, @PathVariable long projectId,
            @PathVariable long teamId, @PathVariable long memberId) {
        return ApiResponse.of("OK", "在办责任", tasks.openTaskIds(user, projectId, teamId, memberId));
    }

    @GetMapping("/{id}/assignments")
    public ApiResponse<List<Task.Assignment>> history(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long id,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")
            LocalDateTime at) {
        return ApiResponse.of("OK", "历史分工", tasks.assignmentsAt(user, projectId, teamId, id, at));
    }
}
