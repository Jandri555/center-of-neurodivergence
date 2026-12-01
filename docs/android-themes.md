# Temas .tme en NeuroCenter Android

El motor Android usa el **mismo formato .tme que la edición de Windows**: un ZIP
con un archivo \`theme.json\` en la raíz y los recursos en \`resources/\`.

## Compatibilidad

Los temas integrados **Claro** y **Oscuro** funcionan en ambas plataformas.
Los temas externos deben declarar expresamente el soporte móvil:

\`\`\`json
{
  "id": "mi-tema",
  "name": "Mi tema",
  "author": "Autor",
  "version": "1.0",
  "base": "dark",
  "compatibility": { "desktop": true, "mobile": true },
  "colors": {
    "background": "#080808",
    "surface": "#161616",
    "foreground": "#F4F4F4",
    "text": "#F4F4F4",
    "primary": "#6BD5E4",
    "button": "#2B2B2B",
    "buttonText": "#F4F4F4",
    "titleBar": "#090909"
  },
  "background": {
    "image": "resources/fondo.png",
    "darkening": 30,
    "transparency": 20
  },
  "centerIcon": "resources/neurocenter.png",
  "appIcons": {
    "agenda": "resources/agenda.png",
    "com.neurocenter.devtestkit": "resources/devtest.png"
  }
}
\`\`\`

En Android, abre **Ajustes → Temas** para elegir, instalar o desinstalar un tema.
Los cambios se aplican sin reinstalar NeuroCenter. La preferencia persiste entre
ejecuciones y no afecta a los datos ni permisos de las aplicaciones instaladas.

## Colores y recursos

Las claves siguen el esquema de Windows. Android interpreta los colores de
fondo, superficie, primer plano, acento, botones, bordes y barra superior; otras
claves destinadas exclusivamente a FlatLaf son ignoradas. El fondo se dibuja
centrado y recortado sin deformarse, con porcentajes de oscurecimiento y
transparencia de 0 a 100. Las imágenes de fondo e icono central deben ser PNG;
los iconos de apps pueden ser imágenes reconocidas por el decodificador Android.

**Iconos:** \`centerIcon\` afecta al identificador visual dentro de NeuroCenter;
\`appIcons\` se usa para las tarjetas y los accesos directos que publica
NeuroCenter. Android no permite sustituir arbitrariamente el icono principal de
un APK ya instalado con un PNG proporcionado por un tema, por lo que dicho
icono del lanzador no cambia.

## Seguridad

Un .tme es **solo un paquete de datos**, sin ejecución de código ni permisos.
Android valida las rutas y rechaza rutas externas/duplicadas, limita la
importación a 20 MiB y 200 entradas, comprueba los recursos gráficos y rechaza
temas que no declaran \`compatibility.mobile: true\`. El selector no permite
eliminar temas integrados. Si el tema seleccionado se borra o se daña, se
recupera el tema Oscuro de forma segura.
