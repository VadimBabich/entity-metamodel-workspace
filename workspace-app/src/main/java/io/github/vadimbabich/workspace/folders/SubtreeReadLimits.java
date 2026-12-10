package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Component;

@Component
class SubtreeReadLimits extends ConcurrentReadLimits {

  SubtreeReadLimits(SubtreeProperties properties) {
    super(properties, ProblemCondition.TOO_MANY_SUBTREE_READS, ProblemCondition.SUBTREE_READS_AT_CAPACITY);
  }
}
