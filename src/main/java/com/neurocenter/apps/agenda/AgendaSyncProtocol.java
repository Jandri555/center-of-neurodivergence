package com.neurocenter.apps.agenda;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Protocolo bidireccional de sincronización independiente de USB o Bluetooth.
 *
 * <p>Los dispositivos ya vinculados intercambian únicamente cambios
 * posteriores al reloj causal del otro. Al vincular un PC nuevo, se envía
 * una instantánea del estado vivo (una versión por entrada), nunca años
 * de acciones o tombstones. El receptor confirma después de persistirlos.</p>
 *
 * <p>Los streams pertenecen al transporte y no se cierran aquí. Cada frame
 * utiliza una longitud de 32 bits seguida de JSON UTF-8.</p>
 */
final class AgendaSyncProtocol {

    static final int VERSION = 3;
    private static final int MAX_FRAME_BYTES = 64 * 1024 * 1024;
    private static final Gson GSON = new GsonBuilder().create();

    private AgendaSyncProtocol() {}

    @FunctionalInterface
    interface OperationMerger {
        void merge(List<AgendaOperation> operations) throws IOException;
    }

    /**
     * Sincroniza desde el lado que inicia la conexión (por ejemplo, el PC).
     */
    static void runClient(InputStream input, OutputStream output, AgendaStore store) throws IOException {
        runClient(input, output, store, store::mergeOperations);
    }

    /**
     * Variante que permite al escritorio aplicar el lote remoto en el EDT,
     * mientras la conexión Bluetooth trabaja en un hilo auxiliar.
     */
    static void runClient(
            InputStream input,
            OutputStream output,
            AgendaStore store,
            OperationMerger merger) throws IOException {
        requireEnabled(store);

        // First advertise identity/causal frontier only. Sending the old
        // full journal before knowing who is listening wastes bandwidth.
        SyncMessage hello = controlMessage("SYNC_HELLO", store);
        hello.knownPeerIds = knownPeerIds(store);
        send(output, hello);

        SyncMessage plan = receive(input);
        requireKind(plan, "SYNC_PLAN");
        requirePeerIdentity(plan, store);
        // Desktop can be linked to one phone, whereas a phone can link to
        // several PCs. Do not silently attach a second phone to a PC.
        if (!store.knowsPeer(plan.deviceId) && !store.linkedPeers().isEmpty()) {
            throw new IOException("Este ordenador ya está vinculado a otro móvil. "
                    + "Desvincúlalo antes de cambiar de teléfono.");
        }

        SyncMessage request = controlMessage("SYNC_REQUEST", store);
        request.snapshotMode = plan.snapshotMode;
        if (plan.snapshotMode) {
            request.snapshot = encodeSnapshot(store.exportLiveSnapshot());
        } else {
            request.operations = store.exportOperationsAfter(plan.vectorClock);
        }
        send(output, request);

        SyncMessage response = receive(input);
        requireKind(response, "SYNC_RESPONSE");
        requirePeerIdentity(response, store);
        if (response.snapshotMode != plan.snapshotMode) {
            throw new IOException("La modalidad de sincronización cambió durante el intercambio.");
        }
        if (response.snapshotMode) {
            // The phone is authoritative about IDs it previously deleted.
            // Retire stale copies from a PC restored from an old backup
            // BEFORE its new baseline is persisted and acknowledged.
            store.retireEntries(response.rejectedIds);
            merger.merge(decodeSnapshot(response.snapshot));
            // The snapshot includes all live state for response.vectorClock.
            // Mark deleted/superseded historical actions as covered too.
            store.acceptSnapshotClock(response.vectorClock);
        } else {
            merger.merge(response.operations);
        }
        store.acknowledgePeer(response.deviceId, response.deviceName, response.vectorClock);

        Map<String, Long> acknowledgedClock = new LinkedHashMap<>(response.vectorClock);
        SyncMessage ack = controlMessage("SYNC_ACK", store);
        ack.vectorClock = acknowledgedClock;
        send(output, ack);

        SyncMessage complete = receive(input);
        requireKind(complete, "SYNC_COMPLETE");
        requirePeerIdentity(complete, store);
        if (!covers(complete.vectorClock, acknowledgedClock)) {
            throw new IOException("El otro dispositivo no ha confirmado todas las operaciones recibidas.");
        }
        store.acknowledgePeer(complete.deviceId, complete.deviceName, complete.vectorClock);
    }

