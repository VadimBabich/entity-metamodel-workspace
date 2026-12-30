package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.config.AuditFunctions;
import io.github.vadimbabich.workspace.config.JobLocks;
import java.time.LocalDate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// One transaction for each month: a drop that fails undoes no month changed before it.
@Service
class AuditMonthsService {

  static final int JOB_LOCKS = 1;
  // Job 1 of the family is the sweep of objects no row names.
  static final int AUDIT_MONTHS = 2;

  private final AuditFunctions auditFunctions;
  private final JobLocks jobLocks;

  AuditMonthsService(AuditFunctions auditFunctions, JobLocks jobLocks) {
    this.auditFunctions = auditFunctions;
    this.jobLocks = jobLocks;
  }

  @Transactional
  Mono<Step> createNextMissingMonth() {
    return unlessAnotherInstanceWorks(auditFunctions.createNextMissingMonth());
  }

  @Transactional
  Mono<Step> dropOldestMonthBefore(LocalDate firstKept) {
    return unlessAnotherInstanceWorks(auditFunctions.dropOldestMonthBefore(firstKept));
  }

  @Transactional(readOnly = true)
  Mono<Integer> monthsAhead() {
    return auditFunctions.monthsAhead();
  }

  private Mono<Step> unlessAnotherInstanceWorks(Mono<LocalDate> changedMonth) {
    Mono<Step> stepTaken = changedMonth
        .map(_ -> Step.CHANGED_A_MONTH)
        .defaultIfEmpty(Step.NOTHING_LEFT);

    return jobLocks.takenUnlessHeldElsewhere(JOB_LOCKS, AUDIT_MONTHS)
        .filter(Boolean::booleanValue)
        .flatMap(_ -> stepTaken)
        .defaultIfEmpty(Step.LEFT_TO_ANOTHER_INSTANCE);
  }

  enum Step { CHANGED_A_MONTH, NOTHING_LEFT, LEFT_TO_ANOTHER_INSTANCE }
}
