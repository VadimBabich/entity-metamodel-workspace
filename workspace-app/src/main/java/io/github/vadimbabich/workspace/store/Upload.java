package io.github.vadimbabich.workspace.store;

import java.util.OptionalLong;
import org.springframework.core.io.buffer.DataBuffer;
import reactor.core.publisher.Flux;

/** One request's file: its bytes, which can be read once, and what the request states of them. */
public record Upload(OptionalLong declaredLength, StatedDigests digests, Flux<DataBuffer> body) {
}
