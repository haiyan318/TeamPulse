package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.GroupService;
import org.example.teampulse.application.collaboration.TaskHandover;
import org.example.teampulse.application.collaboration.ProjectService.Page;
import org.example.teampulse.domain.Team;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/teams")
public class GroupController {
    private final GroupService groups;

    private final TaskHandover handover;

    public GroupController(GroupService groups, TaskHandover handover) {
        this.groups = groups;
        this.handover = handover;
    }

    @GetMapping("/{id}/members/{memberId}/handover")
    public ApiResponse<TaskHandover.Preview> preview(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long id, @PathVariable long memberId) {
        return ApiResponse.of("OK", "在办责任", handover.preview(actor, projectId, id, memberId));
    }

    @PostMapping("/{id}/members/{memberId}/leave")
    public ApiResponse<Team> leave(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @PathVariable long id, @PathVariable long memberId, @RequestBody TaskHandover.Leave command) {
        return ApiResponse.of("OK", "离组已完成", handover.leave(actor, projectId, id, memberId, command));
    }

    @GetMapping
    public ApiResponse<Page<Team>> list(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.of("OK", "小组名单", groups.list(actor, projectId, pageNum, pageSize));
    }

    @PostMapping
    public ApiResponse<Team> create(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody GroupService.Create command) {
        return ApiResponse.of("OK", "小组已创建", groups.createTeam(actor, projectId, command));
    }

    @PostMapping("/{id}/members")
    public ApiResponse<Team> add(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @PathVariable long id, @RequestBody GroupService.Add command) {
        return ApiResponse.of("OK", "成员已添加", groups.addMember(actor, projectId, id, command));
    }

    @PutMapping("/{id}/leader")
    public ApiResponse<Team> assign(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @PathVariable long id, @RequestBody GroupService.Assign command) {
        return ApiResponse.of("OK", "组长已更新", groups.assignLeader(actor, projectId, id, command));
    }
}
