package br.com.bitabit.ecclesiacontrol.finance.service;

import br.com.bitabit.ecclesiacontrol.core.exception.BusinessRuleException;
import br.com.bitabit.ecclesiacontrol.core.exception.ResourceNotFoundException;
import br.com.bitabit.ecclesiacontrol.core.security.AuthenticatedUser;
import br.com.bitabit.ecclesiacontrol.core.service.AuditActor;
import br.com.bitabit.ecclesiacontrol.core.service.AuditService;
import br.com.bitabit.ecclesiacontrol.core.util.TenantContext;
import br.com.bitabit.ecclesiacontrol.finance.domain.ChartOfAccount;
import br.com.bitabit.ecclesiacontrol.finance.domain.FinancialTransaction;
import br.com.bitabit.ecclesiacontrol.finance.domain.TransactionType;
import br.com.bitabit.ecclesiacontrol.finance.dto.FinancialTransactionRequest;
import br.com.bitabit.ecclesiacontrol.finance.dto.FinancialTransactionResponse;
import br.com.bitabit.ecclesiacontrol.finance.dto.TransactionSummaryResponse;
import br.com.bitabit.ecclesiacontrol.finance.repository.ChartOfAccountRepository;
import br.com.bitabit.ecclesiacontrol.finance.repository.FinancialTransactionRepository;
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
public class FinancialTransactionService {

    private final FinancialTransactionRepository transactionRepository;
    private final ChartOfAccountRepository accountRepository;
    private final AuditService auditService;
    private final PeriodGuard periodGuard;

    @Transactional
    public FinancialTransactionResponse create(FinancialTransactionRequest request, AuditActor actor) {
        ChartOfAccount account = findAccountOrThrow(request.getAccountId());

        if ("REPASSE".equals(account.getCategory())) {
            throw new BusinessRuleException("Conta reservada ao fluxo de repasse entre filiais");
        }

        FinancialTransaction transaction = FinancialTransaction.builder()
                .account(account)
                .type(account.getType())
                .amount(request.getAmount())
                .transactionDate(request.getTransactionDate())
                .description(request.getDescription())
                .attachmentUrl(request.getAttachmentUrl())
                .createdBy(actor != null ? actor.id() : null)
                .build();
        transaction.setTenantId(TenantContext.getTenantId());

        FinancialTransaction saved = save(transaction);

        auditService.log(actor, TenantContext.getTenantId(), "CREATE_FINANCIAL_TRANSACTION",
                "FinancialTransaction", saved.getId(), null, toResponse(saved));

        return toResponse(saved);
    }

    private static final LocalDate MIN_DATE = LocalDate.of(1900, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);

    /** Todos os parâmetros são opcionais: sem filtro, lista tudo da filial ativa. */
    @Transactional(readOnly = true)
    public Page<FinancialTransactionResponse> findAll(TransactionType type, LocalDate from, LocalDate to,
                                                      Pageable pageable) {
        validateRange(from, to);
        return transactionRepository.search(typesOf(type), lowerBound(from), upperBound(to), pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public TransactionSummaryResponse summary(TransactionType type, LocalDate from, LocalDate to) {
        validateRange(from, to);
        var types = typesOf(type);
        LocalDate start = lowerBound(from);
        LocalDate end = upperBound(to);

        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        long count = 0;
        for (var row : transactionRepository.searchTotals(types, start, end)) {
            BigDecimal total = row.getTotal() != null ? row.getTotal() : BigDecimal.ZERO;
            count += row.getCnt() != null ? row.getCnt() : 0;
            if (row.getType() == TransactionType.RECEITA) income = income.add(total);
            else expense = expense.add(total);
        }
        var byAccount = transactionRepository.searchTotalsByAccount(types, start, end).stream()
                .map(a -> TransactionSummaryResponse.AccountTotal.builder()
                        .code(a.getCode()).name(a.getName()).type(a.getType().name()).total(a.getTotal()).build())
                .toList();

        return TransactionSummaryResponse.builder()
                .from(from).to(to).type(type != null ? type.name() : null)
                .count(count).totalIncome(income).totalExpense(expense).balance(income.subtract(expense))
                .byAccount(byAccount)
                .build();
    }

    private static List<TransactionType> typesOf(TransactionType type) {
        return type != null ? List.of(type) : List.of(TransactionType.values());
    }

    private static LocalDate lowerBound(LocalDate from) {
        return from != null ? from : MIN_DATE;
    }

    private static LocalDate upperBound(LocalDate to) {
        return to != null ? to : MAX_DATE;
    }

    private static void validateRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleException("A data inicial não pode ser posterior à data final");
        }
    }

    ChartOfAccount findAccountOrThrow(UUID id) {
        return accountRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Conta contábil não encontrada"));
    }

    FinancialTransactionResponse toResponse(FinancialTransaction t) {
        return FinancialTransactionResponse.builder()
                .id(t.getId())
                .accountCode(t.getAccount().getCode())
                .accountName(t.getAccount().getName())
                .type(t.getType().name())
                .amount(t.getAmount())
                .transactionDate(t.getTransactionDate())
                .description(t.getDescription())
                .attachmentUrl(t.getAttachmentUrl())
                .createdAt(t.getCreatedAt())
                .build();
    }

    @Transactional
    public FinancialTransaction save(FinancialTransaction transaction) {
        periodGuard.requireOpen(transaction.getTenantId(), transaction.getTransactionDate());
        return transactionRepository.save(transaction);
    }

}