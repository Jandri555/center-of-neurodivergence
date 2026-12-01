# Aplicaciones NeuroCenter .ncapp

El formato .ncapp es un JAR de Java 21 con el manifiesto de NeuroCenter.
El mismo paquete contiene la lógica compartida, una interfaz Swing para escritorio
y una clase móvil Java 21 que devuelve JSON declarativo.

## Manifiesto

~~~text
Manifest-Version: 1.0
NeuroCenter-App-Id: com.neurocenter.demo
NeuroCenter-App-Desktop: true
NeuroCenter-App-Mobile: true
NeuroCenter-Mobile-Class: com.neurocenter.demo.DemoMobile
NeuroCenter-App-Permissions: agenda.read,agenda.write
Implementation-Title: Ejemplo Java 21
~~~

En escritorio, META-INF/services/com.neurocenter.api.NeuroApp
debe contener el nombre de la clase implementadora de NeuroApp.

## Interfaz Android Java 21

El constructor público sin argumentos de NeuroCenter-Mobile-Class debe
implementar dos métodos públicos:

~~~java
String renderJson();
String onAction(String actionId);
~~~

Ambos devuelven un JSON declarativo, por ejemplo:

~~~json
{"title":"Demo","text":"Hola desde Java 21","actions":[{"id":"sumar","label":"Sumar uno"}]}
~~~

El host dibuja el título, texto y hasta 12 botones con controles Android.
Cada botón invoca onAction(id) y reemplaza la pantalla con el JSON devuelto.
Una app multidioma puede declarar claves de su propio catálogo:
 
~~~json
{"titleKey":"screen.title","textKey":"screen.help","actions":[
 {"id":"start","labelKey":"button.start","label":"Start"}
]}
~~~

NeuroCenter busca esas claves en `lang/XX_YY.lang` dentro del paquete
`.ncapp`. Los campos `title`, `text` y `label` son el texto de reserva
si falta una clave. La selección viene del idioma global de Android;
no es necesario un selector interno de la aplicación.
No se ejecuta código de interfaz dentro del proceso principal de NeuroCenter.

El ejemplo completo está en examples/ncapp-demo y es un único archivo para
ambas plataformas; Maven CI publica neurocenter-example-ncapp.

## Idioma global de las aplicaciones

En escritorio, las apps multidioma deben utilizar el idioma del selector
**Ajustes generales → Idioma**, consultándolo con `AppContext`:

```java
String code = context.languageCode();   // ES_ES, EN_US, GL_ES, EO_EO...
String label = context.translate("button.connect");
```

Si una `.ncapp` contiene `lang/ES_ES.lang`, `lang/GL_ES.lang`, etc.,
NeuroCenter carga las traducciones propias del paquete; el mismo selector
controla el idioma de la aplicación y del centro. La app puede definir
`app.name` y `app.description` para traducir su tarjeta de Inicio.
También admite sobrescrituras externas en
`%APPDATA%\\CenterOfNeurodivergence\\data\\<id-de-app>\\lang\\`.

Las implementaciones Android con `NeuroMobileContext` reciben
`context.languageCode()` y `context.uiLocale()`. Las apps Java 21
**aisladas** (que implementan `renderJson`) pueden preguntar al anfitrión
su idioma mediante:

~~~json
{"hostRequest":{"capability":"ui.language","operation":"get"}}
~~~

Esto devuelve desde `onHostResponse("ui.language", responseJson)`:

~~~json
{"ok":true,"languageCode":"GL_ES","languageTag":"gl-ES"}
~~~

La consulta es pública y **no exige ningún permiso** en el manifiesto.
La app aislada selecciona después sus propios textos en función del
código, sin acceso a preferencias ni archivos privados del anfitrión.
Android incluye un selector manual de idioma en **⚙ → Idioma y ajustes**
y cuatro idiomas integrados, con esperanto como reserva. Las aplicaciones
pueden emplear archivos `.lang` propios en la misma `.ncapp`.

## Compilación

Con JDK 21 y el proyecto principal compilado (mvn clean package):

