package br.com.bitabit.ecclesiacontrol.finance.repository;

import br.com.bitabit.ecclesiacontrol.core.repository.TenantScopedRepository;
import br.com.bitabit.ecclesiacontrol.finance.domain.AccountsPayable;
import br.com.bitabit.ecclesiacontrol.finance.domain.AccountsPayableSettlement;
import br.com.bitabit.ecclesiacontrol.finance.domain.PayableStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface AccountsPayableSettlementRepository extends TenantScopedRepository<AccountsPayableSettlement, UUID> {

    List<AccountsPayableSettlement> findByAccountsPayable(AccountsPayable accountsPayable);

    @Query("SELECT COALESCE(SUM(s.amount), 0) FROM AccountsPayableSettlement s WHERE s.accountsPayable.id = :payableId")
    BigDecimal sumSettledAmount(@Param("payableId") UUID payableId);

    @Query("""
    select sum(s.amount) from AccountsPayableSettlement s
     where s.accountsPayable.status in :statuses and s.accountsPayable.dueDate <= :limit
    """)
    BigDecimal sumSettled(@Param("statuses") Collection<PayableStatus> statuses, @Param("limit") LocalDate limit);

    @Query("""
    select coalesce(sum(s.amount), 0) from AccountsPayableSettlement s
     where s.accountsPayable.status in :statuses
       and s.accountsPayable.dueDate between :dueFrom and :dueTo
    """)
    BigDecimal sumSettledInWindow(@Param("statuses") Collection<PayableStatus> statuses,
                                  @Param("dueFrom") LocalDate dueFrom, @Param("dueTo") LocalDate dueTo);
}