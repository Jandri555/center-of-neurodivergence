package com.neurocenter.apps.agenda;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgendaDateFormatTest {
    @TempDir Path directory;

    @Test
    void spanishFormatIsUsedForReadingWritingAndDisplay() {
        LocalDate day = LocalDate.of(2027, 2, 16);
        assertEquals("16/02/2027", AgendaDateFormat.store(day));
        assertEquals("16/02/2027", AgendaDateFormat.display(day));
        assertEquals(day, AgendaDateFormat.parse("16/02/2027"));
        assertEquals("16/02/2027", AgendaDateFormat.displayStored("16/02/2027"));
        assertEquals(day, AgendaDateFormat.fromPicker(2027, 1, 16));
        assertEquals("", AgendaDateFormat.displayStored(null));
    }

    @Test
    void invalidOrLegacyDatesAreRejectedWithoutMigration() {
        for (String invalid : List.of("2027-02-16", "16/2/2027", "31/02/2027",
                "29/02/2027", "2027-2-16", "15/13/2027")) {
            assertThrows(DateTimeParseException.class, () -> AgendaDateFormat.parse(invalid),
                    "El formato anterior no se migra: " + invalid);
        }
        assertEquals(LocalDate.of(2028, 2, 29), AgendaDateFormat.parse("29/02/2028"));
    }

    @Test
    void invalidDatesDisplayWarningRatherThanThrowing() {
        assertEquals("Invalid date (2026-12-11)",
                AgendaDateFormat.displayStored("2026-12-11", "Invalid date"));
        assertEquals("Invalid date (31/02/2026)",
                AgendaDateFormat.displayStored("31/02/2026", "Invalid date"));
        assertEquals("", AgendaDateFormat.displayStored(null, "Invalid date"));
        assertThrows(DateTimeParseException.class, () -> AgendaDateFormat.parse("2026-12-11"));
    }

    @Test
    void repairsExistingSnapshotWithoutChangingId() throws Exception {
        Path file = directory.resolve("old/agenda.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "[{\"id\":\"old-id\",\"date\":\"2026-12-11\",\"title\":\"old\"}]");
        AgendaStore store = new AgendaStore(file);
        store.load();
        assertEquals("old-id", store.all().get(0).id);
        assertEquals("11/12/2026", store.all().get(0).date);
        assertTrue(Files.readString(file).contains("11/12/2026"));
        store.enableSync();
        assertEquals("11/12/2026", store.exportLiveSnapshot().get(0).entry.date);
    }

    @Test
    void legacySyncRepairPreservesHistoryAndPropagatesWithoutDuplicates() {
        Path file = directory.resolve("mobile/agenda.json");
        AgendaStore mobile = new AgendaStore(file);
        mobile.load();
        mobile.enableSync();
        AgendaEntry old = new AgendaEntry();
        old.date = "2026-12-11";
        AgendaOperation legacy = new AgendaOperation("peer:1", "peer", 1, 1,
                AgendaOperation.UPSERT, old.id, old, java.util.Map.of("peer", 1L));
        assertFalse(legacy.isValid());
        mobile.mergeOperations(List.of(legacy));
        assertEquals(old.id, mobile.all().get(0).id);
        assertEquals("11/12/2026", mobile.all().get(0).date);
        assertEquals(2, mobile.exportOperations().size());
        assertEquals("2026-12-11", mobile.exportOperations().get(0).entry.date);
        AgendaOperation fix = mobile.exportLiveSnapshot().get(0);
        assertTrue(fix.isValid());
        assertEquals(1L, fix.vectorClock.get("peer").longValue());
        mobile.mergeOperations(List.of(legacy));
        assertEquals(2, mobile.exportOperations().size());
        AgendaStore other = new AgendaStore(directory.resolve("other/agenda.json"));
        other.load();
        other.enableSync();
        other.mergeOperations(mobile.exportOperations());
        assertEquals("11/12/2026", other.all().get(0).date);
        assertEquals(2, other.exportOperations().size());
        AgendaStore reopened = new AgendaStore(file);
        reopened.load();
        assertEquals("11/12/2026", reopened.all().get(0).date);
    }

    @Test
    void repairsOldJournalWinnerOnLoad() throws Exception {
        Path file = directory.resolve("journal/agenda.json");
        AgendaSyncJournal old = new AgendaSyncJournal(file);
        AgendaEntry entry = new AgendaEntry();
        entry.date = "2026-12-11";
        old.enable(List.of(entry));
        AgendaStore reopened = new AgendaStore(file);
        reopened.load();
        assertEquals(entry.id, reopened.all().get(0).id);
        assertEquals("11/12/2026", reopened.all().get(0).date);
        assertEquals(2, reopened.exportOperations().size());
        assertEquals("2026-12-11", reopened.exportOperations().get(0).entry.date);
        reopened.load();
        assertEquals(2, reopened.exportOperations().size());
    }

    @Test
    void malformedBatchDoesNotAdvanceClockOrDropValidSibling() {
        AgendaStore store = new AgendaStore(directory.resolve("bad/agenda.json"));
        store.load();
        store.enableSync();
        AgendaEntry bad = new AgendaEntry();
        bad.date = "31/02/2026";
        AgendaEntry good = new AgendaEntry();
        good.date = "11/12/2026";
        AgendaOperation first = new AgendaOperation("peer:1", "peer", 1, 1,
                AgendaOperation.UPSERT, bad.id, bad, java.util.Map.of("peer", 1L));
        AgendaOperation second = new AgendaOperation("peer:2", "peer", 2, 2,
                AgendaOperation.UPSERT, good.id, good, java.util.Map.of("peer", 2L));
        var before = store.syncVectorClock();
        assertThrows(IllegalArgumentException.class, () -> store.mergeOperations(List.of(first, second)));
        assertEquals(before, store.syncVectorClock());
        assertTrue(store.all().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.add(bad));
        store.add(good);
        assertThrows(IllegalArgumentException.class, () -> store.replace(good, bad));
        assertEquals(good.id, store.all().get(0).id);
    }

    @Test
    void jsonSyncAndDeadlineOrderingUseSpanishDates() throws Exception {
        AgendaStore desktop = new AgendaStore(directory.resolve("desktop/agenda.json"));
        desktop.load();
        AgendaEntry later = new AgendaEntry();
        later.title = "Febrero";
        later.date = AgendaDateFormat.store(LocalDate.of(2027, 2, 16));
        desktop.add(later);
        AgendaEntry earlier = new AgendaEntry();
        earlier.title = "Diciembre";
        earlier.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 3));
        desktop.add(earlier);
        desktop.save();

        String json = Files.readString(directory.resolve("desktop/agenda.json"), StandardCharsets.UTF_8);
        assertTrue(json.contains("16/02/2027"));
        assertTrue(json.contains("03/12/2026"));
        assertFalse(json.contains("2027-02-16"));
        assertEquals(List.of("Diciembre", "Febrero"),
                desktop.pendingTasks().stream().map(e -> e.title).toList());

        desktop.enableSync();
        AgendaStore mobile = new AgendaStore(directory.resolve("mobile/agenda.json"));
        mobile.load();
        mobile.enableSync();
        mobile.mergeOperations(desktop.exportOperations());
        assertEquals(List.of("03/12/2026", "16/02/2027"),
                mobile.pendingTasks().stream().map(e -> e.date).toList());
        assertEquals(LocalDate.of(2027, 2, 16), mobile.all().stream()
                .filter(e -> e.title.equals("Febrero")).findFirst().orElseThrow().localDate());
    }
}
