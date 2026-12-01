// SPDX-License-Identifier: AGPL-3.0-only
import { defineConfig } from 'vite';
// Served from ota.bookedos.dev/app/ (the / route is rewritten to /app/index.html), beside the update feeds.
export default defineConfig({ base: '/app/', build: { target: 'es2022', outDir: 'dist/app', emptyOutDir: true, assetsInlineLimit: 0 } });
