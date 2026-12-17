# ApexDrive v2.0 — Premium Cockpit + GPS Offline México (32 Estados) + Diagnóstico OBD-II

### [⬇️ Descargar APK Directo — `ApexDrive-v2.0.0-CarLauncher-OBD.apk` (7.9 MB)](https://github.com/kevinmadero288-pixel/ApexDrive-CarLauncher-OBD/raw/main/dist/ApexDrive-v2.0.0-CarLauncher-OBD.apk)

Launcher automotriz Android **100% XML Views + Custom Canvas Views + ViewBinding** (cero Jetpack Compose) y plataforma de diagnóstico OBD-II **100% Offline-First**, diseñado para **Head Units automotrices chinas** (`FYT / UIS7862`, `Topway TS10 / TS18`, `Allwinner T3 / T5`, `MTK`, `Rockchip`) con presupuesto estricto de memoria (`≤ 95 MB PSS` en Modo Rendimiento para estéreos de 2 GB RAM).

## Novedades v2.0 Premium Cockpit

1. **Cabina Dual Intercambiable (`Vista: MAPA ⇄ Vista: SPORT`):**
   - **Modo `MAP_PROTAGONIST` (Estilo Tesla / BMW iDrive):** Mapa GPS fluido integrado en cabina con filtro nocturno grafito `#0B0E14`, velocímetro dual superpuesto (prioriza ECU OBD-II y usa GPS satelital como respaldo) y acceso rápido a búsqueda en México.
   - **Modo `SPORT_GAUGES` (Estilo Porsche PCM):** Instrumentos circulares de 270° acelerados por hardware (`PremiumArcGaugeView` a 60 FPS, cero allocs en `onDraw`) para Velocidad y Tacómetro RPM con zona roja.
2. **Navegador GPS Fluido + Descarga Offline de los 32 Estados de México:**
   - Catálogo geográfico completo de las **32 entidades federativas de México** (`MexicoStatesCatalog`) con descarga regional selectiva a SQLite (`MexicoOfflineMapManager` en `filesDir/osmdroid`) y buscador local sin internet de ciudades mexicanas.
3. **Descarga Automática de Portadas Musicales (`AlbumArtResolver`):**
   - Captura carátulas locales de `MediaMetadata` o, cuando detecta conexión a Internet al escuchar Spotify / YouTube Music / Bluetooth AVRCP, descarga automáticamente la portada oficial en alta resolución y la guarda en caché local para uso offline futuro.
4. **Catálogo DTC México Ampliado + Decodificador Universal SAE J2012:**
   - **70 fichas mecánicas profundas** redactadas en español de México en Room + decodificación universal SAE J2012 para los +11,000 códigos OBD-II (`P`, `C`, `B`, `U`).

## Compilación y Pruebas

```bash
./gradlew assembleDebug
./gradlew :feature-obd:testDebugUnitTest :feature-dtc:testDebugUnitTest :feature-optimizer:testDebugUnitTest :feature-launcher:testDebugUnitTest :core-system:testDebugUnitTest
```

APK resultante: `app/build/outputs/apk/debug/app-debug.apk`
