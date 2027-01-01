import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: {
      '@': new URL('./src', import.meta.url).pathname,
    },
  },
  server: {
    proxy: {
      // /api 는 gateway 가 아니라 edge 가 받는다(결정 003). Vite 는 infra/.env 를 읽지 않으므로
      // edge 포트를 바꿔 쓰면 EDGE_HOST_PORT=18000 pnpm dev 처럼 넘긴다.
      '/api': {
        target: `http://localhost:${process.env.EDGE_HOST_PORT ?? 8000}`,
        changeOrigin: true,
      },
      '/subscription': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
});
