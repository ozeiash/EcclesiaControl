package br.com.bitabit.ecclesiacontrol.finance.repository;

import br.com.bitabit.ecclesiacontrol.core.repository.TenantScopedRepository;
import br.com.bitabit.ecclesiacontrol.finance.domain.AccountsPayable;
import br.com.bitabit.ecclesiacontrol.finance.domain.PayableStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AccountsPayableRepository extends TenantScopedRepository<AccountsPayable, UUID> {
    Page<AccountsPayable> findByStatus(PayableStatus status, Pageable pageable);

    @Query("""
    select p from AccountsPayable p
     where p.status in :statuses and p.dueDate between :dueFrom and :dueTo
    """)
    Page<AccountsPayable> search(@Param("statuses") Collection<PayableStatus> statuses,
                                 @Param("dueFrom") LocalDate dueFrom, @Param("dueTo") LocalDate dueTo,
                                 Pageable pageable);

    @Query("""
    select count(p) from AccountsPayable p
     where p.status in :statuses and p.dueDate between :dueFrom and :dueTo
    """)
    long countInWindow(@Param("statuses") Collection<PayableStatus> statuses,
                       @Param("dueFrom") LocalDate dueFrom, @Param("dueTo") LocalDate dueTo);

    @Query("""
    select coalesce(sum(p.amount), 0) from AccountsPayable p
     where p.status in :statuses and p.dueDate between :dueFrom and :dueTo
    """)
    BigDecimal sumAmountInWindow(@Param("statuses") Collection<PayableStatus> statuses,
                                 @Param("dueFrom") LocalDate dueFrom, @Param("dueTo") LocalDate dueTo);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from AccountsPayable p where p.id = :id")
    Optional<AccountsPayable> findByIdForUpdate(@Param("id") UUID id);
    @Query("select sum(p.amount) from AccountsPayable p where p.status in :statuses and p.dueDate <= :limit")
    BigDecimal sumAmount(@Param("statuses") Collection<PayableStatus> statuses, @Param("limit") LocalDate limit);
}