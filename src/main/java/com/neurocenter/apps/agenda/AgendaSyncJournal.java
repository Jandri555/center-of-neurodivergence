package com.neurocenter.apps.agenda;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Historial append-only de operaciones de Agenda.
 *
 * <p>El transporte (USB/Bluetooth) solo intercambia operaciones. Este componente
 * se encarga de deduplicarlas, mantener el reloj causal y reconstruir el estado.</p>
 *
 * <p>Las operaciones se conservan en el dispositivo para que una sincronización
 * interrumpida pueda reintentarse. Solo se compactan las versiones obsoletas
 * confirmadas por TODOS los dispositivos vinculados. Se conservan las últimas
 * versiones causales y los borrados (tombstones) para nuevos dispositivos.</p>
 */
final class AgendaSyncJournal {

    private static final Comparator<AgendaOperation> ORDER =
            Comparator.comparingLong((AgendaOperation op) -> op.lamport)
                    .thenComparing(op -> op.deviceId)
                    .thenComparingLong(op -> op.counter);

    private final Path operationsFile;
    private final Path metadataFile;
    private final Gson gson = new GsonBuilder().create();
    private final List<AgendaOperation> operations = new ArrayList<>();
    private final Set<String> knownOperationIds = new LinkedHashSet<>();
    private final Metadata metadata;

    private static final class PeerState {
        String deviceId;
        String deviceName;
        long firstSeenAt;
        long lastSeenAt;
        Map<String, Long> acknowledgedVectorClock = new LinkedHashMap<>();
    }

    static final class PeerInfo {
        final String deviceId;
        final String deviceName;
        final long firstSeenAt;
        final long lastSeenAt;
        final Map<String, Long> acknowledgedVectorClock;
        final int pendingOperations;

        PeerInfo(PeerState peer, int pendingOperations) {
            this.deviceId = peer.deviceId;
            this.deviceName = peer.deviceName;
            this.firstSeenAt = peer.firstSeenAt;
            this.lastSeenAt = peer.lastSeenAt;
            this.acknowledgedVectorClock = java.util.Collections.unmodifiableMap(
                    new LinkedHashMap<>(peer.acknowledgedVectorClock));
            this.pendingOperations = pendingOperations;
        }
    }

    private static final class Metadata {
        String deviceId = UUID.randomUUID().toString();
        String deviceName;
        boolean enabled;
        boolean baselineComplete;
        long lamport;
        Map<String, Long> vectorClock = new LinkedHashMap<>();
        // Persistent causal frontier for discarded operations, preventing
        // a disconnected peer from resurrecting an already-delivered delete.
        Map<String, Long> compactedVectorClock = new LinkedHashMap<>();
        // Identity-only tombstone index: old copied tasks cannot be
        // resurrected by a newly paired PC after its deletion was compacted.
        Set<String> retiredEntryIds = new LinkedHashSet<>();
        Map<String, PeerState> peers = new LinkedHashMap<>();
    }

    AgendaSyncJournal(Path agendaFile) throws IOException {
        this(agendaFile, defaultDeviceName());
    }

    AgendaSyncJournal(Path agendaFile, String deviceName) throws IOException {
        Path parent = agendaFile.toAbsolutePath().getParent();
        if (parent == null) throw new IOException("No se pudo resolver la carpeta de la agenda.");
        this.operationsFile = parent.resolve("agenda-operations.jsonl");
        this.metadataFile = parent.resolve("agenda-sync.json");
        this.metadata = loadMetadata();
        if (metadata.deviceName == null || metadata.deviceName.trim().isEmpty()) {
            metadata.deviceName = deviceName == null || deviceName.trim().isEmpty()
                    ? defaultDeviceName() : deviceName.trim();
        }
        loadOperations();
        // Reclaim previously acknowledged history even if no device is
        // connected this time; the per-PC acknowledgements are persisted.
        compactAcknowledgedHistory();
        saveMetadata();
    }

