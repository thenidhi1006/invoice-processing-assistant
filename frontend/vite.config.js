import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const backendUrl = loadEnv(mode, '.', 'VITE_').VITE_BACKEND_URL || 'http://localhost:7070'
  return {
    plugins: [react()],
    server: {
      host: '0.0.0.0',
      proxy: { '/api': backendUrl, '/uploads': backendUrl },
    },
  }
})
