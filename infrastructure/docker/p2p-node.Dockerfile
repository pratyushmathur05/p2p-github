FROM golang:1.26-alpine AS builder

WORKDIR /src
COPY p2p-node/go.mod p2p-node/go.sum* ./
RUN go mod download

COPY p2p-node/ ./
RUN CGO_ENABLED=0 go build -o /out/peerforge-node ./cmd/node

FROM alpine:3.21

RUN adduser -D -h /home/peerforge peerforge
USER peerforge
WORKDIR /home/peerforge

COPY --from=builder /out/peerforge-node /usr/local/bin/peerforge-node

ENTRYPOINT ["peerforge-node"]