    private static String defaultDeviceName() {
        String name = System.getenv("COMPUTERNAME");
        if (name == null || name.trim().isEmpty()) name = System.getenv("HOSTNAME");
        if (name == null || name.trim().isEmpty()) name = System.getProperty("user.name", "Equipo");
        return name == null || name.trim().isEmpty() ? "Equipo" : name.trim();
    }

    synchronized boolean isEnabled() {
        return metadata.enabled;
    }

    synchronized boolean knowsPeer(String peerId) {
        return peerId != null && metadata.peers.containsKey(peerId);
    }

    synchronized String deviceId() {
        return metadata.deviceId;
    }

    synchronized String deviceName() {
        return metadata.deviceName;
    }

    /**
     * Persiste lo que un equipo remoto confirma conocer. El reloj se guarda
     * por peer, nunca como un único "último sincronizado" global.
     *
     * La compactación elimina únicamente operaciones obsoletas que todos los
     * peers actuales confirman conocer. Los estados finales y tombstones se
     * conservan para que un equipo vinculado más tarde sincronice correctamente.
     */
    synchronized void acknowledgePeer(String peerId, String peerName, Map<String, Long> peerClock) {
        if (peerId == null || peerId.trim().isEmpty()
                || peerId.equals(metadata.deviceId)) return;

        boolean newPeer = !metadata.peers.containsKey(peerId);
        PeerState peer = metadata.peers.computeIfAbsent(peerId, ignored -> {
            PeerState created = new PeerState();
            created.deviceId = peerId;
            created.firstSeenAt = System.currentTimeMillis();
            return created;
        });
        if (peer.acknowledgedVectorClock == null) {
            peer.acknowledgedVectorClock = new LinkedHashMap<>();
        }
        boolean renamed = false;
        if (peerName != null && !peerName.trim().isEmpty()
                && !peerName.trim().equals(peer.deviceName)) {
            peer.deviceName = peerName.trim();
            renamed = true;
        }

        // Continuous sessions exchange clocks every 350 ms. Rewriting
        // agenda-sync.json and scanning the entire history each round,
        // even with no new ACK, causes unnecessary disk and CPU usage.
        boolean advanced = false;
        if (peerClock != null) {
            for (Map.Entry<String, Long> entry : peerClock.entrySet()) {
                String device = entry.getKey();
                Long counter = entry.getValue();
                if (device == null || counter == null || counter < 0) continue;
                long current = peer.acknowledgedVectorClock.getOrDefault(device, 0L);
                if (counter > current) {
                    peer.acknowledgedVectorClock.put(device, counter);
                    advanced = true;
                }
            }
        }
        long now = System.currentTimeMillis();
        boolean refreshLastSeen = now - peer.lastSeenAt >= 60_000L;
        peer.lastSeenAt = now;
        if (newPeer || renamed || advanced || refreshLastSeen) saveMetadataUnchecked();
        if (advanced) compactAcknowledgedHistory();
    }

    synchronized int pendingOperationsForPeer(String peerId) {
        PeerState peer = metadata.peers.get(peerId);
        Map<String, Long> acknowledged = peer == null || peer.acknowledgedVectorClock == null
                ? java.util.Collections.emptyMap() : peer.acknowledgedVectorClock;
        int pending = 0;
        for (AgendaOperation operation : operations) {
            if (operation.counter > acknowledged.getOrDefault(operation.deviceId, 0L)) pending++;
        }
        return pending;
    }

    synchronized List<PeerInfo> linkedPeers() {
        List<PeerInfo> result = new ArrayList<>();
        for (PeerState peer : metadata.peers.values()) {
            if (peer == null) continue;
            result.add(new PeerInfo(peer, pendingOperationsForPeer(peer.deviceId)));
        }
        result.sort(Comparator.comparing(
                peer -> peer.deviceName == null ? peer.deviceId : peer.deviceName,
                String.CASE_INSENSITIVE_ORDER));
        return java.util.Collections.unmodifiableList(result);
    }

    /**
     * Activa el historial y crea una línea base con las entradas que ya existían.
     * No altera ni borra el archivo de agenda existente.
     */
    synchronized boolean needsBaseline() {
        return metadata.enabled && !metadata.baselineComplete;
    }

