# Bionic PDF en Neurocenter Android (1.8.0)

El lector **Bionic PDF** es una aplicación integrada, identificada como `pdf-reader`
en ambas plataformas. Se abre desde Inicio, desde el menú de aplicaciones abiertas,
desde su acceso directo de Android, o directamente desde el explorador
mediante «Abrir con Neurocenter» sobre archivos `.pdf`.

## Funciones

- **Lectura Bionic**: extrae el texto del PDF y recompone párrafos. Refuerza en
  negrita los prefijos de cada palabra. Soporta texto seleccionable, fuentes
  SansSerif, Serif y Monospace, tamaño de letra, espaciado, intensidad (1–5),
  ancho de columna y cinco fondos de lectura.
- **Original**: renderiza el PDF con su tipografía, gráficos y maquetación
  originales. La renderización se hace a resolución superior al tamaño visual
  para conservar la nitidez al reducir.
- **Original + Bionic**: mantiene el raster original y refuerza el comienzo
  de las palabras utilizando las posiciones de los glifos extraídos por PDFBox.
  La versión Android refuerza los píxeles de los glifos en lugar de modificar
  sus contornos vectoriales como el renderizador de escritorio.
  Las fuentes, escaneos y páginas giradas pueden no admitir ese refuerzo
  en todos los documentos; el original sigue siendo visible.

La barra de navegación permite cambiar de página, ir a un número de página
y hacer zoom del 40 % al 300 % en las vistas originales. Los ajustes y la
última página consultada por documento se recuerdan, **sin reabrir
automáticamente el último archivo**, igual que en escritorio.

El PDF no necesita permiso de almacenamiento: se selecciona con el selector de
documentos de Android o con un intent `ACTION_VIEW` / `ACTION_SEND` con
`content://`. El contenido se copia temporalmente a caché privada y se
elimina cuando se cierra el lector; no se guarda una copia permanente.

## Implementación

- `android.graphics.pdf.PdfRenderer`: dibuja páginas originales en mapas de
  bits de alta resolución.
- `com.tom-roush:pdfbox-android:2.0.27.0`: extrae texto y posiciones de glifos
  para los dos modos Bionic desde Android 10 (API 29).
- `MobilePdfReader`: estado de la sesión, operaciones en hilo de trabajo,
  navegación, estilos y preferencias privadas.
- `MobilePdfText`: reconstrucción de párrafos equivalente a
  `BionicText` de Windows, negrita por prefijos y refuerzo de texto sobre
  la página original.

Los PDFs con solo imágenes se muestran en **Original**; para usar Bionic
necesitarían OCR, que esta versión no incorpora. Los PDF cifrados que el
renderizador no pueda abrir muestran un error. Se limita la importación a
150 MiB, el bitmap por página a ~11 millones de píxeles, y las peticiones
obsoletas de renderizado se descartan.
