package io.github.emmanueladutwum123.daybook.persistence;

import io.github.emmanueladutwum123.daybook.domain.Transfer;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

  @EntityGraph(attributePaths = "lines")
  @Query("select t from Transfer t where t.id = :id")
  Optional<Transfer> findWithLines(@Param("id") UUID id);

  boolean existsByReversesId(UUID reversesId);
}
