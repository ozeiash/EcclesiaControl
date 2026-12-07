package br.com.bitabit.ecclesiacontrol.finance.service;

import br.com.bitabit.ecclesiacontrol.core.exception.BusinessRuleException;
import br.com.bitabit.ecclesiacontrol.core.exception.ResourceNotFoundException;
import br.com.bitabit.ecclesiacontrol.core.security.TenantGuard;
import br.com.bitabit.ecclesiacontrol.core.service.AuditActor;
import br.com.bitabit.ecclesiacontrol.core.service.AuditService;
import br.com.bitabit.ecclesiacontrol.core.util.TenantContext;
import br.com.bitabit.ecclesiacontrol.finance.domain.*;
import br.com.bitabit.ecclesiacontrol.finance.dto.*;
import br.com.bitabit.ecclesiacontrol.finance.repository.AccountsPayableRepository;
import br.com.bitabit.ecclesiacontrol.finance.repository.AccountsPayableSettlementRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountsPayableService {

    private final AccountsPayableRepository payableRepository;
    private final AccountsPayableSettlementRepository settlementRepository;
    private final FinancialTransactionService transactionService;
    private final AuditService auditService;
    private final TenantGuard tenantGuard;

    @Transactional
    public AccountsPayableResponse create(CreateAccountsPayableRequest request, AuditActor actor) {
        ChartOfAccount account = transactionService.findAccountOrThrow(request.getAccountId());

        if ("REPASSE".equals(account.getCategory())) {
            throw new BusinessRuleException("Conta reservada ao fluxo de repasse entre filiais");
        }

        AccountsPayable payable = AccountsPayable.builder()
                .account(account)
                .payeeName(request.getPayeeName())
                .amount(request.getAmount())
                .dueDate(request.getDueDate())
                .expenseKind(request.getExpenseKind())
                .createdBy(actor != null ? actor.id() : null)
                .build();
        payable.setTenantId(TenantContext.getTenantId());

        AccountsPayable saved = payableRepository.save(payable);

        auditService.log(actor, TenantContext.getTenantId(), "CREATE_ACCOUNTS_PAYABLE",
                "AccountsPayable", saved.getId(), null, request.getPayeeName());

        return toResponse(saved);
    }

    @Transactional
    public AccountsPayableResponse settle(UUID payableId, SettlePayableRequest request, AuditActor actor) {
        AccountsPayable payable = payableRepository.findByIdForUpdate(payableId)
                .orElseThrow(() -> new ResourceNotFoundException("Conta a pagar não encontrada"));
        tenantGuard.requireSameTenant(payable, "Conta a pagar");

        if (payable.getStatus() == PayableStatus.PAGO || payable.getStatus() == PayableStatus.CANCELADO) {
            throw new BusinessRuleException("Não é possível dar baixa numa conta já paga ou cancelada");
        }

        BigDecimal alreadySettled = settlementRepository.sumSettledAmount(payableId);
        BigDecimal remaining = payable.getAmount().subtract(alreadySettled);

        if (request.getAmount().compareTo(remaining) > 0) {
            throw new BusinessRuleException(
                    "Valor da baixa (" + request.getAmount() + ") excede o saldo restante (" + remaining + ")");
        }

        // Gera o lançamento financeiro (DESPESA) e a baixa na mesma transação —
        // exatamente a regra de negócio combinada: baixa sempre gera lançamento.
        FinancialTransaction transaction = FinancialTransaction.builder()
                .account(payable.getAccount())
                .type(TransactionType.DESPESA)
                .amount(request.getAmount())
                .transactionDate(request.getTransactionDate())
                .description(request.getDescription() != null ? request.getDescription() : "Baixa: " + payable.getPayeeName())
                .attachmentUrl(request.getAttachmentUrl())
                .createdBy(actor != null ? actor.id() : null)
                .build();
        transaction.setTenantId(TenantContext.getTenantId());
        transaction = transactionService.save(transaction);

        AccountsPayableSettlement settlement = AccountsPayableSettlement.builder()
                .accountsPayable(payable)
                .financialTransaction(transaction)
                .amount(request.getAmount())
                .build();
        settlement.setTenantId(TenantContext.getTenantId());
        settlementRepository.save(settlement);

        BigDecimal newSettledTotal = alreadySettled.add(request.getAmount());
        payable.setStatus(newSettledTotal.compareTo(payable.getAmount()) >= 0
                ? PayableStatus.PAGO : PayableStatus.PARCIAL);
        AccountsPayable saved = payableRepository.save(payable);

        auditService.log(actor, TenantContext.getTenantId(), "SETTLE_ACCOUNTS_PAYABLE",
                "AccountsPayable", saved.getId(), null,
                java.util.Map.of("settledAmount", request.getAmount(), "newStatus", saved.getStatus()));

        return toResponse(saved);
    }

    private static final LocalDate MIN_DATE = LocalDate.of(1900, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    /** Situações que ainda têm algo a pagar: o padrão do resumo. */
    private static final List<PayableStatus> OPEN =
            List.of(PayableStatus.PENDENTE, PayableStatus.PARCIAL, PayableStatus.VENCIDO);

    /** Situação e janela de vencimento são opcionais; sem eles, lista todas. */
    @Transactional(readOnly = true)
    public Page<AccountsPayableResponse> findAll(PayableStatus status, LocalDate dueFrom, LocalDate dueTo,
                                                 Pageable pageable) {
        validateRange(dueFrom, dueTo);
        var statuses = status != null ? List.of(status) : List.of(PayableStatus.values());
        return payableRepository.search(statuses, lowerBound(dueFrom), upperBound(dueTo), pageable)
                .map(this::toResponse);
    }

    /** Sem situação informada, considera só as contas em aberto (pendente, parcial, vencida). */
    @Transactional(readOnly = true)
    public PayablesSummaryResponse summary(PayableStatus status, LocalDate dueFrom, LocalDate dueTo) {
        validateRange(dueFrom, dueTo);
        List<PayableStatus> statuses = status != null ? List.of(status) : OPEN;
        LocalDate start = lowerBound(dueFrom);
        LocalDate end = upperBound(dueTo);

        BigDecimal total = payableRepository.sumAmountInWindow(statuses, start, end);
        BigDecimal settled = settlementRepository.sumSettledInWindow(statuses, start, end);
        return PayablesSummaryResponse.builder()
                .dueFrom(dueFrom).dueTo(dueTo)
                .statuses(statuses.stream().map(Enum::name).toList())
                .count(payableRepository.countInWindow(statuses, start, end))
                .totalAmount(total).settledAmount(settled).remainingAmount(total.subtract(settled))
                .build();
    }

    private static LocalDate lowerBound(LocalDate from) {
        return from != null ? from : MIN_DATE;
    }

    private static LocalDate upperBound(LocalDate to) {
        return to != null ? to : MAX_DATE;
    }

    private static void validateRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleException("A data de vencimento inicial não pode ser posterior à final");
        }
    }

    private AccountsPayableResponse toResponse(AccountsPayable p) {
        BigDecimal settled = settlementRepository.sumSettledAmount(p.getId());
        return AccountsPayableResponse.builder()
                .id(p.getId())
                .accountName(p.getAccount().getName())
                .payeeName(p.getPayeeName())
                .amount(p.getAmount())
                .settledAmount(settled)
                .remainingAmount(p.getAmount().subtract(settled))
                .dueDate(p.getDueDate())
                .expenseKind(p.getExpenseKind().name())
                .status(p.getStatus().name())
                .build();
    }
}