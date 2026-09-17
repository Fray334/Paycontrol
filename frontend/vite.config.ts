import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import obfuscator from 'vite-plugin-javascript-obfuscator';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_');
  const esProduccion = mode === 'production';

  return {
    plugins: [
      react(),
      // El informe de seguridad pide "ofuscar y minimizar el codigo del cliente para
      // dificultar la ingenieria inversa". Solo en produccion: ofuscar en desarrollo
      // haria ilegibles los errores sin aportar nada.
      //
      // Conviene ser honesto sobre su alcance: la ofuscacion eleva el coste de leer el
      // bundle, no lo impide. La proteccion real es que aqui no hay nada que proteger:
      // ningun endpoint de Microsoft, ningun token, ninguna regla de negocio que el
      // servidor no vuelva a comprobar.
      esProduccion &&
        obfuscator({
          options: {
            compact: true,
            // Desactivado a proposito, y no por gusto: `controlFlowFlattening` reescribe las
            // llamadas a traves de un objeto despachador (`{n:function(A,B){return A(B)}}`) y
            // al hacerlo convierte una llamada OPCIONAL en una incondicional. `detalleDe?.(r)`
            // acababa ejecutando `undefined(r)` y tumbaba el formulario de solicitud, pero solo
            // en el bundle de produccion: en `npm run dev` no se ofusca y todo parecia correcto.
            //
            // Las demas opciones se conservan. El renombrado y el array de cadenas siguen
            // cubriendo la recomendacion del informe de seguridad —el bundle sigue sin ser
            // legible— y ninguna de ellas altera la semantica del programa, que es justo lo que
            // esta transformacion si hacia.
            controlFlowFlattening: false,
            deadCodeInjection: false,
            debugProtection: false,
            identifierNamesGenerator: 'hexadecimal',
            numbersToExpressions: true,
            simplify: true,
            splitStrings: true,
            splitStringsChunkLength: 8,
            stringArray: true,
            stringArrayEncoding: ['base64'],
            stringArrayThreshold: 0.75,
            transformObjectKeys: true,
            unicodeEscapeSequence: false,
          },
          // El SDK de Firebase ya viene minificado y ofuscarlo de nuevo lo ralentiza sin
          // ganancia alguna.
          exclude: [/node_modules/],
        }),
    ].filter(Boolean),

    server: {
      port: 5173,
      strictPort: true,
      proxy: {
        // En desarrollo el navegador habla con Vite y este reenvia al backend, de modo
        // que no hay peticiones entre origenes distintos y CORS no interfiere.
        '/api': {
          target: env.VITE_API_URL || 'http://localhost:8080',
          changeOrigin: true,
        },
      },
    },

    build: {
      outDir: 'dist',
      sourcemap: false, // Un sourcemap publicado anula la ofuscacion.
      target: 'es2022',
      rollupOptions: {
        output: {
          manualChunks: {
            firebase: ['firebase/app', 'firebase/auth'],
            react: ['react', 'react-dom', 'react-router-dom'],
          },
        },
      },
    },
  };
});
