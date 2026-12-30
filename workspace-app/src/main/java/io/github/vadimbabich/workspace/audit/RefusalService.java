package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.config.AuditFunctions;
import io.github.vadimbabich.workspace.config.AuditFunctions.Refusal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class RefusalService {

  private final AuditFunctions auditFunctions;

  RefusalService(AuditFunctions auditFunctions) {
    this.auditFunctions = auditFunctions;
  }

  @Transactional
  Mono<Void> record(Refusal refusal) {
    return auditFunctions.recordRefusal(refusal);
  }
}
