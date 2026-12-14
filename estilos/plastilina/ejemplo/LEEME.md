# Germinación · ejemplo de plastilina
Prueba de 8 s en 1080 × 1920. Las formas, el grano mate, las luces y el sonido se generan por código. No hay imágenes, fuentes tipográficas, pistas de audio externas ni claves.

Requisitos: Node 22 o superior, Python 3, FFmpeg y Chromium/Chrome Headless Shell. Instala las dependencias declaradas con `npm ci`. Después, desde esta carpeta:

```bash
CHROME_BIN=/ruta/absoluta/a/chrome-headless-shell bash renderizar.sh
```

El MP4 y los cuadros temporales no son entradas del ejemplo ni se guardan en el repositorio. Las versiones de las dependencias están fijadas en `package-lock.json`.
