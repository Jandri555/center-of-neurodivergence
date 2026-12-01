# Idiomas de NeuroCenter (escritorio y Android)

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

### Android: cuatro idiomas integrados y selector global

El APK incorpora los mismos archivos `lang/ES_ES.lang`, `EN_US.lang`,
`GL_ES.lang` y `EO_EO.lang` que el escritorio. Añade traducciones de
la interfaz Android desde `mobile-lang/XX_YY.lang`. Los cuatro catálogos
se validan durante la compilación.

En la barra superior del APK, pulsa **⚙ → Idioma y ajustes**. Elige:

- **Automático (idioma del sistema)**, o cualquiera de los cuatro idiomas
  integrados: español, inglés, gallego o esperanto.
- Un idioma adicional importado con **Importar idioma (.lang)** desde
  el selector de archivos de Android.

El selector se aplica globalmente a Inicio, Agenda, permisos, avisos,
Bluetooth, tarjetas y vistas multidioma de apps. Se guarda en las
preferencias del anfitrión y la pantalla se reconstruye al cambiarlo,
**sin reiniciar Android**. Si no está disponible el idioma solicitado,
se utiliza esperanto.

Los archivos importados se guardan en la carpeta privada del APK:
`files/lang/XX_YY.lang` (no usan el AppData de Windows). Para traducir
una interfaz móvil específica puedes definir claves `mobile.*` y
`android.*`, además de las claves comunes del centro. Los archivos
externos también pueden sobrescribir traducciones integradas.

**Aplicaciones multidioma Android:** `NeuroMobileContext` comparte
`uiLocale()` y `languageCode()`. Las `.ncapp` ejecutadas en HotSpot
aislado pueden consultar sin permisos:

```json
{"hostRequest":{"capability":"ui.language","operation":"get"}}
```

La respuesta de `onHostResponse("ui.language", ...)` incluye
`languageCode` (`GL_ES`) y `languageTag` (`gl-ES`).
Las aplicaciones **APK nativas** compatibles pueden consultar esas mismas
propiedades mediante el puente Binder `INeuroCenterBridge` usando
`getUiLanguageCode()` y `getUiLanguageTag()`, también sin permiso especial.
El anfitrión sigue verificando la identidad y firma de la aplicación.

El anfitrión también
puede traducir directamente los campos `titleKey`, `textKey` y
`labelKey` de la interfaz JSON con los archivos `lang/XX_YY.lang`
**propios de cada .ncapp**, sin dar acceso al proceso aislado a los
archivos privados del anfitrión.

La función del escritorio que muestra el inglés al mantener el cursor
cinco segundos sobre un botón en esperanto no se ha trasladado a los
controles táctiles de Android.

---

**Ámbito de los directorios:** Windows utiliza AppData; Android usa su
almacenamiento privado y permite importar archivos `.lang` desde la
interfaz. Los ajustes se guardan por separado en cada dispositivo.
