package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

record VisibleNode(
    Node node,
    CallerCapabilities capabilities,
    Optional<ActorName> creator,
    Optional<ActorName> modifier,
    Optional<ThumbnailDimensions> thumbnail) {
}