    synchronized void enable(List<AgendaEntry> currentEntries) {
        if (!metadata.enabled) {
            metadata.enabled = true;
            metadata.baselineComplete = false;
            saveMetadataUnchecked();
        }
        if (metadata.baselineComplete) return;

        // The baseline only captures entries that existed on this device when
        // sync was enabled. Imported remote entries must never become local writes.
        for (AgendaEntry entry : currentEntries) {
            if (entry == null || entry.id == null || entry.id.trim().isEmpty()) continue;
            boolean alreadySeeded = operations.stream().anyMatch(operation ->
                    metadata.deviceId.equals(operation.deviceId)
                            && AgendaOperation.UPSERT.equals(operation.type)
                            && entry.id.equals(operation.entryId));
            if (!alreadySeeded) recordUpsert(entry);
        }
        metadata.baselineComplete = true;
        saveMetadataUnchecked();
    }

    synchronized void recordUpsert(AgendaEntry entry) {
        if (!metadata.enabled || entry == null || entry.id == null || entry.id.trim().isEmpty()) return;
        appendNewOperation(AgendaOperation.UPSERT, entry.id, entry);
    }

    synchronized void recordDelete(String entryId) {
        if (!metadata.enabled || entryId == null || entryId.trim().isEmpty()) return;
        appendNewOperation(AgendaOperation.DELETE, entryId, null);
    }

    private void appendNewOperation(String type, String entryId, AgendaEntry entry) {
        long counter = metadata.vectorClock.getOrDefault(metadata.deviceId, 0L) + 1L;
        long lamport = metadata.lamport + 1L;
        Map<String, Long> clock = new LinkedHashMap<>(metadata.vectorClock);
        clock.put(metadata.deviceId, counter);

        AgendaOperation operation = new AgendaOperation(
                metadata.deviceId + ":" + counter,
                metadata.deviceId,
                counter,
                lamport,
                type,
                entryId,
                entry,
                clock);

        append(operation);
        operations.add(operation);
        knownOperationIds.add(operation.operationId);
        metadata.vectorClock = clock;
        metadata.lamport = lamport;
        saveMetadataUnchecked();
    }

    /** Devuelve el historial completo para que el intercambio pueda reintentarse. */
    synchronized List<AgendaOperation> exportOperations() {
        List<AgendaOperation> copy = new ArrayList<>(operations.size());
        for (AgendaOperation operation : operations) {
            copy.add(gson.fromJson(gson.toJson(operation), AgendaOperation.class));
        }
        return java.util.Collections.unmodifiableList(copy);
    }

    /**
     * Exporta únicamente las operaciones que el dispositivo remoto todavía no
     * conoce según el reloj causal que anunció en el último intercambio.
     */
    synchronized List<AgendaOperation> exportOperationsAfter(Map<String, Long> remoteClock) {
        Map<String, Long> known = remoteClock == null ? java.util.Collections.emptyMap() : remoteClock;
        List<AgendaOperation> result = new ArrayList<>();
        for (AgendaOperation operation : operations) {
            if (operation.counter > known.getOrDefault(operation.deviceId, 0L)) {
                result.add(gson.fromJson(gson.toJson(operation), AgendaOperation.class));
            }
        }
        return java.util.Collections.unmodifiableList(result);
    }

