package com.neurocenter.apps.agenda;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

/**
 * Formato único de Agenda en escritorio, Android, JSON y sincronización.
 * El parser público es estricto; solo la reparación de datos existentes admite ISO.
 */
public final class AgendaDateFormat {
    private static final DateTimeFormatter SPANISH = DateTimeFormatter
            .ofPattern("dd/MM/uuuu", Locale.forLanguageTag("es-ES"))
            .withResolverStyle(ResolverStyle.STRICT);

    private AgendaDateFormat() {}

    public static String store(LocalDate date) {
        return SPANISH.format(date);
    }

    public static String display(LocalDate date) {
        return store(date);
    }

    /** Acepta únicamente dd/MM/aaaa con fecha real y ceros iniciales. */
    public static LocalDate parse(String stored) {
        return LocalDate.parse(stored, SPANISH);
    }

    /** Null denotes an absent date; present dates must be canonical. */
    static boolean isValidStored(String stored) {
        if (stored == null) return true;
        try {
            return store(parse(stored)).equals(stored);
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    /** Only for repairing persisted or received legacy data, never for new entries. */
    static String repairIso(String stored) {
        if (stored == null || !stored.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return stored;
        try {
            return store(LocalDate.parse(stored, DateTimeFormatter.ISO_LOCAL_DATE));
        } catch (DateTimeParseException ex) {
            return stored;
        }
    }

    public static String displayStored(String stored) {
        return displayStored(stored, "Fecha incorrecta");
    }

    /** The caller supplies the localized warning; keep the original value visible. */
    public static String displayStored(String stored, String invalidLabel) {
        if (stored == null) return "";
        if (!isValidStored(stored)) return invalidLabel + " (" + stored + ")";
        return display(parse(stored));
    }

    /** El selector de Android numera los meses del 0 al 11. */
    public static LocalDate fromPicker(int year, int zeroBasedMonth, int day) {
        return LocalDate.of(year, zeroBasedMonth + 1, day);
    }
}
