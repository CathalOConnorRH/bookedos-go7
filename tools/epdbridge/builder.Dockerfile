# SPDX-License-Identifier: AGPL-3.0-only
# The daemon's build image, boox-bridge-builder:1: Alpine 3.22, gcc 14.2.0 (musl), libdrm headers.
# epdbridge must be static-pie (/system/bin has no musl loader). Rebuild the image with:
#   cd tools/epdbridge && docker build -t boox-bridge-builder:1 -f builder.Dockerfile .
FROM alpine:3.22
RUN apk add --no-cache gcc musl-dev libdrm-dev linux-headers
WORKDIR /w