    /**
     * Incorpora operaciones de otro dispositivo. Es idempotente: repetir un lote
     * no duplica órdenes ni cambia el resultado.
     */
    synchronized void mergeOperations(List<AgendaOperation> incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        // Index once for the incoming batch: initial pairing may include
        // thousands of live records, but no historical action log.
        Map<String, List<AgendaOperation>> byEntry = new LinkedHashMap<>();
        for (AgendaOperation existing : operations) {
            byEntry.computeIfAbsent(existing.entryId, ignored -> new ArrayList<>()).add(existing);
        }
        Set<String> seenIds = new LinkedHashSet<>(knownOperationIds);
        List<AgendaOperation> accepted = new ArrayList<>();
        List<AgendaOperation> retired = new ArrayList<>();

        for (AgendaOperation operation : incoming) {
            if (operation == null || !operation.isValid()
                    || seenIds.contains(operation.operationId)) continue;
            if (operation.counter <= metadata.compactedVectorClock
                    .getOrDefault(operation.deviceId, 0L)) continue;
            if (metadata.retiredEntryIds.contains(operation.entryId)) {
                retired.add(operation);
                continue;
            }
            if (byEntry.getOrDefault(operation.entryId, List.of()).stream()
                    .anyMatch(current -> happensBefore(operation, current))) continue;

            accepted.add(operation);
            seenIds.add(operation.operationId);
            byEntry.computeIfAbsent(operation.entryId, ignored -> new ArrayList<>())
                    .add(operation);
        }

        // ONE durable append+fsync for a whole snapshot, rather than one
        // open/fsync per current task. Do not commit memory before disk.
        if (!accepted.isEmpty()) appendBatch(accepted);

        for (AgendaOperation operation : accepted) {
            operations.add(operation);
            knownOperationIds.add(operation.operationId);
            mergeClock(operation.vectorClock);
            metadata.vectorClock.merge(operation.deviceId, operation.counter, Math::max);
            metadata.lamport = Math.max(metadata.lamport, operation.lamport);
        }
        for (AgendaOperation operation : retired) {
            // Remember rejected causal versions so the peer will not
            // replay deleted tasks indefinitely.
            mergeClock(operation.vectorClock);
            metadata.vectorClock.merge(operation.deviceId, operation.counter, Math::max);
            metadata.compactedVectorClock.merge(operation.deviceId, operation.counter, Math::max);
            metadata.lamport = Math.max(metadata.lamport, operation.lamport);
        }
        if (!accepted.isEmpty() || !retired.isEmpty()) saveMetadataUnchecked();
    }

    /**
     * Retain live state heads and any changes still needed by an offline peer.
     * Once EVERY registered peer has ACKed the entire history of a deleted
     * item, its tombstone and superseded versions can be dropped completely:
     * a newly paired PC gets a live snapshot, not historical deletions.
     */
    private void compactAcknowledgedHistory() {
        if (metadata.peers.isEmpty() || operations.isEmpty()) return;

        Map<String, List<AgendaOperation>> byEntry = new LinkedHashMap<>();
        for (AgendaOperation operation : operations) {
            byEntry.computeIfAbsent(operation.entryId, ignored -> new ArrayList<>()).add(operation);
        }

        // Compute causal winners ONCE per item. The old implementation
        // recalculated a quadratic winner scan for every historic version.
        Map<String, AgendaOperation> winnerByEntry = new LinkedHashMap<>();
        Set<String> fullyAcknowledgedDeletions = new LinkedHashSet<>();
        for (Map.Entry<String, List<AgendaOperation>> entry : byEntry.entrySet()) {
            List<AgendaOperation> history = entry.getValue();
            AgendaOperation latest = winner(history);
            winnerByEntry.put(entry.getKey(), latest);
            if (latest != null && AgendaOperation.DELETE.equals(latest.type)
                    && history.stream().allMatch(this::acknowledgedByAll)) {
                fullyAcknowledgedDeletions.add(entry.getKey());
            }
        }

        List<AgendaOperation> retained = new ArrayList<>();
        List<AgendaOperation> removed = new ArrayList<>();
        for (AgendaOperation operation : operations) {
            AgendaOperation latest = winnerByEntry.get(operation.entryId);
            boolean superseded = acknowledgedByAll(operation)
                    && latest != operation
                    && latest != null
                    && acknowledgedByAll(latest);
            if (superseded || fullyAcknowledgedDeletions.contains(operation.entryId)) {
                removed.add(operation);
            } else {
                retained.add(operation);
            }
        }
        if (removed.isEmpty()) return;

        // Persist the causal frontier BEFORE removing the corresponding
        // operation records. A crash between these writes can leave extra
        // operations (safe), never a pruned file with a missing frontier.
        try {
            metadata.retiredEntryIds.addAll(fullyAcknowledgedDeletions);
            for (AgendaOperation operation : removed) {
                metadata.compactedVectorClock.merge(
                        operation.deviceId, operation.counter, Math::max);
            }
            saveMetadata();
            rewriteOperations(retained);
            operations.clear();
            operations.addAll(retained);
            knownOperationIds.clear();
            for (AgendaOperation operation : retained) knownOperationIds.add(operation.operationId);
        } catch (IOException ex) {
            // Sync has succeeded; failure to reclaim disk space must not
            // interrupt it or risk losing the non-compacted journal.
            System.err.println("Could not compact Agenda sync history: " + ex.getMessage());
        }
    }

