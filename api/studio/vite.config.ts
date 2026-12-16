import { defineConfig } from 'vite';

export default defineConfig({
  base: '/studio/',
  server: {
    host: '127.0.0.1',
    proxy: { '/api': { target: 'http://127.0.0.1:8081' } },
  },
  build: { outDir: '../target/studio', emptyOutDir: true },
});
