import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';

// `npm run dev` serves the UI on :5173 and proxies the API to a running `asset-browser serve`.
export default defineConfig({
  plugins: [svelte()],
  server: { port: 5173, proxy: { '/api': 'http://127.0.0.1:7420' } },
  build: { outDir: 'dist', emptyOutDir: true },
});