    private boolean acknowledgedByAll(AgendaOperation operation) {
        return metadata.peers.values().stream().allMatch(peer ->
                peer != null && peer.acknowledgedVectorClock != null
                        && peer.acknowledgedVectorClock.getOrDefault(
                        operation.deviceId, 0L) >= operation.counter);
    }

    /** Live item states with causal provenance, never old actions/tombstones. */
    synchronized List<AgendaOperation> exportLiveSnapshot() {
        Map<String, List<AgendaOperation>> byEntry = new LinkedHashMap<>();
        for (AgendaOperation op : operations) {
            byEntry.computeIfAbsent(op.entryId, ignored -> new ArrayList<>()).add(op);
        }
        List<AgendaOperation> result = new ArrayList<>();
        for (List<AgendaOperation> history : byEntry.values()) {
            AgendaOperation latest = winner(history);
            if (latest != null && AgendaOperation.UPSERT.equals(latest.type)) {
                result.add(gson.fromJson(gson.toJson(latest), AgendaOperation.class));
            }
        }
        return java.util.Collections.unmodifiableList(result);
    }

    private static AgendaOperation winner(List<AgendaOperation> history) {
        // Incremental maximal causal heads: O(versions * concurrent_heads).
        // Ordinary sequential editing has just one head, instead of an
        // O(versions^2) pairwise comparison of all past edits.
        List<AgendaOperation> heads = new ArrayList<>();
        for (AgendaOperation op : history) {
            boolean dominated = false;
            for (AgendaOperation head : heads) {
                if (happensBefore(op, head)) {
                    dominated = true;
                    break;
                }
            }
            if (dominated) continue;
            heads.removeIf(head -> happensBefore(head, op));
            heads.add(op);
        }
        // A concurrent delete always beats an upsert.
        List<AgendaOperation> deletes = new ArrayList<>();
        for (AgendaOperation op : heads) {
            if (AgendaOperation.DELETE.equals(op.type)) deletes.add(op);
        }
        return (deletes.isEmpty() ? heads : deletes).stream().max(ORDER).orElse(null);
    }

    /** IDs deleted on this hub, including compacted tombstones. */
    synchronized List<String> rejectedSnapshotEntries(List<AgendaOperation> snapshot) {
        if (snapshot == null || snapshot.isEmpty()) return List.of();
        Set<String> deleted = new LinkedHashSet<>(metadata.retiredEntryIds);
        Map<String, List<AgendaOperation>> byEntry = new LinkedHashMap<>();
        for (AgendaOperation op : operations) {
            byEntry.computeIfAbsent(op.entryId, ignored -> new ArrayList<>()).add(op);
        }
        for (Map.Entry<String, List<AgendaOperation>> entry : byEntry.entrySet()) {
            AgendaOperation latest = winner(entry.getValue());
            if (latest != null && AgendaOperation.DELETE.equals(latest.type)) {
                deleted.add(entry.getKey());
            }
        }
        Set<String> rejected = new LinkedHashSet<>();
        for (AgendaOperation op : snapshot) {
            if (op != null && deleted.contains(op.entryId)) rejected.add(op.entryId);
        }
        return List.copyOf(rejected);
    }

