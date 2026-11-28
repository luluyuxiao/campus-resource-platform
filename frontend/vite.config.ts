/// <reference types="vitest/config" />
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import { readdirSync, readFileSync } from 'node:fs'
import type { Plugin } from 'vite'

/** PDF.js 在 Worker 中按原始文件名加载字体、CMap 和解码资源。 */
function pdfPreviewAssets(): Plugin {
  const packageRoot = new URL('./node_modules/pdfjs-dist/', import.meta.url)
  return {
    name: 'pdf-preview-assets',
    apply: 'build',
    generateBundle() {
      this.emitFile({ type: 'asset', fileName: 'pdfjs/LICENSE', source: readFileSync(new URL('LICENSE', packageRoot)) })
      for (const directory of ['cmaps', 'standard_fonts', 'wasm', 'iccs']) {
        const source = new URL(`${directory}/`, packageRoot)
        for (const file of readdirSync(source, { withFileTypes: true })) {
          // Canvas 预览未启用 PDF 表单脚本运行时。
          if (!file.isFile() || file.name === 'quickjs-eval.wasm') continue
          this.emitFile({ type: 'asset', fileName: `pdfjs/${directory}/${file.name}`, source: readFileSync(new URL(file.name, source)) })
        }
      }
    },
  }
}

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  // 代理目标只读取本地环境变量，避免把后端地址或敏感配置写死在页面代码中。
  const environment = loadEnv(mode, process.cwd(), '')
  const apiProxyTarget = environment.VITE_API_PROXY_TARGET || 'http://127.0.0.1:8080'

  return {
    plugins: [vue(), pdfPreviewAssets()],
    build: {
      rolldownOptions: {
        output: {
          // 线上静态服务为 .js 注册了 JavaScript MIME，模块 Worker 同样可用 .js 扩展名。
          assetFileNames: (asset) => asset.names.includes('pdf.worker.min.mjs')
            ? 'assets/[name]-[hash].js'
            : 'assets/[name]-[hash][extname]',
        },
      },
    },
    server: {
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true,
        },
      },
    },
    test: {
      environment: 'happy-dom',
      setupFiles: './tests/setup.ts',
      include: ['src/**/*.test.ts'],
      clearMocks: true,
    },
  }
})
