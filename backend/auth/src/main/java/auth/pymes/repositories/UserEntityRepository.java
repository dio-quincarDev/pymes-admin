package auth.pymes.repositories;

import auth.pymes.common.models.entities.UserEntity;
import auth.pymes.common.models.enums.AuthProvider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserEntityRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByProviderAndProviderId(AuthProvider provider, String providerId);

    Optional<UserEntity> findByEmail(String email);

    boolean existsByEmail(String email);

    // DS-030: SELECT ... FOR UPDATE — serializa la creación FREE por usuario (patrón DS-010).
    // @Query explícito: el sufijo "ForUpdate" en un derived name se parsearía como id.forUpdate
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserEntity u where u.id = :id")
    Optional<UserEntity> findByIdForUpdate(@Param("id") UUID id);
}