    /** Android is a hub: it can retain independent clocks for many PCs. */
    static void runServer(InputStream input, OutputStream output, AgendaStore store) throws IOException {
        runServer(input, output, store, store::mergeOperations);
    }

    static void runServer(
            InputStream input,
            OutputStream output,
            AgendaStore store,
            OperationMerger merger) throws IOException {
        requireEnabled(store);

        SyncMessage hello = receive(input);
        requireKind(hello, "SYNC_HELLO");
        requirePeerIdentity(hello, store);

        boolean freshPairing = !store.knowsPeer(hello.deviceId)
                || !hello.knownPeerIds.contains(store.syncDeviceId());
        SyncMessage plan = controlMessage("SYNC_PLAN", store);
        plan.snapshotMode = freshPairing;
        send(output, plan);

        SyncMessage request = receive(input);
        requireKind(request, "SYNC_REQUEST");
        requirePeerIdentity(request, store);
        if (!hello.deviceId.equals(request.deviceId)
                || request.snapshotMode != freshPairing) {
            throw new IOException("La identidad o modalidad de sincronización inicial no coincide.");
        }

        List<String> rejected = List.of();
        if (freshPairing) {
            List<AgendaOperation> currentVersions = decodeSnapshot(request.snapshot);
            rejected = store.rejectedSnapshotEntries(currentVersions);
            java.util.Set<String> rejectedSet = new java.util.HashSet<>(rejected);
            List<AgendaOperation> accepted = new ArrayList<>();
            for (AgendaOperation version : currentVersions) {
                if (version != null && !rejectedSet.contains(version.entryId)) accepted.add(version);
            }
            merger.merge(accepted);
            store.acceptSnapshotClock(request.vectorClock);
        } else {
            merger.merge(request.operations);
        }
        store.acknowledgePeer(request.deviceId, request.deviceName, request.vectorClock);

        SyncMessage response = controlMessage("SYNC_RESPONSE", store);
        response.snapshotMode = freshPairing;
        response.rejectedIds = rejected;
        if (freshPairing) {
            response.snapshot = encodeSnapshot(store.exportLiveSnapshot());
        } else {
            response.operations = store.exportOperationsAfter(hello.vectorClock);
        }
        Map<String, Long> responseClock = new LinkedHashMap<>(response.vectorClock);
        send(output, response);

        SyncMessage ack = receive(input);
        requireKind(ack, "SYNC_ACK");
        requirePeerIdentity(ack, store);
        if (!covers(ack.vectorClock, responseClock)) {
            throw new IOException("La confirmación del iniciador no cubre todo el estado enviado.");
        }
        store.acknowledgePeer(ack.deviceId, ack.deviceName, ack.vectorClock);

        SyncMessage complete = controlMessage("SYNC_COMPLETE", store);
        complete.vectorClock = responseClock;
        send(output, complete);
    }

    /**
     * A first pairing transfers state records, not historical action
     * messages. Provenance is kept so concurrent updates can still be
     * resolved with the same causal rules after the snapshot is received.
     */
    private static List<SnapshotEntry> encodeSnapshot(List<AgendaOperation> versions) {
        List<SnapshotEntry> snapshot = new ArrayList<>(versions.size());
        for (AgendaOperation version : versions) snapshot.add(new SnapshotEntry(version));
        return snapshot;
    }

