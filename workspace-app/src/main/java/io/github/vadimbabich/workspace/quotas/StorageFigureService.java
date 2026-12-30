package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class StorageFigureService {

  private final CompanyStorageFiguresRepository companies;

  StorageFigureService(CompanyStorageFiguresRepository companies) {
    this.companies = companies;
  }

  @Transactional(readOnly = true)
  Mono<List<CompanyStorageFigures>> figuresOfEveryCompany() {
    return companies.figuresOfEveryCompany();
  }
}
