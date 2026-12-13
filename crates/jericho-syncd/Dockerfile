# Minimal multi-stage Dockerfile for `jericho-syncd` (zero-knowledge blind-blob sync relay).
# All runtime configuration (e.g. JERICHO_SYNCD_BIND) is injected strictly via env vars.

FROM rust:1.85-slim AS builder
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY crates ./crates
RUN cargo build --release -p jericho-syncd

FROM debian:bookworm-slim
RUN useradd --system --uid 10001 jericho
COPY --from=builder /src/target/release/jericho-syncd /usr/local/bin/jericho-syncd
USER jericho
ENV JERICHO_SYNCD_BIND=0.0.0.0:8787
EXPOSE 8787
ENTRYPOINT ["/usr/local/bin/jericho-syncd"]