    private static List<AgendaOperation> decodeSnapshot(List<SnapshotEntry> snapshot)
            throws IOException {
        List<AgendaOperation> versions = new ArrayList<>(snapshot.size());
        for (SnapshotEntry entry : snapshot) {
            if (entry == null || entry.deviceId == null || entry.entry == null
                    || entry.entry.id == null || entry.vectorClock == null) {
                throw new IOException("La instantánea inicial contiene una entrada incompleta.");
            }
            AgendaOperation version = new AgendaOperation(
                    entry.deviceId + ":" + entry.counter, entry.deviceId,
                    entry.counter, entry.lamport, AgendaOperation.UPSERT,
                    entry.entry.id, entry.entry, entry.vectorClock);
            if (!version.isValid()) {
                throw new IOException("La instantánea inicial contiene un estado causal no válido.");
            }
            versions.add(version);
        }
        return versions;
    }

    private static List<String> knownPeerIds(AgendaStore store) {
        List<String> ids = new ArrayList<>();
        for (AgendaSyncJournal.PeerInfo peer : store.linkedPeers()) {
            ids.add(peer.deviceId);
        }
        return ids;
    }

    /**
     * Mantiene una sesión iniciada por el escritorio. Tras el intercambio inicial,
     * ambos extremos envían periódicamente solo las operaciones que el otro aún
     * no conoce. La sesión termina al cerrar el transporte o solicitar la salida.
     */
    static void runClientSession(
            InputStream input,
            OutputStream output,
            AgendaStore store,
            OperationMerger merger,
            BooleanSupplier keepAlive,
            Runnable onConnected) throws IOException {
        runClient(input, output, store, merger);
        runContinuousSession(input, output, store, merger, keepAlive, onConnected);
    }

    /** Variante persistente del extremo Android que espera la conexión. */
    static void runServerSession(
            InputStream input,
            OutputStream output,
            AgendaStore store,
            OperationMerger merger,
            BooleanSupplier keepAlive,
            Runnable onConnected) throws IOException {
        runServer(input, output, store, merger);
        runContinuousSession(input, output, store, merger, keepAlive, onConnected);
    }

