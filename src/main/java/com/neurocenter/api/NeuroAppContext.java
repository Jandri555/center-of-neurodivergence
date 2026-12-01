package com.neurocenter.api;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Servicios independientes de la interfaz que una app puede usar en cualquier plataforma.
 *
 * <p>La lógica compartida de una app puede depender de este contrato sin importar
 * Swing ni Android. Cada host proporciona su implementación del contexto.</p>
 */
public interface NeuroAppContext {

    /** Plataforma real proporcionada por el host que está ejecutando la app. */
    NeuroPlatform platform();

    /** Carpeta privada de datos de la app. */
    Path dataDir();

    /** Lee un ajuste guardado de la app. */
    String getSetting(String key, String defaultValue);

    /** Guarda un ajuste de la app. */
    void putSetting(String key, String value);

    /**
     * Idioma GLOBAL de NeuroCenter, no el idioma privado de esta app.
     * En escritorio prevalece el selector de Ajustes generales; en Android
     * el host proporcionará su selección global cuando esté disponible.
     */
    default Locale uiLocale() {
        return Locale.getDefault(Locale.Category.DISPLAY);
    }

    /** Código del idioma elegido por el centro, p. ej. ES_ES, GL_ES o EO_EO. */
    default String languageCode() {
        Locale locale = uiLocale();
        String language = locale.getLanguage().toUpperCase(Locale.ROOT);
        String region = locale.getCountry().toUpperCase(Locale.ROOT);
        return region.isEmpty() ? language : language + "_" + region;
    }

    /**
     * Traduce una clave utilizando el catálogo propio de la app y el idioma
     * del centro. Si la app no aporta traducciones, devuelve la clave.
     */
    default String translate(String key) {
        return key;
    }

    /** Sustitución literal {0}, {1}... compatible con archivos .lang. */
    default String translate(String key, Object... values) {
        String result = translate(key);
        for (int i = 0; i < values.length; i++) {
            result = result.replace("{" + i + "}", String.valueOf(values[i]));
        }
        return result;
    }
}