    /** Discard copied obsolete entries during first pairing. No migration. */
    synchronized void retireEntries(List<String> rejected) {
        if (rejected == null || rejected.isEmpty()) return;
        Set<String> ids = new LinkedHashSet<>();
        for (String id : rejected) {
            if (id != null && !id.isBlank()) ids.add(id);
        }
        if (ids.isEmpty()) return;
        List<AgendaOperation> retained = new ArrayList<>();
        List<AgendaOperation> removed = new ArrayList<>();
        for (AgendaOperation op : operations) {
            (ids.contains(op.entryId) ? removed : retained).add(op);
        }
        try {
            metadata.retiredEntryIds.addAll(ids);
            for (AgendaOperation op : removed) {
                metadata.compactedVectorClock.merge(op.deviceId, op.counter, Math::max);
            }
            saveMetadata();
            if (!removed.isEmpty()) {
                rewriteOperations(retained);
                operations.clear();
                operations.addAll(retained);
                knownOperationIds.clear();
                for (AgendaOperation op : retained) knownOperationIds.add(op.operationId);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("No se pudo descartar una tarea obsoleta al vincular el PC.", ex);
        }
    }

    private void rewriteOperations(List<AgendaOperation> retained) throws IOException {
        Files.createDirectories(operationsFile.getParent());
        Path temporary = operationsFile.resolveSibling(operationsFile.getFileName() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                for (AgendaOperation operation : retained) {
                    byte[] data = (gson.toJson(operation) + "\n").getBytes(StandardCharsets.UTF_8);
                    ByteBuffer buffer = ByteBuffer.wrap(data);
                    while (buffer.hasRemaining()) channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, operationsFile,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // If atomic replacement is unavailable, do not overwrite the old
            // journal with a non-atomic in-place rewrite.
            Files.deleteIfExists(temporary);
        }
    }

    synchronized List<AgendaEntry> materialize() {
        Map<String, List<AgendaOperation>> byEntry = new LinkedHashMap<>();
        for (AgendaOperation operation : operations) {
            byEntry.computeIfAbsent(operation.entryId, ignored -> new ArrayList<>()).add(operation);
        }

        List<AgendaEntry> result = new ArrayList<>();
        for (List<AgendaOperation> history : byEntry.values()) {
            AgendaOperation latest = winner(history);
            if (latest != null && AgendaOperation.UPSERT.equals(latest.type)) {
                result.add(latest.entry.copy());
            }
        }
        return result;
    }

    synchronized Map<String, Long> vectorClock() {
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(metadata.vectorClock));
    }

    /**
     * A full snapshot proves the sender's entire causal clock is represented
     * by the transferred current state, including its discarded deletions.
     * This must run only AFTER the snapshot was durably applied.
     */
    synchronized void acceptSnapshotClock(Map<String, Long> clock) {
        if (clock == null || clock.isEmpty()) return;
        mergeClock(clock);
        saveMetadataUnchecked();
    }

    private void mergeClock(Map<String, Long> incoming) {
        if (incoming == null) return;
        incoming.forEach((device, counter) -> {
            if (device != null && counter != null && counter >= 0) {
                metadata.vectorClock.merge(device, counter, Math::max);
            }
        });
    }

    /** Devuelve true si todos los cambios conocidos por before están incluidos en after. */
    private static boolean happensBefore(AgendaOperation before, AgendaOperation after) {
        boolean strictlyEarlier = false;
        Set<String> devices = new LinkedHashSet<>(before.vectorClock.keySet());
        devices.addAll(after.vectorClock.keySet());
        for (String device : devices) {
            long a = before.vectorClock.getOrDefault(device, 0L);
            long b = after.vectorClock.getOrDefault(device, 0L);
            if (a > b) return false;
            if (a < b) strictlyEarlier = true;
        }
        return strictlyEarlier;
    }

    private Metadata loadMetadata() throws IOException {
        if (!Files.isRegularFile(metadataFile)) return new Metadata();
        try {
            Metadata loaded = gson.fromJson(new String(Files.readAllBytes(metadataFile), StandardCharsets.UTF_8), Metadata.class);
            if (loaded == null) throw new IOException("El archivo de sincronización está vacío.");
            if (loaded.deviceId == null || loaded.deviceId.trim().isEmpty()) loaded.deviceId = UUID.randomUUID().toString();
            if (loaded.vectorClock == null) loaded.vectorClock = new LinkedHashMap<>();
            if (loaded.compactedVectorClock == null) loaded.compactedVectorClock = new LinkedHashMap<>();
            if (loaded.retiredEntryIds == null) loaded.retiredEntryIds = new LinkedHashSet<>();
            if (loaded.peers == null) loaded.peers = new LinkedHashMap<>();
            for (Map.Entry<String, PeerState> item : loaded.peers.entrySet()) {
                PeerState peer = item.getValue();
                if (peer == null) {
                    peer = new PeerState();
                    peer.deviceId = item.getKey();
                    item.setValue(peer);
                }
                if (peer.deviceId == null) peer.deviceId = item.getKey();
                if (peer.acknowledgedVectorClock == null) {
                    peer.acknowledgedVectorClock = new LinkedHashMap<>();
                }
            }
            return loaded;
        } catch (JsonParseException ex) {
            throw new IOException("El archivo de configuración de sincronización está dañado.", ex);
        }
    }

    private void loadOperations() throws IOException {
        if (!Files.isRegularFile(operationsFile)) return;
        String raw = new String(Files.readAllBytes(operationsFile), StandardCharsets.UTF_8);
        // Una interrupción durante el último append puede dejar una línea final
        // incompleta. Solo se descarta ese fragmento; las líneas confirmadas se conservan.
        if (!raw.isEmpty() && !raw.endsWith("\n") && !raw.endsWith("\r")) {
            int lastBreak = Math.max(raw.lastIndexOf('\n'), raw.lastIndexOf('\r'));
            raw = lastBreak >= 0 ? raw.substring(0, lastBreak + 1) : "";
            Files.write(operationsFile, raw.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }
        String[] lines = raw.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            try {
                AgendaOperation operation = gson.fromJson(line, AgendaOperation.class);
                if (operation == null || !operation.isValid()) {
                    throw new IOException("Operación inválida en la línea " + (i + 1) + ".");
                }
                // A crash between saving the compact deletion index and
                // rewriting the journal may leave a redundant old line. The
                // durable deletion index remains authoritative on restart.
                if (metadata.retiredEntryIds.contains(operation.entryId)) continue;
                if (knownOperationIds.add(operation.operationId)) {
                    operations.add(operation);
                    mergeClock(operation.vectorClock);
                    metadata.vectorClock.merge(operation.deviceId, operation.counter, Math::max);
                    metadata.lamport = Math.max(metadata.lamport, operation.lamport);
                }
            } catch (JsonParseException ex) {
                throw new IOException("Historial de sincronización dañado en la línea " + (i + 1) + ".", ex);
            }
        }
    }

    private void appendBatch(List<AgendaOperation> batch) {
        if (batch.isEmpty()) return;
        try {
            Files.createDirectories(operationsFile.getParent());
            try (FileChannel channel = FileChannel.open(operationsFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                for (AgendaOperation operation : batch) {
                    byte[] bytes = (gson.toJson(operation) + "\n").getBytes(StandardCharsets.UTF_8);
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) channel.write(buffer);
                }
                channel.force(true);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("No se pudo guardar el lote de sincronización.", ex);
        }
    }

    private void append(AgendaOperation operation) {
        try {
            Files.createDirectories(operationsFile.getParent());
            byte[] bytes = (gson.toJson(operation) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(operationsFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("No se pudo escribir el historial de sincronización.", ex);
        }
    }

    private void saveMetadataUnchecked() {
        try {
            saveMetadata();
        } catch (IOException ex) {
            throw new UncheckedIOException("No se pudo guardar el estado de sincronización.", ex);
        }
    }

    private void saveMetadata() throws IOException {
        Files.createDirectories(metadataFile.getParent());
        Path temporary = metadataFile.resolveSibling(metadataFile.getFileName() + ".tmp");
        Files.write(temporary, gson.toJson(metadata).getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(temporary, metadataFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(temporary, metadataFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
