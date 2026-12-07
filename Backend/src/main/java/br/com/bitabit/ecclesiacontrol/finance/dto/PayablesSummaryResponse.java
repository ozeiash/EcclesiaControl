package br.com.bitabit.ecclesiacontrol.finance.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Totais das contas a pagar com vencimento na janela informada. */
@Data
@Builder
public class PayablesSummaryResponse {
    private LocalDate dueFrom;       // null = sem limite inferior
    private LocalDate dueTo;         // null = sem limite superior
    private List<String> statuses;   // situações consideradas
    private long count;
    private BigDecimal totalAmount;
    private BigDecimal settledAmount;
    private BigDecimal remainingAmount;
}
