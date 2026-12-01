package com.neurocenter.apps.agenda;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgendaSyncJournalTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void operationsUseJsonlFilenameAndNeverMigrateWrongJson() throws Exception {
        Path directory = temporaryDirectory.resolve("filename");
        Files.createDirectories(directory);
        Path oldFile = directory.resolve("agenda-operations.json");
        Path newFile = directory.resolve("agenda-operations.jsonl");
        Files.writeString(oldFile, "Un fichero antiguo que el programa no debe leer ni mover.",
                StandardCharsets.UTF_8);

        AgendaStore agenda = new AgendaStore(directory.resolve("agenda.json"));
        agenda.load();
        agenda.enableSync();
        AgendaEntry entry = new AgendaEntry();
        entry.title = "Probar nome";
        entry.date = AgendaDateFormat.store(LocalDate.of(2027, 2, 16));
        agenda.add(entry);
        agenda.save();

        assertTrue(Files.isRegularFile(newFile), "The current journal must use .jsonl.");
        assertTrue(Files.readString(newFile, StandardCharsets.UTF_8).contains("Probar nome"));
        assertEquals("Un fichero antiguo que el programa no debe leer ni mover.",
                Files.readString(oldFile, StandardCharsets.UTF_8));
    }

    @Test
    void syncHistoryCarriesCreatesUpdatesAndDeletesAndIsIdempotent() {
        AgendaStore desktop = store("desktop");
        AgendaEntry task = new AgendaEntry();
        task.title = "Entregar práctica";
        task.date = AgendaDateFormat.store(LocalDate.of(2026, 11, 20));
        desktop.add(task);
        desktop.save();

        // Al activar, los datos que ya existían se convierten en la línea base.
        desktop.enableSync();
        assertEquals(1, desktop.exportOperations().size());

        task.done = true;
        desktop.save();
        assertEquals(2, desktop.exportOperations().size());

        AgendaStore phone = store("phone");
        phone.enableSync();
        phone.mergeOperations(desktop.exportOperations());
        assertEquals(1, phone.all().size());
        assertTrue(phone.all().get(0).done);

        // Reenviar el mismo historial no debe crear operaciones duplicadas.
        phone.mergeOperations(desktop.exportOperations());
        assertEquals(2, phone.exportOperations().size());

        desktop.remove(task);
        desktop.save();
        assertEquals(3, desktop.exportOperations().size());

        phone.mergeOperations(desktop.exportOperations());
        assertTrue(phone.all().isEmpty(), "El borrado debe propagarse al segundo dispositivo.");
    }

    @Test
    void concurrentDeleteWinsOverOfflineEditToAvoidResurrectingEntry() {
        AgendaStore desktop = store("desktop");
        AgendaEntry event = new AgendaEntry();
        event.type = AgendaEntry.EVENT;
        event.title = "Cita";
        event.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 1));
        event.time = "10:00";
        desktop.add(event);
        desktop.save();
        desktop.enableSync();

        AgendaStore phone = store("phone");
        phone.enableSync();
        phone.mergeOperations(desktop.exportOperations());

        // Ambos dispositivos parten de la misma versión, pero trabajan desconectados.
        desktop.remove(event);
        desktop.save();

        AgendaEntry phoneEvent = phone.all().get(0);
        phoneEvent.title = "Cita cambiada sin conexión";
        phone.save();

        List<AgendaOperation> desktopOps = desktop.exportOperations();
        List<AgendaOperation> phoneOps = phone.exportOperations();

        desktop.mergeOperations(phoneOps);
        phone.mergeOperations(desktopOps);

        assertTrue(desktop.all().isEmpty());
        assertTrue(phone.all().isEmpty(),
                "Un cambio offline concurrente no debe resucitar un elemento borrado en otro dispositivo.");
    }

    @Test
    void reminderDeliveryFlagsRemainLocalToEachDevice() {
        AgendaStore desktop = store("desktop");
        AgendaEntry event = new AgendaEntry();
        event.type = AgendaEntry.EVENT;
        event.title = "Reunión";
        event.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 1));
        event.time = "12:00";
        event.remindDayBefore = true;
        event.notifiedDayBefore = true;
        desktop.add(event);
        desktop.save();
        desktop.enableSync();

        AgendaStore phone = store("phone");
        phone.enableSync();
        phone.mergeOperations(desktop.exportOperations());
        AgendaEntry copied = phone.all().get(0);

        assertTrue(copied.remindDayBefore);
        assertFalse(copied.notifiedDayBefore,
                "La entrega del aviso es local; cada dispositivo debe poder notificar.");
    }

    @Test
    void operationJournalReconstructsAgendaAfterRestart() {
        AgendaStore desktop = store("restart");
        AgendaEntry task = new AgendaEntry();
        task.title = "Comprar material";
        task.date = AgendaDateFormat.store(LocalDate.of(2026, 11, 22));
        desktop.add(task);
        desktop.save();
        desktop.enableSync();

        task.title = "Comprar material de clase";
        desktop.save();

        AgendaStore reopened = new AgendaStore(
                temporaryDirectory.resolve("restart").resolve("agenda.json"));
        reopened.load();

        assertTrue(reopened.isSyncEnabled());
        assertEquals(1, reopened.exportOperations().size(),
                "On startup, old versions can be compacted when no peers are awaiting them.");
        assertEquals("Comprar material de clase", reopened.all().get(0).title);
    }

    @Test
    void changingReminderScheduleResetsLocalDeliveryState() {
        AgendaStore desktop = store("reminder-desktop");
        AgendaEntry event = new AgendaEntry();
        event.type = AgendaEntry.EVENT;
        event.title = "Médico";
        event.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 2));
        event.time = "09:00";
        event.remindDayBefore = true;
        event.notifiedDayBefore = true;
        desktop.add(event);
        desktop.save();
        desktop.enableSync();

        AgendaStore phone = store("reminder-phone");
        phone.enableSync();
        phone.mergeOperations(desktop.exportOperations());
        AgendaEntry phoneEvent = phone.all().get(0);
        phoneEvent.notifiedDayBefore = true;
        phone.save();

        event.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 3));
        desktop.save();
        phone.mergeOperations(desktop.exportOperations());

        assertEquals("03/12/2026", phone.all().get(0).date);
        assertFalse(phone.all().get(0).notifiedDayBefore,
                "Un cambio en fecha/hora debe habilitar el recordatorio local para la nueva fecha.");
    }

    private AgendaStore store(String name) {
        AgendaStore store = new AgendaStore(temporaryDirectory.resolve(name).resolve("agenda.json"));
        store.load();
        return store;
    }
}
