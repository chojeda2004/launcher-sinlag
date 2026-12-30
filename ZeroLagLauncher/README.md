# ZeroLag Launcher (Android — Kotlin Nativo)

Launcher minimalista y ultraligero diseñado específicamente para teléfonos con recursos ajustados (como el **ZTE Blade V60**), enfocado en **fluidez real**, **compatibilidad 100% con aplicaciones de banca móvil** (BCP, Yape, BBVA, Interbank, Scotiabank, etc.), **control de volumen de alta precisión** y **pantalla dividida segura**.

## Por qué las apps de banca móvil NO lo bloquean

1. **Sin `SYSTEM_ALERT_WINDOW`**: cero ventanas o burbujas flotantes (evita bloqueos anti-tapjacking).
2. **Sin `BIND_ACCESSIBILITY_SERVICE`**: no utiliza Servicio de Accesibilidad (la causa principal de bloqueos bancarios).
3. **Sin `INTERNET`**: 100% offline, sin anuncios ni telemetría.
4. **Sin `QUERY_ALL_PACKAGES`**: usa `<queries>` declarativo solo para apps con `CATEGORY_LAUNCHER`.

## Cómo compilar el APK en la nube con GitHub Actions

1. Crea un repositorio nuevo en GitHub (público o privado).
2. Sube todos los archivos de esta carpeta (incluyendo `.github/workflows/build-apk.yml`).
3. Ve a la pestaña **Actions** en tu repositorio de GitHub.
4. El flujo **Compilar ZeroLag Launcher APK** se ejecutará automáticamente (o pulsa *Run workflow*).
5. Al terminar (~2 minutos), descarga el artefacto **`ZeroLagLauncher-APK`** e instala `app-debug.apk` en tu ZTE Blade V60.

## Recomendación extra para tu ZTE Blade V60

Desde la pestaña **Turbo** dentro del launcher, abre **Opciones de Desarrollador** y cambia estas tres opciones a **`0.5x`** o **`Desactivada`**:
- Escala de animación de ventana
- Escala de animación de transición
- Escala de duración de animador
