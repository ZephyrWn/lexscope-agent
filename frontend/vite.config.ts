import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import path from 'node:path';

function applyDemoHeaders(proxyReq: import('node:http').ClientRequest): void {
  proxyReq.removeHeader('authorization');
  proxyReq.removeHeader('origin');
  proxyReq.setHeader('X-API-Key', 'dev-admin-key-2026');
  proxyReq.setHeader('X-Tenant-ID', 'public');
}

export default defineConfig({
  plugins: [vue()],
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          const normalizedId = id.replace(/\\/g, '/');
          if (!normalizedId.includes('/node_modules/')) {
            return undefined;
          }
          if (normalizedId.includes('/node_modules/vue')) {
            return 'vendor-vue';
          }
          if (
            normalizedId.includes('/node_modules/marked') ||
            normalizedId.includes('/node_modules/dompurify') ||
            normalizedId.includes('/node_modules/highlight.js')
          ) {
            return 'vendor-markdown';
          }
          return undefined;
        }
      }
    }
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src')
    }
  },
  server: {
    host: true,
    port: 5173,
    proxy: {
      '/api/ai/pdf/upload/': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (requestPath) => requestPath.replace(/^\/api/, ''),
        configure: (proxy) => {
          proxy.on('proxyReq', applyDemoHeaders);
        }
      },
      '/api/ai/react/': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (requestPath) => requestPath.replace(/^\/api/, ''),
        configure: (proxy) => {
          proxy.on('proxyReq', applyDemoHeaders);
        }
      },
      '/api/ai/legal/': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (requestPath) => requestPath.replace(/^\/api/, ''),
        configure: (proxy) => {
          proxy.on('proxyReq', applyDemoHeaders);
        }
      },
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        rewrite: (requestPath) => requestPath.replace(/^\/api/, '')
      }
    }
  }
});
