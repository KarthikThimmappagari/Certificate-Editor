import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// In development the API runs on :8090 and Vite proxies /api to it, so cookies stay same-origin.
export default defineConfig({
  plugins: [react()],
  server: { port: 5173, proxy: { '/api': 'http://localhost:8090' } },
  build: { outDir: 'dist', sourcemap: false, chunkSizeWarningLimit: 900 },
});
