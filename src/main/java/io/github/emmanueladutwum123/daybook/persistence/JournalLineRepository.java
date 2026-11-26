package io.github.emmanueladutwum123.daybook.persistence;

import io.github.emmanueladutwum123.daybook.domain.JournalLine;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JournalLineRepository extends JpaRepository<JournalLine, Long> {

  /**
   * One page of an account's journal lines, oldest first, starting after line {@code afterId}.
   *
   * <p>Keyset pagination rather than OFFSET: the cost of a page does not grow with its position,
   * and lines committed while a client pages through cannot shift earlier pages. Line ids for one
   * account increase in commit order (see {@code JournalLine}), so no line is skipped.
   */
  @EntityGraph(attributePaths = "transfer")
  List<JournalLine> findByAccountIdAndIdGreaterThanOrderByIdAsc(
      UUID accountId, long afterId, Limit limit);
}