    private static void runContinuousSession(
            InputStream input,
            OutputStream output,
            AgendaStore store,
            OperationMerger merger,
            BooleanSupplier keepAlive,
            Runnable onConnected) throws IOException {
        if (keepAlive == null || !keepAlive.getAsBoolean()) return;
        if (onConnected != null) onConnected.run();

        // El intercambio inicial ya ha dejado ambos dispositivos con el mismo
        // reloj causal. En cada ronda se anuncia el reloj y se envía lo que falta.
        Map<String, Long> remoteClock = new LinkedHashMap<>(store.syncVectorClock());
        while (keepAlive.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
            SyncMessage update = controlMessage("SESSION_UPDATE", store);
            update.vectorClock = store.syncVectorClock();
            update.operations = store.exportOperationsAfter(remoteClock);
            send(output, update);

            SyncMessage incoming = receive(input);
            requireKind(incoming, "SESSION_UPDATE");
            requirePeerIdentity(incoming, store);
            if (!incoming.operations.isEmpty()) {
                merger.merge(incoming.operations);
            }
            // Este reloj se persiste como confirmación solo después de guardar
            // duraderamente el lote recibido. Cada PC avanza de forma independiente.
            store.acknowledgePeer(incoming.deviceId, incoming.deviceName, incoming.vectorClock);
            remoteClock = new LinkedHashMap<>(incoming.vectorClock);

            try {
                Thread.sleep(350L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (keepAlive.getAsBoolean()) {
                    throw new IOException("Se interrumpió la sesión de sincronización.", ex);
                }
                break;
            }
        }
    }

    private static SyncMessage controlMessage(String kind, AgendaStore store) {
        SyncMessage message = new SyncMessage();
        message.kind = kind;
        message.protocolVersion = VERSION;
        message.deviceId = store.syncDeviceId();
        message.deviceName = store.syncDeviceName();
        message.vectorClock = store.syncVectorClock();
        return message;
    }

    private static void requirePeerIdentity(SyncMessage message, AgendaStore localStore)
            throws IOException {
        if (message.deviceId == null || message.deviceId.trim().isEmpty()) {
            throw new IOException("El dispositivo remoto no comunica su identidad. Actualiza Agenda en ese equipo.");
        }
        if (message.deviceId.equals(localStore.syncDeviceId())) {
            throw new IOException("La identidad del dispositivo remoto coincide con la local.");
        }
        if (message.deviceName == null || message.deviceName.trim().isEmpty()) {
            message.deviceName = "Equipo "
                    + message.deviceId.substring(0, Math.min(8, message.deviceId.length()));
        }
    }

    private static void requireEnabled(AgendaStore store) throws IOException {
        if (store == null || !store.isSyncEnabled()) {
            throw new IOException("Activa la sincronización de la agenda en ambos dispositivos antes de conectar.");
        }
    }

    private static void send(OutputStream output, SyncMessage message) throws IOException {
        byte[] payload = GSON.toJson(message).getBytes(StandardCharsets.UTF_8);
        if (payload.length < 1 || payload.length > MAX_FRAME_BYTES) {
            throw new IOException("El lote de sincronización supera el tamaño máximo permitido.");
        }

        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(payload.length);
        data.write(payload);
        data.flush();
    }

    private static SyncMessage receive(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(input);
        final int length;
        try {
            length = data.readInt();
        } catch (EOFException ex) {
            throw new IOException("La conexión se cerró antes de completar la sincronización.", ex);
        }

        if (length < 1 || length > MAX_FRAME_BYTES) {
            throw new IOException("Tamaño de mensaje de sincronización no válido.");
        }

        byte[] payload = new byte[length];
        data.readFully(payload);

        try {
            SyncMessage message = GSON.fromJson(
                    new String(payload, StandardCharsets.UTF_8), SyncMessage.class);
            if (message == null || message.protocolVersion != VERSION || message.kind == null) {
                throw new IOException("Mensaje de sincronización incompatible o incompleto.");
            }
            if (message.vectorClock == null) message.vectorClock = new LinkedHashMap<>();
            if (message.operations == null) message.operations = new ArrayList<>();
            if (message.snapshot == null) message.snapshot = new ArrayList<>();
            if (message.knownPeerIds == null) message.knownPeerIds = new ArrayList<>();
            if (message.rejectedIds == null) message.rejectedIds = new ArrayList<>();
            return message;
        } catch (JsonParseException ex) {
            throw new IOException("El mensaje de sincronización contiene JSON no válido.", ex);
        }
    }

    private static void requireKind(SyncMessage message, String expected) throws IOException {
        if (!expected.equals(message.kind)) {
            throw new IOException("Se esperaba " + expected + " y se recibió " + message.kind + ".");
        }
    }

    private static boolean covers(Map<String, Long> received, Map<String, Long> required) {
        if (received == null || required == null) return false;
        for (Map.Entry<String, Long> entry : required.entrySet()) {
            Long actual = received.get(entry.getKey());
            if (actual == null || actual < entry.getValue()) return false;
        }
        return true;
    }

    /** Wire-only live state; no action type, operation ID or tombstones. */
    private static final class SnapshotEntry {
        String deviceId;
        long counter;
        long lamport;
        Map<String, Long> vectorClock;
        AgendaEntry entry;

        SnapshotEntry() {}

        SnapshotEntry(AgendaOperation head) {
            this.deviceId = head.deviceId;
            this.counter = head.counter;
            this.lamport = head.lamport;
            this.vectorClock = new LinkedHashMap<>(head.vectorClock);
            this.entry = head.entry.syncCopy();
        }
    }

    private static final class SyncMessage {
        String kind;
        int protocolVersion;
        String deviceId;
        String deviceName;
        List<AgendaOperation> operations = new ArrayList<>();
        /** Current live versions only, not the historical operation journal. */
        List<SnapshotEntry> snapshot = new ArrayList<>();
        List<String> knownPeerIds = new ArrayList<>();
        // Deleted IDs are exchanged only when the joining PC actually has
        // a stale copy; the full tombstone index is never sent over the wire.
        List<String> rejectedIds = new ArrayList<>();
        boolean snapshotMode;
        Map<String, Long> vectorClock = new LinkedHashMap<>();
    }
}
