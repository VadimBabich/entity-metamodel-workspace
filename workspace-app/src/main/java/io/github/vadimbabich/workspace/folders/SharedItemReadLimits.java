package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Component;

@Component
class SharedItemReadLimits extends ConcurrentReadLimits {

  SharedItemReadLimits(SharedItemsProperties properties) {
    super(properties, ProblemCondition.TOO_MANY_SHARED_ITEM_READS, ProblemCondition.SHARED_ITEM_READS_AT_CAPACITY);
  }
}
