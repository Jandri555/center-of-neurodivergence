# Idiomas de NeuroCenter (escritorio)

## Ubicaciones

Las traducciones integradas se incluyen en el JAR dentro de `lang/`:

- `lang/EO_EO.lang` — esperanto (idioma de reserva)
- `lang/GL_ES.lang` — gallego (Galicia)
- `lang/ES_ES.lang` — español (España)
- `lang/EN_US.lang` — inglés (Estados Unidos)

Para personalizarlas o añadir otro idioma, coloca el archivo correspondiente
en la carpeta de datos del usuario de **Windows**:

```text
%APPDATA%\CenterOfNeurodivergence\lang\
    EO_EO.lang   (opcional: sobreescribe el esperanto y el idioma de reserva)
    GL_ES.lang   (opcional: sobreescribe textos gallegos)
    ES_ES.lang   (opcional: sobreescribe textos españoles)
    EN_US.lang   (opcional: sobreescribe textos ingleses)
    FR_FR.lang   (ejemplo: idioma adicional)
```

El directorio se crea automáticamente al arrancar NeuroCenter. Por defecto
se usa el idioma de visualización configurado en Windows (`es_ES`,
`en_US`, `gl_ES`, `eo`, `fr_FR`...). También puedes elegir
**Ajustes generales → Idioma** y seleccionar «Automático (idioma del sistema)»
o un idioma concreto, incluidos los idiomas externos. La selección se guarda
en `settings.properties` y se aplica tras reiniciar NeuroCenter. No hace
falta recompilar el programa.

## Formato .lang

Los archivos son archivos de propiedades `clave=valor` en **UTF-8**.
Puedes copiar `EO_EO.lang` del JAR como plantilla, renombrarlo y traducir
sus valores. Conserva las claves originales y modifica únicamente los valores:

```properties
# FR_FR.lang
window.001=Ouvrir
window.002=Quitter
window.025=Démarrer Neurocenter avec Windows
agenda.001=Calendrier
pdf.001=Clair
```

Para insertar una nueva línea dentro de un texto, utiliza `\n`. Para
escribir una barra invertida literal, utiliza `\\`.

## Prioridades y fallback

1. Traducciones integradas de `EO_EO.lang` como reserva universal.
2. Traducciones externas de `EO_EO.lang`, si existen (también alteran la reserva).
3. Traducción integrada del idioma del sistema si existe.
4. Traducción externa del idioma base, por ejemplo `EN_US.lang` para
   un sistema `en_GB`.
5. Traducción externa de la configuración exacta, por ejemplo
   `EN_GB.lang`, si está presente.

Un archivo externo puede definir únicamente las claves que quieras
cambiar. El resto se recuperan del idioma integrado o, en última
instancia, del esperanto. Si el idioma del sistema todavía no dispone
de traducciones y no existe archivo externo, se utiliza esperanto.
Para Esperanto se admite también una configuración regional sin país (`eo`);
el archivo integrado correspondiente es `EO_EO.lang`. Para gallego se
reconocen `gl` y `gl_ES`, mediante `GL_ES.lang`.

Si seleccionas **Esperanto**, al mantener el cursor **cinco segundos sin
pulsar** sobre un botón de la interfaz, NeuroCenter muestra una explicación
con su **traducción al inglés encima del botón**. Se cierra al quitar el
cursor o pulsar el botón. El texto se obtiene del archivo `EN_US.lang`,
incluidas sus personalizaciones en AppData.

Los idiomas y cambios en archivos `.lang` se cargan al **reiniciar
NeuroCenter**. Ni los IDs de las apps, ni los manifiestos, ni las fechas
guardadas para la sincronización se traducen.

**Ámbito actual:** este cargador corresponde al NeuroCenter de escritorio,
cuyo ejecutable incorpora el JAR. Android usa un APK y no puede acceder
al AppData de Windows.
