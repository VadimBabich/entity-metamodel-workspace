package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.config.StorageCounterRepair;
import io.github.vadimbabich.workspace.config.StorageCounterRepair.CorrectedCounter;
import io.github.vadimbabich.workspace.directory.CompanyRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class StorageRepairService {

  private final CompanyRepository companies;
  private final StorageCounterRepair counterRepair;

  StorageRepairService(CompanyRepository companies, StorageCounterRepair counterRepair) {
    this.companies = companies;
    this.counterRepair = counterRepair;
  }

  @Transactional(readOnly = true)
  Mono<List<Long>> companyIds() {
    return companies.companyIds();
  }

  // Nothing else belongs in this transaction: the company's uploads and purges wait for it, and with a purge its tag
  // changes.
  @Transactional
  Mono<List<CorrectedCounter>> repair(long companyId) {
    return counterRepair.repairCounters(companyId);
  }
}
