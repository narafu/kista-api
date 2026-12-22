package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.FinanceGroupInvitationRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceGroupInvitationResponse;
import com.kista.api.finance.adapter.in.web.dto.FinanceGroupInvitationStatusRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceGroupMemberResponse;
import com.kista.api.finance.adapter.in.web.dto.FinanceGroupResponse;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.finance.application.service.FinanceGroupService;
import com.kista.shared.platform.page.Items;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance")
@RequiredArgsConstructor
public class FinanceGroupController {

    private final FinanceGroupService financeGroupService;
    private final FinanceMemberPort financeMemberPort; // 멤버 닉네임 조회(user 모듈 의존은 포트 어댑터가 격리)

    @Operation(summary = "내 그룹 목록 조회", description = "[전량형: 소속 그룹 수] 내가 속한 그룹 목록(한 사용자는 최대 1개 그룹).")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping("/groups")
    public Items<FinanceGroupResponse> listMyGroups(@AuthenticationPrincipal UUID userId) {
        return Items.of(financeGroupService.listMyGroups(userId).stream()
                .map(FinanceGroupResponse::from)
                .toList());
    }

    @Operation(summary = "그룹 멤버 목록 조회", description = "[전량형: 그룹 멤버 수]")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "403", description = "그룹 멤버가 아님")
    })
    @GetMapping("/groups/{id}/members")
    public Items<FinanceGroupMemberResponse> listMembers(
            @Parameter(description = "그룹 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return Items.of(financeGroupService.listMembers(id, userId).stream()
                // 조회와 탈퇴 사이 경합으로 방금 탈퇴한 멤버는 닉네임 없이(null) 보여준다 — 목록 전체를 404로 죽이지 않는다
                .map(m -> FinanceGroupMemberResponse.from(m, financeMemberPort.nicknameOf(m.userId()).orElse(null)))
                .toList());
    }

    @Operation(summary = "그룹 초대 생성", description = "그룹 OWNER만 생성할 수 있습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "생성 성공"),
            @ApiResponse(responseCode = "400", description = "유효 시간이 1~720시간 밖"),
            @ApiResponse(responseCode = "403", description = "내 그룹이 아니거나 그룹 OWNER가 아님")
    })
    @PostMapping("/groups/{id}/invitations")
    public ResponseEntity<FinanceGroupInvitationResponse> invite(
            @Parameter(description = "그룹 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody FinanceGroupInvitationRequest request) {
        var invitation = financeGroupService.invite(id, userId, request.expiresInHours());
        return ResponseEntity.created(URI.create("/api/finance/invitations/" + invitation.code()))
                .body(FinanceGroupInvitationResponse.from(invitation));
    }

    @Operation(summary = "그룹 초대 수락/거절")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "처리 성공"),
            @ApiResponse(responseCode = "400", description = "수락·거절이 아닌 상태"),
            @ApiResponse(responseCode = "403", description = "본인이 발급한 초대"),
            @ApiResponse(responseCode = "404", description = "초대를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "만료·처리된 초대, 해체된 그룹·떠난 발급자의 초대, 또는 이미 다른 그룹 소속")
    })
    @PatchMapping("/invitations/{code}")
    public FinanceGroupResponse respondToInvitation(
            @Parameter(description = "초대 코드") @PathVariable String code,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody FinanceGroupInvitationStatusRequest request) {
        FinanceGroupInvitation invitation = financeGroupService.respondToInvitation(code, userId, request.status());
        return financeGroupService.listMyGroups(userId).stream()
                .filter(g -> g.id().equals(invitation.groupId()))
                .findFirst()
                .map(FinanceGroupResponse::from)
                .orElseGet(() -> new FinanceGroupResponse(invitation.groupId(), null));
    }

    @Operation(summary = "그룹 탈퇴 / 멤버 추방", description = "본인이 나가거나(userId=본인) OWNER가 다른 멤버를 추방할 수 있습니다. 마지막 멤버가 나가면 그룹이 삭제되고, OWNER가 나가면 가장 먼저 합류한 멤버가 OWNER를 승계합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "탈퇴 성공"),
            @ApiResponse(responseCode = "403", description = "본인이거나 OWNER가 아님")
    })
    @DeleteMapping("/groups/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leaveGroup(
            @Parameter(description = "그룹 ID") @PathVariable UUID id,
            @Parameter(description = "탈퇴 대상 사용자 ID") @PathVariable UUID userId,
            @AuthenticationPrincipal UUID requesterId) {
        financeGroupService.leaveGroup(id, requesterId, userId);
    }
}
