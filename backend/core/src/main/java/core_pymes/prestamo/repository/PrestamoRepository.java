package core_pymes.prestamo.repository;

import core_pymes.prestamo.domain.Prestamo;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import core_pymes.prestamo.domain.EstadoPrestamo;

@Repository
public interface PrestamoRepository extends JpaRepository<Prestamo, UUID> {

    List<Prestamo> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<Prestamo> findByTenantIdAndStatus(UUID tenantId, EstadoPrestamo status);

    // DS-010: SELECT ... FOR UPDATE — lo usa solo registrarPago (read-modify-write del saldo).
    // @Query explícito: el sufijo "ForUpdate" en un derived name se parsearía como id.forUpdate
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Prestamo p where p.id = :id")
    Optional<Prestamo> findByIdForUpdate(@Param("id") UUID id);
}
