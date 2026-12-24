# Multi-stage hardened ARM64/AMD64 image for EasySSH Unified Server
# Stage 1: Build static React + TS + xterm.js UI
FROM node:22-bookworm-slim AS ui-builder
WORKDIR /ui
COPY easyssh-ui/package.json easyssh-ui/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY easyssh-ui/ ./
RUN npm run build

# Stage 2: Build Rust easyssh-server binary
FROM rust:bookworm AS rust-builder
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY easyssh-core ./easyssh-core
COPY easyssh-server ./easyssh-server
COPY docs ./docs
# Build only easyssh-server + easyssh-core without Tauri desktop deps
RUN sed -i '/"easyssh-desktop\/src-tauri",/d' Cargo.toml && cargo build --release -p easyssh-server

# Stage 3: Minimal non-root runtime image
FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 easyssh && useradd -u 10001 -g easyssh -M -s /usr/sbin/nologin easyssh
WORKDIR /app
COPY --from=rust-builder /src/target/release/easyssh-server /app/easyssh-server
COPY --from=ui-builder /ui/dist /app/static
RUN mkdir -p /app/data && chown -R easyssh:easyssh /app/data
USER 10001:10001
ENV EASYSSH_BIND=0.0.0.0:8088 \
    EASYSSH_DATA_DIR=/app/data \
    EASYSSH_STATIC_DIR=/app/static \
    EASYSSH_ORIGIN=https://easyssh.pranavakshit.in \
    COOKIE_SECURE=1
EXPOSE 8088
HEALTHCHECK --interval=30s --timeout=5s --retries=3 CMD curl -fsS http://127.0.0.1:8088/healthz || exit 1
ENTRYPOINT ["/app/easyssh-server"]
