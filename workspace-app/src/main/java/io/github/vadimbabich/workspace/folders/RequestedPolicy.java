package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.RequiredAttributes;

record RequestedPolicy(RequiredAttributes attributes, short level) {
}
