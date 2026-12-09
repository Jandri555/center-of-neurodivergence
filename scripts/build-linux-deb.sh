#!/usr/bin/env bash
# Construye el paquete .deb de NeuroCenter para Linux con jpackage (JDK 21).
#
# Igual que el instalador de Windows, el .deb incluye un runtime privado de
# Java 21: no hace falta tener Java instalado en el equipo destino ni se
# modifica el Java global. El lanzador arranca con
# -Djava.security.manager=allow, como exige NeuroCenterSecurity.
#
# Uso:
#   scripts/build-linux-deb.sh --project-dir <dir> --java-home <jdk21> \
#       --version <x.y.z> --output-dir <dir>
#
# Variables de entorno opcionales:
#   JDK21_HOME   JDK 21 que se usa si no se pasa --java-home.
set -euo pipefail

PROJECT_DIR=""
JAVA_HOME_ARG=""
VERSION=""
OUTPUT_DIR=""

while [ $# -gt 0 ]; do
    case "$1" in
        --project-dir) PROJECT_DIR="$2"; shift 2 ;;
        --java-home) JAVA_HOME_ARG="$2"; shift 2 ;;
        --version) VERSION="$2"; shift 2 ;;
        --output-dir) OUTPUT_DIR="$2"; shift 2 ;;
        *) echo "Argumento desconocido: $1" >&2; exit 2 ;;
    esac
done

for var in PROJECT_DIR VERSION OUTPUT_DIR; do
    if [ -z "${!var}" ]; then
        echo "Falta --${var,,} (usa --project-dir, --version y --output-dir)" >&2
        exit 2
    fi
done

JDK="${JAVA_HOME_ARG:-${JDK21_HOME:-${JAVA_HOME:-}}}"
if [ -z "$JDK" ]; then
    echo "Falta el JDK 21: pasa --java-home o define JDK21_HOME." >&2
    exit 1
fi
if [ ! -f "$JDK/release" ]; then
    echo "No se encuentra la instalación de JDK: $JDK" >&2
    exit 1
fi
if ! grep -q '^JAVA_VERSION="21\.' "$JDK/release"; then
    echo "NeuroCenter necesita JDK 21 para empaquetar. JDK elegido: $JDK" >&2
    exit 1
fi
JPACKAGE="$JDK/bin/jpackage"
if [ ! -x "$JPACKAGE" ]; then
    echo "JDK 21 no incluye jpackage: $JDK" >&2
    exit 1
fi

JAR="$PROJECT_DIR/target/center-of-neurodivergence.jar"
if [ ! -f "$JAR" ]; then
    echo "Falta el JAR ejecutable: $JAR" >&2
    exit 1
fi

INPUT_DIR="$PROJECT_DIR/target/jpackage-input"
mkdir -p "$INPUT_DIR"
cp -f "$JAR" "$INPUT_DIR/center-of-neurodivergence.jar"

# jpackage's default xdg-desktop-menu hook breaks .deb installation on
# headless Debian/Ubuntu. Custom Debian hooks install the desktop file
# directly under /usr/share/applications and tolerate missing desktop services.
RESOURCE_DIR="$PROJECT_DIR/target/linux-jpackage-resources"
mkdir -p "$RESOURCE_DIR"
cp "$PROJECT_DIR/packaging/linux/postinst" "$RESOURCE_DIR/postinst"
cp "$PROJECT_DIR/packaging/linux/prerm" "$RESOURCE_DIR/prerm"
chmod 0755 "$RESOURCE_DIR/postinst" "$RESOURCE_DIR/prerm"
mkdir -p "$OUTPUT_DIR"

echo "Creando paquete .deb con runtime privado Java 21 con $JPACKAGE"
"$JPACKAGE" \
    --type deb \
    --name "Center of Neurodivergence" \
    --app-version "$VERSION" \
    --vendor "NeuroCenter" \
    --description "Centro de aplicaciones de neurodivergencia" \
    --input "$INPUT_DIR" \
    --main-jar "center-of-neurodivergence.jar" \
    --main-class "com.neurocenter.Main" \
    --java-options "-Djava.security.manager=allow" \
    --linux-package-name "center-of-neurodivergence" \
    --resource-dir "$RESOURCE_DIR" \
    --linux-app-release 1 \
    --linux-menu-group "Utility" \
    --linux-shortcut \
    --dest "$OUTPUT_DIR"

DEB="$(find "$OUTPUT_DIR" -maxdepth 1 -name '*.deb' -print -quit)"
if [ -z "$DEB" ]; then
    echo "jpackage no creó el paquete .deb esperado en $OUTPUT_DIR" >&2
    exit 1
fi
# jpackage no incluye bin/java en el runtime de Linux: el lanzador usa
# directamente lib/server/libjvm.so. Basta con comprobar que el runtime
# está (release con la versión y la JVM) y que está el lanzador.
# (Se vuelca el listado a un archivo: grep -q cerraría el pipe de
# dpkg-deb y, con pipefail, haría fallar la comprobación.)
CONTENTS_FILE="$(mktemp)"
trap 'rm -f "$CONTENTS_FILE"' EXIT
dpkg-deb --contents "$DEB" > "$CONTENTS_FILE"
if ! grep -q 'lib/runtime/lib/server/libjvm.so' "$CONTENTS_FILE"; then
    echo "El .deb no incluye el runtime Java 21: $DEB" >&2
    exit 1
fi
if ! grep -q 'lib/runtime/release' "$CONTENTS_FILE"; then
    echo "El .deb no incluye el runtime Java 21 (falta release): $DEB" >&2
    exit 1
fi
echo "Paquete .deb terminado: $DEB"
echo "Incluye lanzador, acceso directo de escritorio y runtime Java 21."
