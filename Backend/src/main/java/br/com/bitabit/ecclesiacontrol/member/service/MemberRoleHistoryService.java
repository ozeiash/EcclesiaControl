package br.com.bitabit.ecclesiacontrol.member.service;

import br.com.bitabit.ecclesiacontrol.core.exception.BusinessRuleException;
import br.com.bitabit.ecclesiacontrol.core.exception.ResourceNotFoundException;
import br.com.bitabit.ecclesiacontrol.core.service.AuditActor;
import br.com.bitabit.ecclesiacontrol.core.service.AuditService;
import br.com.bitabit.ecclesiacontrol.core.util.TenantContext;
import br.com.bitabit.ecclesiacontrol.member.domain.Member;
import br.com.bitabit.ecclesiacontrol.member.domain.MemberRoleHistory;
import br.com.bitabit.ecclesiacontrol.member.dto.MemberRoleHistoryRequest;
import br.com.bitabit.ecclesiacontrol.member.dto.MemberRoleHistoryResponse;
import br.com.bitabit.ecclesiacontrol.member.repository.MemberRepository;
import br.com.bitabit.ecclesiacontrol.member.repository.MemberRoleHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MemberRoleHistoryService {

    private final MemberRoleHistoryRepository roleHistoryRepository;
    private final MemberRepository memberRepository;
    private final AuditService auditService;

    @Transactional
    public MemberRoleHistoryResponse addEntry(UUID memberId, MemberRoleHistoryRequest request, AuditActor actor) {
        Member member = findMemberOrThrow(memberId);
        validateDates(request.getStartedAt(), request.getEndedAt());

        MemberRoleHistory entry = MemberRoleHistory.builder()
                .member(member)
                .role(request.getRole())
                .startedAt(request.getStartedAt())
                .endedAt(request.getEndedAt())
                .build();
        entry.setTenantId(member.getTenantId());

        MemberRoleHistory saved = roleHistoryRepository.save(entry);

        // Só um cargo em exercício define o "cargo atual". Lançar um cargo antigo, já encerrado, não o altera.
        if (saved.getEndedAt() == null) {
            refreshCurrentRole(member);
        }

        auditService.log(actor, TenantContext.getTenantId(), "ADD_MEMBER_ROLE_HISTORY", "Member",
                member.getId(), null, toResponse(saved));

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<MemberRoleHistoryResponse> findByMember(UUID memberId) {
        Member member = findMemberOrThrow(memberId);
        return roleHistoryRepository.findByMemberOrderByStartedAtDesc(member)
                .stream().map(this::toResponse).collect(Collectors.toList());
    }

    @Transactional
    public MemberRoleHistoryResponse closeEntry(UUID memberId, UUID historyId, LocalDate endedAt, AuditActor actor) {
        Member member = findMemberOrThrow(memberId);
        MemberRoleHistory entry = roleHistoryRepository.findById(historyId)
                .orElseThrow(() -> new ResourceNotFoundException("Registro de histórico não encontrado"));

        if (!entry.getMember().getId().equals(member.getId())) {
            throw new ResourceNotFoundException("Registro de histórico não pertence a esse membro");
        }

        if (entry.getEndedAt() != null) {
            throw new BusinessRuleException("Este cargo já foi encerrado");
        }
        LocalDate end = endedAt != null ? endedAt : LocalDate.now();
        validateDates(entry.getStartedAt(), end);

        entry.setEndedAt(end);
        MemberRoleHistory saved = roleHistoryRepository.save(entry);
        refreshCurrentRoleAfterClose(member, saved);

        auditService.log(actor, TenantContext.getTenantId(), "CLOSE_MEMBER_ROLE_HISTORY", "Member",
                member.getId(), null, toResponse(saved));

        return toResponse(saved);
    }

    private void validateDates(LocalDate startedAt, LocalDate endedAt) {
        if (endedAt != null && startedAt != null && endedAt.isBefore(startedAt)) {
            throw new BusinessRuleException("A data de fim não pode ser anterior à data de início do cargo");
        }
    }

    /** O cargo atual passa a ser o cargo em exercício com início mais recente. */
    private void refreshCurrentRole(Member member) {
        roleHistoryRepository.findByMemberAndEndedAtIsNullOrderByStartedAtDesc(member).stream().findFirst()
                .ifPresent(open -> {
                    member.setCurrentRole(open.getRole());
                    memberRepository.save(member);
                });
    }

    /**
     * Ao encerrar um cargo: se ainda houver outro em exercício, ele vira o cargo atual; se não houver e o cargo
     * atual era o que foi encerrado, o campo é limpo. Um texto digitado à mão que não coincide com o cargo
     * encerrado não é tocado.
     */
    private void refreshCurrentRoleAfterClose(Member member, MemberRoleHistory closed) {
        var open = roleHistoryRepository.findByMemberAndEndedAtIsNullOrderByStartedAtDesc(member);
        if (!open.isEmpty()) {
            member.setCurrentRole(open.get(0).getRole());
            memberRepository.save(member);
        } else if (closed.getRole() != null && closed.getRole().equalsIgnoreCase(member.getCurrentRole())) {
            member.setCurrentRole(null);
            memberRepository.save(member);
        }
    }

    private Member findMemberOrThrow(UUID id) {
        return memberRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Membro não encontrado"));
    }

    private MemberRoleHistoryResponse toResponse(MemberRoleHistory h) {
        return MemberRoleHistoryResponse.builder()
                .id(h.getId())
                .role(h.getRole())
                .startedAt(h.getStartedAt())
                .endedAt(h.getEndedAt())
                .build();
    }
}