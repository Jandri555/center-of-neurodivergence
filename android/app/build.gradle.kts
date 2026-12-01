import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    // Paquete raíz de la aplicación Android. Las pantallas siguen organizadas
    // en subpaquetes funcionales, por ejemplo com.neurocenter.apps.agenda.
    namespace = "com.neurocenter"
    compileSdk = 36

    // Clave de depuración estable para que los APK de CI puedan actualizarse
    // entre ejecuciones. Es una clave DEBUG pública; nunca usarla para releases.
    signingConfigs {
        create("stableDebug") {
            storeFile = rootProject.file("agenda-debug.keystore")
            storePassword = "android"
            keyAlias = "agenda-debug"
            keyPassword = "android"
        }
    }

    defaultConfig {
        applicationId = "com.neurocenter"
        minSdk = 29
        targetSdk = 36
        // El JRE de OpenJDK 21 incluido actualmente es para ARM64.
        ndk.abiFilters += "arm64-v8a"
        versionCode = 40
        versionName = "1.8.0"
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("stableDebug")
            versionNameSuffix = "-debug"
            resValue("string", "neurocenter_variant_label",
                     "Center of Neurodivergence (Debug)")
            externalNativeBuild {
                cmake {
                    arguments += "-DNEUROCENTER_ENABLE_DIAGNOSTICS=ON"
                }
            }
        }
        getByName("release") {
            // TEST release only: same stable debug certificate to allow updating
            // an installed debug APK. Replace with a private production key
            // before publishing; do not distribute as a production-signed app.
            signingConfig = signingConfigs.getByName("stableDebug")
            resValue("string", "neurocenter_variant_label",
                     "Center of Neurodivergence")
            externalNativeBuild {
                cmake {
                    arguments += "-DNEUROCENTER_ENABLE_DIAGNOSTICS=OFF"
                }
            }
        }
    }

    // La aplicación anfitriona sigue compilando sus pantallas Android con Java 17.
    // El JRE ARM64 separado ejecuta bytecode Java 21 dentro de una JVM HotSpot.
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    packaging {
        jniLibs {
            // OpenJDK usa bibliotecas reales en nativeLibraryDir, no ejecutables
            // extraídos a una carpeta de datos editable (Android 10 W^X).
            useLegacyPackaging = true
            keepDebugSymbols += "**/libjvm.so"
            keepDebugSymbols += "**/libjava.so"
            keepDebugSymbols += "**/libjli.so"
            // libnm.so has JIMAGE magic, NOT an ELF header. Never try
            // stripDebugSymbols/llvm-strip on it.
            keepDebugSymbols += "**/libnm.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // El motor compartido vive en el proyecto de escritorio. Se añade solo
    // su carpeta y se excluyen las dos clases de interfaz Swing.
    sourceSets {
        getByName("main") {
            java.directories.add("../../src/main/java/com/neurocenter/apps/agenda")
            // Reuse the exact same four core .lang files as desktop.
            // Android overlays mobile-only keys from src/main/assets/mobile-lang.
            assets.srcDir(file("../../src/main/resources"))
            assets.srcDir(layout.buildDirectory.dir("generated/java21/assets").get().asFile)
            jniLibs.srcDir(layout.buildDirectory.dir("generated/java21/jniLibs").get().asFile)
        }
    }
}

// Validate both the core language catalogs and the Android-only overlays
// before packaging any APK. Every bundled language must provide the same keys.
val verifyAndroidLanguages by tasks.registering {
    group = "verification"
    description = "Checks Spanish, English, Galician and Esperanto .lang catalogs"
    doLast {
        val locales = listOf("ES_ES", "EN_US", "GL_ES", "EO_EO")
        fun load(file: java.io.File): Properties {
            check(file.isFile) { "Missing bundled language: ${file.path}" }
            val props = Properties()
            file.reader(Charsets.UTF_8).use { props.load(it) }
            return props
        }
        val core = locales.associateWith { lang ->
            load(file("../../src/main/resources/lang/$lang.lang"))
        }
        val mobile = locales.associateWith { lang ->
            load(file("src/main/assets/mobile-lang/$lang.lang"))
        }
        val expectedCore = core.getValue("ES_ES").stringPropertyNames()
        val expectedMobile = mobile.getValue("ES_ES").stringPropertyNames()
        check(expectedCore.size > 400) { "Core language files unexpectedly incomplete" }
        check(expectedMobile.size > 240) { "Android language files unexpectedly incomplete" }
        for (locale in locales) {
            for ((type, bundle, required) in listOf(
                Triple("core", core.getValue(locale), expectedCore),
                Triple("mobile", mobile.getValue(locale), expectedMobile)
            )) {
                check(bundle.stringPropertyNames() == required) {
                    "Mismatched $type language keys for $locale"
                }
                check(required.all { !bundle.getProperty(it).isNullOrEmpty() }) {
                    "Empty $type language text for $locale"
                }
            }
        }
        check(listOf("android.lang.settings", "android.calendar.weekdays",
            "android.lang.import").all { expectedMobile.contains(it) }) {
            "Android language settings are incomplete"
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyAndroidLanguages) }

// El build SIEMPRE descarga y verifica un release JRE21 fijo. Nada de runtimes
// instalados por separado en el teléfono: las bibliotecas y el módulo Java se
// empaquetan en el propio APK ARM64.
// En Windows aceptamos el lanzador Python estándar `py -3`; en Linux python3.
val prepareJava21Runtime by tasks.registering(Exec::class) {
    val script = rootProject.file("scripts/prepare_java21_runtime.py")
    val python = if (System.getProperty("os.name").lowercase().contains("win")) {
        listOf("py", "-3")
    } else {
        listOf("python3")
    }
    commandLine(python + listOf(script.absolutePath, layout.buildDirectory.dir("generated/java21").get().asFile.absolutePath))
    workingDir(rootProject.projectDir)
}
tasks.named("preBuild") { dependsOn(prepareJava21Runtime) }

// The embedded HotSpot classloader is compiled for Java 17 compatibility, but
// runs inside the separately bundled Java 21 VM, not Android ART. Build the
// signed, immutable C header from source rather than checking in bytecode.
val prepareJava21ClasspathLoader by tasks.registering(Exec::class) {
    val source = rootProject.file(
        "jvm-loader-src/com/neurocenter/sandbox/StreamingJarClassLoader.java")
    val script = rootProject.file("scripts/compile_jar_loader.py")
    val output = layout.buildDirectory.dir("generated/ncapp-loader").get().asFile
    val python = if (System.getProperty("os.name").lowercase().contains("win")) {
        listOf("py", "-3")
    } else {
        listOf("python3")
    }
    commandLine(python + listOf(script.absolutePath, source.absolutePath, output.absolutePath))
    workingDir(rootProject.projectDir)
}
tasks.named("preBuild") { dependsOn(prepareJava21ClasspathLoader) }
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")
            || name.startsWith("externalNativeBuild")) {
        dependsOn(prepareJava21ClasspathLoader)
    }
}


// AGP 9.4 expone AndroidSourceDirectorySet sin PatternFilterable.
// Excluimos los archivos Swing a nivel de tarea de compilación Java.
tasks.withType<JavaCompile>().configureEach {
    exclude(
        "**/AgendaApp.java",
        "**/AgendaPanel.java",
        "**/BluetoothSerialClient.java",
        "**/UsbAoaClient.java",
    )
}

dependencies {
    implementation(project(":neurocenter-api"))
    implementation("com.google.code.gson:gson:2.11.0")
    // Android-native fork: text extraction and exact glyph positions for Bionic PDF (API 29+).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}
