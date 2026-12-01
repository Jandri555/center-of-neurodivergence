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

## Idioma global para aplicaciones (.ncapp)

El selector **Ajustes generales → Idioma** también determina el idioma
que recibe cada aplicación integrada o externa compatible. No se guarda
ni se necesita un selector independiente por aplicación.

El host proporciona la información mediante `NeuroAppContext`
(y, en escritorio, `AppContext`):

```java
String code = context.languageCode(); // p. ej., "GL_ES", "EO_EO"
Locale locale = context.uiLocale();    // para meses, fechas y números
String title = context.translate("screen.title");
String result = context.translate("tasks.pending", pendingCount); // {0}
```

Las aplicaciones multidioma pueden incluir sus **propias** traducciones
UTF-8 dentro de su paquete `.ncapp`. Las claves pertenecen a cada app,
no deben añadirse al archivo de idiomas del centro:

```text
mi-aplicacion.ncapp
  META-INF/MANIFEST.MF
  lang/EO_EO.lang
  lang/ES_ES.lang
  lang/EN_US.lang
  lang/GL_ES.lang
  ...clases de la app...
```

Ejemplo de `lang/GL_ES.lang` de la app:

```properties
screen.title=As miñas tarefas
tasks.pending=Quedan {0} tarefas
```

Cuando se abra la app, `context.translate("screen.title")` devolverá
el texto del idioma **global** seleccionado por Neurocenter. Para las
apps integradas, `translate` reutiliza las traducciones del propio centro.

En escritorio también se admiten traducciones de usuario sin modificar
el archivo `.ncapp`:

```text
%APPDATA%\CenterOfNeurodivergence\data\<id-de-app>\lang\GL_ES.lang
```

La prioridad es: esperanto de la app como reserva; inglés de la app si
no incluye esperanto; traducción del idioma seleccionado (primero idioma
base y después variante regional); finalmente, posibles sobrescrituras
externas específicas de esa app. Si una clave no existe, se devuelve
la clave original para que la ausencia sea visible, sin inventar texto.

**Las apps que no implementen varios idiomas seguirán funcionando** con
sus textos originales. Para adoptar el idioma global, sus autores deben
usar `context.translate(...)` o `context.languageCode()` al dibujar la
interfaz; Neurocenter no puede traducir automáticamente textos que las
apps hayan escrito directamente en su código.

El cambio de idioma requiere reiniciar Neurocenter, igual que antes,
para que se reconstruyan correctamente las ventanas de las apps.

### Compatibilidad de Android

`NeuroMobileContext` publica también `uiLocale()` y `languageCode()`
para implementaciones móviles con contexto. Para las aplicaciones Java 21
que se ejecutan en el proceso aislado y devuelven JSON declarativo, el
anfitrión permite consultar su idioma actual con una petición pública:

```json
{"hostRequest":{"capability":"ui.language","operation":"get"}}
```

La respuesta de `onHostResponse("ui.language", ...)` contiene los campos
`languageCode` (por ejemplo `GL_ES`) y `languageTag` (por ejemplo
`gl-ES`). **No requiere permiso ni declaración en el manifiesto**, puesto
que es información de presentación, no acceso a datos privados.

El selector manual de idiomas del centro **todavía es una función de
escritorio**: en Android se obtiene por ahora el idioma de visualización
del sistema, o una preferencia global del anfitrión si está definida.
La localización completa de la interfaz del APK y su selector manual
siguen pendientes. El cargador de archivos `.lang` descrito arriba es
el de escritorio.

---

**Ámbito actual:** este cargador corresponde al NeuroCenter de escritorio,
cuyo ejecutable incorpora el JAR. Android usa un APK y no puede acceder
al AppData de Windows.