~~~sh
mkdir -p target/ncapp-example-classes
javac --release 21 -cp target/center-of-neurodivergence.jar -d target/ncapp-example-classes examples/ncapp-demo/src/main/java/com/neurocenter/demo/*.java
jar --create --file target/neurocenter-demo.ncapp --manifest examples/ncapp-demo/MANIFEST.MF -C target/ncapp-example-classes . -C examples/ncapp-demo META-INF
~~~

En Windows, el instalador EXE asocia .ncapp con NeuroCenter. Hacer doble
clic muestra la confirmación de instalación, incluso si la ventana ya estaba abierta.
En Android se puede instalar desde el gestor de archivos o desde el menú de aplicaciones.

## Seguridad y estado

El motor Android ejecuta la clase móvil en un UID aislado mediante
descriptores Binder verificados. El puente de Agenda es experimental y solo
puede usarlo un plugin Agenda Bridge registrado; otras capacidades aún no
tienen puente. Conceder un permiso nunca instala el proveedor de una API.

El arranque de HotSpot 21 desde un proceso ART aislado y el uso de descriptores
/proc/self/fd están implementados, pero requieren prueba en dispositivo
y pruebas de ataques. Si falla, NO se debe desactivar el aislamiento ni cargar
el Java externo en la aplicación principal para hacerlo funcionar.

Android 10 es el mínimo (API 29); actualmente solo ARM64.

## Permisos y servicios del host (API experimental)

Las aplicaciones deben declarar todas las capacidades que pretendan solicitar
en `NeuroCenter-App-Permissions`, una lista de identificadores separados por
comas. Un atributo ausente significa **cero permisos**. Un valor no declarado
no puede solicitarse ni concederse desde el gestor. Los permisos declarados
son el máximo posible, nunca autorizaciones automáticas.

En escritorio, la app llama a `AppContext.requestPermission("network.connect")`
al necesitarlo y `hasPermission(id)` para comprobar una autorización actual.
En Android, una interfaz puede devolver una petición al host en lugar de una pantalla:

~~~json
{"hostRequest":{"capability":"agenda.read","operation":"list"}}
~~~

NeuroCenter comprueba el permiso declarado y muestra, cuando procede,
un cuadro con **Permitir, Denegar, Permitir siempre y Denegar siempre**,
identificando la aplicación y el permiso solicitado. «Permitir» y «Denegar»
son decisiones para la solicitud actual de Android; las opciones «siempre»
son persistentes y están asociadas al identificador y SHA-256 del archivo.

El proceso principal verifica después el permiso actual de ese
paquete (identificador y SHA-256). Para acceder a Agenda exige ADEMÁS que
un plugin Agenda Bridge de confianza esté instalado y habilitado y haya
registrado su servicio. La concesión del permiso por sí sola NO da acceso.
La Agenda integrada funciona directamente, sin permisos adicionales.
El núcleo nunca lee ni escribe AgendaStore en nombre de las apps externas.
Después la app Java 21 recibe:

~~~java
String onHostResponse(String capability, String responseJson);
~~~

La respuesta contiene ok:true y los datos, o bien ok:false y error.
El contrato del plugin admite agenda.read/list y agenda.write/addTask
(campos title, date en formato dd/MM/aaaa, time en HH:mm y notes opcionales).
Revocar el permiso en el gestor bloquea las siguientes operaciones.
Las demás capacidades todavía no tienen puente móvil. El proceso
aislado no puede acceder a AgendaStore por su cuenta.

## Estado del soporte .ncp en Android

El punto de extensión `AndroidPluginServices.AgendaBridge` existe y por defecto
no tiene implementación registrada. **El cargador/instalador de plugins .ncp
para Android todavía no está implementado.** Hasta incorporarlo, los accesos
externos a la Agenda se deniegan aunque la app tenga el permiso concedido.
El mismo requisito se comprueba para APK externas que usen el puente Binder.
Los plugins de escritorio son independientes y no se cargan en Android.

## Instalación y actualización de aplicaciones en Android

Desde Android 1.6.21 el gestor **Instalar o actualizar** reconoce las apps
por `NeuroCenter-App-Id`, independientemente del nombre del fichero.
El paquete se lee y valida en un directorio temporal, se muestra su ID,
nombre, versión instalada y nueva y los permisos añadidos, y solo al
confirmar se activa mediante un cambio de archivo atómico. No hay que
desinstalar la app ni reiniciar NeuroCenter.

Si la versión anterior tiene una sesión Java aislada abierta, se cierra
únicamente la sesión de esa app antes del cambio. Otras apps y la Agenda
integrada permanecen activas. Se conservan los datos privados de la app
(`NeuroCenter-App-Id` permanece igual).

**Permisos:** los permisos Android de cada .ncapp se vinculan al SHA-256 exacto
del paquete. Una actualización cambia la huella; por seguridad **no hereda
permisos** y debe solicitarlos de nuevo según su manifiesto. Si falla la
validación o el intercambio atómico, permanece el paquete anterior.
No se aceptan paquetes móviles no compatibles ni .ncapp sin manifiesto.

## Desinstalación sin reiniciar (Android 1.6.22)

La desinstalación de una `.ncapp` es inmediata: si tiene una sesión Java
abierta, NeuroCenter cierra **solo esa sesión** y libera el proceso aislado.
Después elimina el paquete y revoca las autorizaciones vinculadas a su
huella. El resto de aplicaciones y la Agenda integrada continúan
funcionando. No es necesario reiniciar NeuroCenter. La carpeta privada de
datos no se borra automáticamente.
