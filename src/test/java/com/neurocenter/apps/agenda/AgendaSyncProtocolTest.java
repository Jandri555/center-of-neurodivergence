package com.neurocenter.apps.agenda;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PipedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.PipedOutputStream;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AgendaSyncProtocolTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void clientAndServerExchangeOperationsBidirectionally() throws Exception {
        AgendaStore desktop = newStore("desktop");
        AgendaStore phone = newStore("phone");
        desktop.enableSync();
        phone.enableSync();

        AgendaEntry desktopTask = task("Preparar presentación");
        desktop.add(desktopTask);
        desktop.save();

        AgendaEntry phoneTask = task("Comprar cuaderno");
        phone.add(phoneTask);
        phone.save();

        PipedOutputStream clientOutput = new PipedOutputStream();
        PipedInputStream serverInput = new PipedInputStream(clientOutput, 64 * 1024);
        PipedOutputStream serverOutput = new PipedOutputStream();
        PipedInputStream clientInput = new PipedInputStream(serverOutput, 64 * 1024);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> server = executor.submit(() -> {
                AgendaSyncProtocol.runServer(serverInput, serverOutput, phone);
                return null;
            });

            AgendaSyncProtocol.runClient(clientInput, clientOutput, desktop);
            server.get(10, TimeUnit.SECONDS);

            assertEquals(2, desktop.all().size());
            assertEquals(2, phone.all().size());
            assertTrue(desktop.all().stream().anyMatch(e -> "Comprar cuaderno".equals(e.title)));
            assertTrue(phone.all().stream().anyMatch(e -> "Preparar presentación".equals(e.title)));

            // La misma operación puede volver a circular sin duplicar resultados.
            Future<?> secondServer = executor.submit(() -> {
                AgendaSyncProtocol.runServer(serverInput, serverOutput, phone);
                return null;
            });
            AgendaSyncProtocol.runClient(clientInput, clientOutput, desktop);
            secondServer.get(10, TimeUnit.SECONDS);
            assertEquals(2, desktop.all().size());
            assertEquals(2, phone.all().size());
        } finally {
            executor.shutdownNow();
            clientInput.close();
            clientOutput.close();
            serverInput.close();
            serverOutput.close();
        }
    }

    @Test
    void persistentSessionSynchronizesNewEntriesAutomaticallyInBothDirections() throws Exception {
        AgendaStore desktop = newStore("desktop-live");
        AgendaStore phone = newStore("phone-live");
        desktop.enableSync();
        phone.enableSync();

        PipedOutputStream clientOutput = new PipedOutputStream();
        PipedInputStream serverInput = new PipedInputStream(clientOutput, 64 * 1024);
        PipedOutputStream serverOutput = new PipedOutputStream();
        PipedInputStream clientInput = new PipedInputStream(serverOutput, 64 * 1024);

        AtomicBoolean connected = new AtomicBoolean(true);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> server = executor.submit(() -> {
                AgendaSyncProtocol.runServerSession(
                        serverInput, serverOutput, phone, phone::mergeOperations,
                        connected::get, ready::countDown);
                return null;
            });
            Future<?> client = executor.submit(() -> {
                AgendaSyncProtocol.runClientSession(
                        clientInput, clientOutput, desktop, desktop::mergeOperations,
                        connected::get, ready::countDown);
                return null;
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS), "Both devices should complete the initial handshake");

            AgendaEntry desktopEntry = task("Tarea creada en el PC");
            desktop.add(desktopEntry);
            desktop.save();
            await(() -> phone.all().size() == 1, 5_000);

            AgendaEntry phoneEntry = task("Tarea creada en Android");
            phone.add(phoneEntry);
            phone.save();
            await(() -> desktop.all().size() == 2, 5_000);

            assertTrue(phone.all().stream().anyMatch(e -> "Tarea creada en el PC".equals(e.title)));
            assertTrue(desktop.all().stream().anyMatch(e -> "Tarea creada en Android".equals(e.title)));
            assertFalse(client.isDone(), "The desktop session should remain connected");
            assertFalse(server.isDone(), "The Android session should remain connected");

            connected.set(false);
            client.get(5, TimeUnit.SECONDS);
            server.get(5, TimeUnit.SECONDS);
        } finally {
            connected.set(false);
            executor.shutdownNow();
            clientInput.close();
            clientOutput.close();
            serverInput.close();
            serverOutput.close();
        }
    }


    @Test
    void mobileHubTracksAcknowledgementsIndependentlyForMultiplePcs() throws Exception {
        AgendaStore classPc = newStore("class-pc");
        AgendaStore phone = newStore("phone-hub");
        AgendaStore homePc = newStore("home-pc");
        classPc.enableSync();
        phone.enableSync();
        homePc.enableSync();

        AgendaEntry task = task("Entregar práctica");
        classPc.add(task);
        classPc.save();

        // Primer PC: el móvil recibe su agenda y registra su identidad.
        synchronizeOnce(classPc, phone);
        assertEquals(1, phone.linkedPeers().size());
        assertEquals(classPc.syncDeviceId(), phone.linkedPeers().get(0).deviceId);
        assertEquals(0, phone.pendingOperationsForPeer(classPc.syncDeviceId()));

        // Segundo PC: primera conexión, solo recibe una instantánea de los datos vivos.
        synchronizeOnce(homePc, phone);
        assertEquals(2, phone.linkedPeers().size());
        assertEquals(1, homePc.all().size());
        assertEquals("Entregar práctica", homePc.all().get(0).title);

        // El móvil borra la tarea. Solo el PC de clase se vuelve a conectar.
        phone.remove(phone.all().get(0));
        phone.save();
        synchronizeOnce(classPc, phone);

        assertTrue(classPc.all().isEmpty(), "El borrado debe llegar al PC de clase.");
        assertEquals(1, homePc.all().size(),
                "El PC de casa aún no se ha conectado y conserva su copia.");

        // El tombstone está confirmado por clase, pero sigue pendiente para casa.
        assertEquals(0, phone.pendingOperationsForPeer(classPc.syncDeviceId()));
        assertEquals(1, phone.pendingOperationsForPeer(homePc.syncDeviceId()));

        // Al sincronizar casa, recibe el mismo borrado y confirma su propio reloj.
        synchronizeOnce(homePc, phone);
        assertTrue(homePc.all().isEmpty(), "El borrado pendiente debe llegar también al PC de casa.");
        assertEquals(0, phone.pendingOperationsForPeer(homePc.syncDeviceId()));

        // Un tercer PC conserva una copia antigua. Ya no se mantiene un
        // índice perpetuo de borrados: entra como tarea normal al vincularse.
        AgendaStore latePc = newStore("late-pc");
        AgendaEntry staleCopy = task("Entregar práctica (copia antigua)");
        staleCopy.id = task.id;
        latePc.add(staleCopy);
        latePc.save();
        latePc.enableSync();
        synchronizeOnce(latePc, phone);

        assertEquals(1, latePc.all().size(),
                "La tarea que existía en el PC nuevo debe conservarse.");
        assertEquals(1, phone.all().size(),
                "El móvil debe incorporar la tarea propia del PC nuevo.");
        assertEquals("Entregar práctica (copia antigua)", phone.all().get(0).title);
        assertEquals(3, phone.linkedPeers().size());
        assertEquals(0, phone.pendingOperationsForPeer(latePc.syncDeviceId()));

        // La tarea reintroducida debe llegar a ambos PC conocidos.
        assertEquals(1, phone.pendingOperationsForPeer(classPc.syncDeviceId()));
        assertEquals(1, phone.pendingOperationsForPeer(homePc.syncDeviceId()));
        synchronizeOnce(classPc, phone);
        synchronizeOnce(homePc, phone);
        assertEquals(1, classPc.all().size());
        assertEquals(1, homePc.all().size());
        assertEquals(0, phone.pendingOperationsForPeer(classPc.syncDeviceId()));
        assertEquals(0, phone.pendingOperationsForPeer(homePc.syncDeviceId()));

        // Las confirmaciones individuales sobreviven al reinicio del móvil.
        AgendaStore restartedPhone = new AgendaStore(
                temporaryDirectory.resolve("phone-hub").resolve("agenda.json"));
        restartedPhone.load();
        assertEquals(3, restartedPhone.linkedPeers().size());
        assertEquals(0, restartedPhone.pendingOperationsForPeer(classPc.syncDeviceId()));
        assertEquals(0, restartedPhone.pendingOperationsForPeer(homePc.syncDeviceId()));

        assertTrue(restartedPhone.exportOperations().stream().anyMatch(op ->
                AgendaOperation.UPSERT.equals(op.type) && task.id.equals(op.entryId)),
                "La nueva tarea viva debe poder reconstruirse tras reiniciar.");
        assertFalse(restartedPhone.exportOperations().stream().anyMatch(op ->
                AgendaOperation.DELETE.equals(op.type) && task.id.equals(op.entryId)),
                "Los borrados antiguos ya confirmados deben desaparecer.");
        String metadata = java.nio.file.Files.readString(
                temporaryDirectory.resolve("phone-hub").resolve("agenda-sync.json"));
        assertFalse(metadata.contains("retiredEntryIds"),
                "No debe crecer un índice permanente de borrados.");
    }

    @Test
    void firstConnectionPreparesBothAgendasAndMergesLocalTasksWithoutButton() throws Exception {
        AgendaStore phone = newStore("auto-phone");
        AgendaStore desktop = newStore("auto-desktop");
        assertFalse(phone.isSyncEnabled());
        assertFalse(desktop.isSyncEnabled());

        phone.add(task("Del móvil"));
        phone.save();
        desktop.add(task("Del ordenador"));
        desktop.save();

        synchronizeOnce(desktop, phone);
        assertTrue(phone.isSyncEnabled());
        assertTrue(desktop.isSyncEnabled());
        assertEquals(2, phone.all().size());
        assertEquals(2, desktop.all().size());
        assertTrue(phone.all().stream().anyMatch(e -> "Del ordenador".equals(e.title)));
        assertTrue(desktop.all().stream().anyMatch(e -> "Del móvil".equals(e.title)));
        assertEquals(1, desktop.linkedPeers().size());
        assertEquals(1, phone.linkedPeers().size());
    }

    @Test
    void unlinkingOfflinePcReleasesPendingLogWithoutDeletingTasks() throws Exception {
        AgendaStore phone = newStore("unlink-phone");
        AgendaStore pcOne = newStore("unlink-pc-one");
        AgendaStore pcTwo = newStore("unlink-pc-two");
        synchronizeOnce(pcOne, phone);
        synchronizeOnce(pcTwo, phone);

        AgendaEntry entry = task("Conservar tarea");
        phone.add(entry);
        phone.save();
        for (int i = 0; i < 30; i++) {
            AgendaEntry updated = phone.all().get(0).copy();
            updated.title = "Edición " + i;
            phone.replace(phone.all().get(0), updated);
            phone.save();
        }
        synchronizeOnce(pcOne, phone);
        assertTrue(phone.pendingOperationsForPeer(pcTwo.syncDeviceId()) > 25);
        assertTrue(phone.exportOperations().size() > 25);

        assertTrue(phone.unlinkPeer(pcTwo.syncDeviceId()));
        assertFalse(phone.unlinkPeer(pcTwo.syncDeviceId()));
        assertEquals(1, phone.linkedPeers().size());
        assertEquals(0, phone.pendingOperationsForPeer(pcOne.syncDeviceId()));
        assertEquals(1, phone.exportOperations().size(),
                "Las revisiones confirmadas deben compactarse al desvincular un PC.");
        assertEquals("Edición 29", phone.all().get(0).title);

        AgendaStore reopened = new AgendaStore(
                temporaryDirectory.resolve("unlink-phone").resolve("agenda.json"));
        reopened.load();
        assertEquals(1, reopened.linkedPeers().size());
        assertEquals(1, reopened.all().size());
        assertEquals("Edición 29", reopened.all().get(0).title);
        // A PC removed from the list can reconnect as a NEW device.
        synchronizeOnce(pcTwo, reopened);
        assertEquals(2, reopened.linkedPeers().size());
        assertEquals("Edición 29", pcTwo.all().get(0).title);
    }

    @Test
    void rePairingOldPcKeepsItsOwnTaskAfterMobileCompactedDeletion() throws Exception {
        AgendaStore phone = newStore("old-pc-phone");
        AgendaStore desktop = newStore("old-pc-desktop");

        AgendaEntry original = task("Copia antigua que puede reaparecer");
        desktop.add(original);
        desktop.save();
        synchronizeOnce(desktop, phone);

        Path pcFolder = temporaryDirectory.resolve("old-pc-desktop");
        String oldAgenda = java.nio.file.Files.readString(pcFolder.resolve("agenda.json"));
        String oldJournal = java.nio.file.Files.readString(pcFolder.resolve("agenda-operations.jsonl"));
        String oldMetadata = java.nio.file.Files.readString(pcFolder.resolve("agenda-sync.json"));

        phone.remove(phone.all().get(0));
        phone.save();
        synchronizeOnce(desktop, phone);
        assertTrue(phone.all().isEmpty());
        assertTrue(desktop.all().isEmpty());
        assertTrue(phone.unlinkPeer(desktop.syncDeviceId()));
        assertTrue(phone.exportOperations().stream().noneMatch(op ->
                original.id.equals(op.entryId)));

        // Restore an older backup of the SAME PC with the same device ID.
        // Its old causal counter is below the hub's compaction frontier.
        java.nio.file.Files.writeString(pcFolder.resolve("agenda.json"), oldAgenda);
        java.nio.file.Files.writeString(pcFolder.resolve("agenda-operations.jsonl"), oldJournal);
        java.nio.file.Files.writeString(pcFolder.resolve("agenda-sync.json"), oldMetadata);
        AgendaStore restoredDesktop = new AgendaStore(pcFolder.resolve("agenda.json"));
        restoredDesktop.load();

        synchronizeOnce(restoredDesktop, phone);
        assertEquals(1, phone.all().size(),
                "The old PC's task must be allowed to reappear, by user choice.");
        assertEquals(1, restoredDesktop.all().size());
        assertEquals(original.id, phone.all().get(0).id);
        assertEquals(1, phone.linkedPeers().size());
        assertTrue(phone.exportOperations().stream().anyMatch(op ->
                AgendaOperation.UPSERT.equals(op.type) && original.id.equals(op.entryId)),
                "Reintroduced tasks need a new causal version for later sync.");
    }

    @Test
    void journalShrinksAfterEveryKnownPcHasAcknowledgedChanges() throws Exception {
        AgendaStore classPc = newStore("gc-class");
        AgendaStore homePc = newStore("gc-home");
        AgendaStore phone = newStore("gc-phone");
        classPc.enableSync();
        homePc.enableSync();
        phone.enableSync();
        synchronizeOnce(classPc, phone);
        synchronizeOnce(homePc, phone);

        AgendaEntry entry = task("Versión inicial");
        phone.add(entry);
        phone.save();
        for (int i = 0; i < 160; i++) {
            AgendaEntry updated = phone.all().get(0).copy();
            updated.title = "Versión " + i;
            phone.replace(phone.all().get(0), updated);
            phone.save();
        }
        synchronizeOnce(classPc, phone);
        assertTrue(phone.pendingOperationsForPeer(homePc.syncDeviceId()) > 100,
                "The offline PC must not lose its pending history.");
        assertTrue(phone.exportOperations().size() > 100);

        synchronizeOnce(homePc, phone);
        assertEquals(0, phone.pendingOperationsForPeer(homePc.syncDeviceId()));
        assertEquals(0, phone.pendingOperationsForPeer(classPc.syncDeviceId()));
        assertTrue(phone.exportOperations().size() <= 2,
                "Only the live state head is retained after all ACKs.");
        AgendaStore restarted = new AgendaStore(
                temporaryDirectory.resolve("gc-phone").resolve("agenda.json"));
        restarted.load();
        assertEquals(1, restarted.all().size());
        assertEquals("Versión 159", restarted.all().get(0).title);

        AgendaStore newPc = newStore("gc-new");
        newPc.enableSync();
        synchronizeOnce(newPc, restarted);
        assertEquals(1, newPc.all().size());
        assertEquals("Versión 159", newPc.all().get(0).title);
        assertEquals(1, newPc.exportLiveSnapshot().size(),
                "Initial pairing sends current state only, not 160 actions.");
    }

    @Test
    void firstPairingTransfersOnlyCurrentSnapshotAndReconnectIsIncremental() throws Exception {
        AgendaStore phone = newStore("snapshot-hub");
        AgendaStore newPc = newStore("snapshot-new-pc");
        phone.enableSync();
        newPc.enableSync();
        AgendaEntry entry = task("Versión inicial");
        phone.add(entry);
        phone.save();
        for (int i = 0; i < 80; i++) {
            AgendaEntry updated = phone.all().get(0).copy();
            updated.title = "Edición " + i;
            phone.replace(phone.all().get(0), updated);
            phone.save();
        }
        assertTrue(phone.exportOperations().size() > 70,
                "Without a linked peer, the original history is still durable.");

        JsonObject first = responseFrom(synchronizeOnceCaptured(newPc, phone));
        assertTrue(first.get("snapshotMode").getAsBoolean());
        assertEquals(1, first.getAsJsonArray("snapshot").size());
        JsonObject liveItem = first.getAsJsonArray("snapshot").get(0).getAsJsonObject();
        assertFalse(liveItem.has("operationId"), "A snapshot must not replay action IDs.");
        assertFalse(liveItem.has("type"), "A snapshot must not send UPSERT/DELETE actions.");
        assertFalse(liveItem.has("entryId"), "The live entry includes its own stable ID.");
        assertEquals(0, first.getAsJsonArray("operations").size());
        assertEquals("Edición 79", newPc.all().get(0).title);

        JsonObject second = responseFrom(synchronizeOnceCaptured(newPc, phone));
        assertFalse(second.get("snapshotMode").getAsBoolean());
        assertEquals(0, second.getAsJsonArray("snapshot").size());
        assertEquals(0, second.getAsJsonArray("operations").size(),
                "Known PCs must not receive unchanged historic action logs.");
    }

    private static JsonObject responseFrom(byte[] frames) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frames));
        while (input.available() > 0) {
            int length = input.readInt();
            byte[] raw = new byte[length];
            input.readFully(raw);
            JsonObject message = JsonParser.parseString(
                    new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
            if ("SYNC_RESPONSE".equals(message.get("kind").getAsString())) {
                return message;
            }
        }
        throw new IOException("Missing response frame");
    }

    private void synchronizeOnce(AgendaStore client, AgendaStore server) throws Exception {
        synchronizeOnceCaptured(client, server);
    }

    private byte[] synchronizeOnceCaptured(AgendaStore client, AgendaStore server) throws Exception {
        PipedOutputStream clientOutput = new PipedOutputStream();
        PipedInputStream serverInput = new PipedInputStream(clientOutput, 64 * 1024);
        PipedOutputStream serverOutput = new PipedOutputStream();
        PipedInputStream clientInput = new PipedInputStream(serverOutput, 64 * 1024);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        OutputStream observedServerOutput = new OutputStream() {
            @Override public void write(int b) throws IOException {
                serverOutput.write(b);
                captured.write(b);
            }
            @Override public void write(byte[] data, int offset, int length) throws IOException {
                serverOutput.write(data, offset, length);
                captured.write(data, offset, length);
            }
            @Override public void flush() throws IOException {
                serverOutput.flush();
            }
        };

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> serverTask = executor.submit(() -> {
                AgendaSyncProtocol.runServer(serverInput, observedServerOutput, server);
                return null;
            });
            AgendaSyncProtocol.runClient(clientInput, clientOutput, client);
            serverTask.get(10, TimeUnit.SECONDS);
            return captured.toByteArray();
        } finally {
            executor.shutdownNow();
            clientInput.close();
            clientOutput.close();
            serverInput.close();
            serverOutput.close();
        }
    }

    private static void await(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for automatic synchronization");
    }

    @Test
    void continuousSessionAppliesPcDeleteOnPhoneAndKeepsItPendingForAnotherPc() throws Exception {
        AgendaStore classPc = newStore("live-class-pc");
        AgendaStore phone = newStore("live-phone");
        AgendaStore homePc = newStore("live-home-pc");
        classPc.enableSync();
        phone.enableSync();
        homePc.enableSync();

        AgendaEntry task = task("Borrar desde clase");
        classPc.add(task);
        classPc.save();
        synchronizeOnce(classPc, phone);
        synchronizeOnce(homePc, phone);

        assertEquals(1, phone.all().size());
        assertEquals(1, homePc.all().size());

        PipedOutputStream pcOutput = new PipedOutputStream();
        PipedInputStream phoneInput = new PipedInputStream(pcOutput, 64 * 1024);
        PipedOutputStream phoneOutput = new PipedOutputStream();
        PipedInputStream pcInput = new PipedInputStream(phoneOutput, 64 * 1024);
        AtomicBoolean connected = new AtomicBoolean(true);
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> server = executor.submit(() -> {
                AgendaSyncProtocol.runServerSession(
                        phoneInput, phoneOutput, phone, phone::mergeOperations,
                        connected::get, ready::countDown);
                return null;
            });
            Future<?> client = executor.submit(() -> {
                AgendaSyncProtocol.runClientSession(
                        pcInput, pcOutput, classPc, classPc::mergeOperations,
                        connected::get, ready::countDown);
                return null;
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS), "Both ends should complete the initial handshake");

            classPc.remove(classPc.all().get(0));
            classPc.save();

            await(() -> phone.all().isEmpty(), 5_000);
            await(() -> phone.pendingOperationsForPeer(homePc.syncDeviceId()) > 0, 5_000);
            await(() -> phone.pendingOperationsForPeer(classPc.syncDeviceId()) == 0, 5_000);

            assertTrue(phone.exportOperations().stream().anyMatch(op ->
                    AgendaOperation.DELETE.equals(op.type) && task.id.equals(op.entryId)),
                    "Android must execute the received delete and retain its tombstone.");
            assertEquals(1, homePc.all().size(),
                    "The other PC stays unchanged until it reconnects.");

            connected.set(false);
            client.get(5, TimeUnit.SECONDS);
            server.get(5, TimeUnit.SECONDS);
        } finally {
            connected.set(false);
            executor.shutdownNow();
            pcInput.close();
            pcOutput.close();
            phoneInput.close();
            phoneOutput.close();
        }

        synchronizeOnce(homePc, phone);
        assertTrue(homePc.all().isEmpty(), "The other PC must receive the retained delete on reconnect.");
        assertEquals(0, phone.pendingOperationsForPeer(homePc.syncDeviceId()));
    }

    @Test
    void incompleteSyncFrameIsRejectedWithoutMutatingTheJournal() throws Exception {
        AgendaStore store = newStore("incomplete");
        AgendaEntry task = task("Cita");
        store.add(task);
        store.save();
        store.enableSync();

        byte[] invalidFrame = new byte[]{0, 0, 0, 10, '{', '}'};
        assertThrows(java.io.IOException.class, () ->
                AgendaSyncProtocol.runServer(
                        new java.io.ByteArrayInputStream(invalidFrame),
                        new java.io.ByteArrayOutputStream(),
                        store));
        assertEquals(1, store.all().size());
    }

    private AgendaStore newStore(String name) {
        AgendaStore store = new AgendaStore(temporaryDirectory.resolve(name).resolve("agenda.json"));
        store.load();
        return store;
    }

    private static AgendaEntry task(String title) {
        AgendaEntry task = new AgendaEntry();
        task.title = title;
        task.date = AgendaDateFormat.store(LocalDate.of(2026, 12, 5));
        return task;
    }
}
