package br.com.bitabit.ecclesiacontrol.finance.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Totais dos lançamentos que batem com o filtro (não só os da página). */
@Data
@Builder
public class TransactionSummaryResponse {
    private LocalDate from;          // null = sem limite inferior
    private LocalDate to;            // null = sem limite superior
    private String type;             // null = receitas e despesas
    private long count;
    private BigDecimal totalIncome;
    private BigDecimal totalExpense;
    private BigDecimal balance;
    private List<AccountTotal> byAccount;

    @Data @Builder
    public static class AccountTotal {
        private String code; private String name; private String type; private BigDecimal total;
    }
}
