package com.neurocenter.apps.agenda;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.neurocenter.api.services.ExternalTask;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Map;

/**
 * Guarda y recupera las entradas de la agenda en JSON.
 *
 * Cuando se activa la sincronización, cada cambio se registra además como una
 * operación inmutable en agenda-operations.jsonl. El JSON sigue siendo una
 * copia materializada para que la agenda de escritorio conserve su arranque simple.
 */
final class AgendaStore {

    private static final Type LIST_TYPE = new TypeToken<List<AgendaEntry>>() {}.getType();
    private static final Comparator<AgendaEntry> ORDER =
            Comparator.comparing((AgendaEntry e) -> e.time == null ? "" : e.time)
                    .thenComparing(e -> e.title == null ? "" : e.title.toLowerCase());

    /** Por fecha límite (las que no tienen hora, al final de su día) y luego por título. */
    private static final Comparator<AgendaEntry> BY_DEADLINE =
            Comparator.comparing((AgendaEntry e) -> e.localDate(), Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(e -> e.localTime(), Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(e -> e.title == null ? "" : e.title.toLowerCase());

    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final List<AgendaEntry> entries = new ArrayList<>();
    private final AgendaSyncJournal syncJournal;
    private Map<String, String> lastSavedState = new LinkedHashMap<>();

    AgendaStore(Path file) {
        this(file, null);
    }

    AgendaStore(Path file, String deviceName) {
        this.file = file;
        try {
            this.syncJournal = deviceName == null || deviceName.trim().isEmpty()
                    ? new AgendaSyncJournal(file)
                    : new AgendaSyncJournal(file, deviceName);
        } catch (IOException ex) {
            throw new UncheckedIOException("agenda.store.error.001", ex);
        }
    }

    synchronized void load() {
        entries.clear();
        if (Files.isRegularFile(file)) {
            try {
                List<AgendaEntry> loaded = gson.fromJson(new String(Files.readAllBytes(file), StandardCharsets.UTF_8), LIST_TYPE);
                if (loaded != null) entries.addAll(loaded);
            } catch (JsonParseException | IOException e) {
                // Archivo dañado: lo apartamos (no se pierde nada) y empezamos con la agenda vacía.
                try {
                    Files.move(file, file.resolveSibling("agenda.corrupto-" + System.currentTimeMillis() + ".json"));
                } catch (IOException ignored) {
                    // si ni siquiera se puede apartar, seguimos igualmente
                }
            }
        }

        if (syncJournal.isEnabled()) {
            // Solo completa una línea base local que se interrumpió durante la activación.
            if (syncJournal.needsBaseline()) syncJournal.enable(entries);
            if (!syncJournal.exportOperations().isEmpty()) {
                Map<String, AgendaEntry> localEntries = new LinkedHashMap<>();
                for (AgendaEntry entry : entries) localEntries.put(entry.id, entry);
                List<AgendaEntry> reconstructed = syncJournal.materialize();
                for (AgendaEntry entry : reconstructed) {
                    AgendaEntry local = localEntries.get(entry.id);
                    if (local != null) copyLocalReminderState(local, entry);
                }
                entries.clear();
                entries.addAll(reconstructed);
                writeSnapshot();
            }
        }
        if (repairStoredDates()) writeSnapshot();
        rememberSavedState();
    }

    /** Repair ISO dates in live entries only. Never rewrite historical operation IDs. */
    private boolean repairStoredDates() {
        boolean changed = false;
        Map<String, AgendaOperation> origins = null;
        for (AgendaEntry entry : entries) {
            if (AgendaDateFormat.isValidStored(entry.date)) continue;
            String repaired = AgendaDateFormat.repairIso(entry.date);
            if (Objects.equals(entry.date, repaired)) {
                System.err.println("Agenda invalid date retained; entryId=" + entry.id);
                continue;
            }
            if (origins == null) {
                origins = new LinkedHashMap<>();
                for (AgendaOperation op : syncJournal.exportLiveSnapshot()) origins.put(op.entryId, op);
            }
            AgendaOperation origin = origins.get(entry.id);
            System.err.println("Agenda ISO date repaired; entryId=" + entry.id
                    + "; originDevice=" + (origin == null ? "unknown" : origin.deviceId)
                    + "; originOperation=" + (origin == null ? "unknown" : origin.operationId));
            entry.date = repaired;
            if (syncJournal.isEnabled()) syncJournal.recordUpsert(entry);
            changed = true;
        }
        return changed;
    }

    private static void validateDate(AgendaEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (!AgendaDateFormat.isValidStored(entry.date)) {
            throw new IllegalArgumentException("agenda.sync.error.invalidDateOrOperation");
        }
    }

    /** Escritura segura: primero a un archivo temporal y luego se sustituye el original. */
    synchronized void save() {
        if (syncJournal.isEnabled()) recordChanges();
        writeSnapshot();
        rememberSavedState();
    }

    private void recordChanges() {
        Map<String, AgendaEntry> current = new LinkedHashMap<>();
        for (AgendaEntry entry : entries) {
            if (entry.id != null) current.put(entry.id, entry);
        }

        for (Map.Entry<String, AgendaEntry> item : current.entrySet()) {
            String previousJson = lastSavedState.get(item.getKey());
            String currentJson = gson.toJson(item.getValue().syncCopy());
            if (!currentJson.equals(previousJson)) syncJournal.recordUpsert(item.getValue());
        }
        for (String previousId : lastSavedState.keySet()) {
            if (!current.containsKey(previousId)) syncJournal.recordDelete(previousId);
        }
    }

    private void rememberSavedState() {
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (AgendaEntry entry : entries) {
            if (entry.id != null) snapshot.put(entry.id, gson.toJson(entry.syncCopy()));
        }
        lastSavedState = snapshot;
    }

    /** Los avisos ya mostrados son locales: cada dispositivo los gestiona por separado. */
    private static void copyLocalReminderState(AgendaEntry source, AgendaEntry target) {
        boolean sameSchedule = java.util.Objects.equals(source.type, target.type)
                && java.util.Objects.equals(AgendaDateFormat.repairIso(source.date),
                        AgendaDateFormat.repairIso(target.date))
                && java.util.Objects.equals(source.time, target.time)
                && source.remindDayBefore == target.remindDayBefore
                && source.remindCustom == target.remindCustom
                && source.remindBeforeMinutes == target.remindBeforeMinutes;
        if (!sameSchedule) return;

        target.remind = source.remind;
        target.notified = source.notified;
        target.notifiedDayBefore = source.notifiedDayBefore;
        target.notifiedCustom = source.notifiedCustom;
    }

    private void writeSnapshot() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, gson.toJson(entries, LIST_TYPE).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Activa la captura de operaciones y crea una línea base de la agenda existente. */
    synchronized void enableSync() {
        syncJournal.enable(entries);
        rememberSavedState();
    }

    synchronized boolean isSyncEnabled() {
        return syncJournal.isEnabled();
    }

    synchronized String syncDeviceId() {
        return syncJournal.deviceId();
    }

    synchronized String syncDeviceName() {
        return syncJournal.deviceName();
    }

    /** Registra el reloj de confirmación individual de un equipo vinculado. */
    synchronized void acknowledgePeer(String peerId, String peerName, Map<String, Long> peerClock) {
        syncJournal.acknowledgePeer(peerId, peerName, peerClock);
    }

    /** Equipos conocidos y operaciones que cada uno todavía tiene pendientes. */
    synchronized List<AgendaSyncJournal.PeerInfo> linkedPeers() {
        return syncJournal.linkedPeers();
    }

    /** Unlinks only the pairing; never deletes local Agenda entries. */
    synchronized boolean unlinkPeer(String deviceId) {
        return syncJournal.unlinkPeer(deviceId);
    }

    /** Whether this peer was previously synchronized with this device. */
    synchronized boolean knowsPeer(String deviceId) {
        return syncJournal.knowsPeer(deviceId);
    }

    /**
     * Causal live-state snapshot for first pairing. Contains at most one
     * upsert per current entry, no historical changes or deleted entries.
     */
    synchronized List<AgendaOperation> exportLiveSnapshot() {
        return syncJournal.exportLiveSnapshot();
    }

    /** Mark causal history as covered after a full snapshot was persisted. */
    synchronized void acceptSnapshotClock(Map<String, Long> clock) {
        syncJournal.acceptSnapshotClock(clock);
    }

    /**
     * A device deliberately paired afresh may supply a live task whose
     * historical causal counter has already been compacted locally.
     * Merge the ordinary snapshot first; for any still-missing task,
     * create a fresh LOCAL upsert so it can propagate to other PCs.
     * This is not a tombstone migration or an ID index.
     */
    synchronized void preserveMissingInitialEntries(List<AgendaOperation> snapshot) {
        if (snapshot == null || snapshot.isEmpty()) return;
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (AgendaEntry entry : entries) {
            if (entry.id != null) existing.add(entry.id);
        }
        boolean imported = false;
        for (AgendaOperation version : snapshot) {
            if (version == null || !version.isAcceptableForSync()
                    || !AgendaOperation.UPSERT.equals(version.type)
                    || version.entry == null || version.entry.id == null
                    || !existing.add(version.entry.id)) continue;
            AgendaEntry repaired = version.entry.syncCopy();
            repaired.date = AgendaDateFormat.repairIso(repaired.date);
            validateDate(repaired);
            syncJournal.recordUpsert(repaired);
            imported = true;
        }
        if (!imported) return;
        entries.clear();
        entries.addAll(syncJournal.materialize());
        repairStoredDates();
        writeSnapshot();
        rememberSavedState();
    }

    synchronized int pendingOperationsForPeer(String peerId) {
        return syncJournal.pendingOperationsForPeer(peerId);
    }

    /** Estado causal que se comparte durante el protocolo de sincronización. */
    synchronized Map<String, Long> syncVectorClock() {
        return syncJournal.vectorClock();
    }

    /** Historial completo, listo para intercambiar por USB o Bluetooth. */
    synchronized List<AgendaOperation> exportOperations() {
        return syncJournal.exportOperations();
    }

    /** Exporta operaciones posteriores al reloj causal conocido por el otro dispositivo. */
    synchronized List<AgendaOperation> exportOperationsAfter(Map<String, Long> remoteClock) {
        return syncJournal.exportOperationsAfter(remoteClock);
    }

    /** Incorpora operaciones remotas y reconstruye el estado sin generar operaciones locales duplicadas. */
    synchronized void mergeOperations(List<AgendaOperation> incoming) {
        if (!syncJournal.isEnabled() || syncJournal.needsBaseline()) {
            throw new IllegalStateException("agenda.store.error.002");
        }
        Map<String, AgendaEntry> localEntries = new LinkedHashMap<>();
        for (AgendaEntry entry : entries) localEntries.put(entry.id, entry);
        syncJournal.mergeOperations(incoming);
        List<AgendaEntry> reconstructed = syncJournal.materialize();
        for (AgendaEntry entry : reconstructed) {
            AgendaEntry local = localEntries.get(entry.id);
            if (local != null) copyLocalReminderState(local, entry);
        }
        entries.clear();
        entries.addAll(reconstructed);
        repairStoredDates();
        writeSnapshot();
        rememberSavedState();
    }


    /** Upsert idempotente de tareas externas, protegido por el mismo bloqueo que usa la agenda. */
    synchronized int importExternalTasks(String source, List<ExternalTask> tasks) {
        if (source == null || source.isBlank()) throw new IllegalArgumentException("agenda.store.error.003");
        Objects.requireNonNull(tasks, "tasks");
        int changed = 0;
        for (ExternalTask task : tasks) {
            Objects.requireNonNull(task, "task");
            AgendaEntry existing = entries.stream()
                    .filter(item -> source.equals(item.externalSource)
                            && task.externalId().equals(item.externalId))
                    .findFirst().orElse(null);
            if (existing == null) {
                existing = new AgendaEntry();
                existing.externalSource = source;
                existing.externalId = task.externalId();
                entries.add(existing);
            }
            existing.type = AgendaEntry.TASK;
            existing.title = task.title();
            existing.date = task.dueDate() == null ? null : AgendaDateFormat.store(task.dueDate());
            existing.time = task.dueTime() == null ? null : task.dueTime().toString();
            existing.notes = task.notes();
            existing.done = task.completed();
            changed++;
        }
        if (changed > 0) save();
        return changed;
    }

    synchronized List<AgendaEntry> all() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    synchronized List<AgendaEntry> on(LocalDate day) {
        List<AgendaEntry> result = new ArrayList<>();
        for (AgendaEntry entry : entries) {
            if (day.equals(entry.localDate())) result.add(entry);
        }
        result.sort(ORDER);
        return Collections.unmodifiableList(result);
    }

    /** Todas las tareas sin hacer, la de fecha límite más cercana primero. */
    synchronized List<AgendaEntry> pendingTasks() {
        List<AgendaEntry> result = new ArrayList<>();
        for (AgendaEntry entry : entries) {
            if (!entry.isEvent() && !entry.done) result.add(entry);
        }
        result.sort(BY_DEADLINE);
        return Collections.unmodifiableList(result);
    }

    synchronized void add(AgendaEntry entry) {
        validateDate(entry);
        entries.add(entry);
    }

    synchronized void replace(AgendaEntry existing, AgendaEntry updated) {
        validateDate(updated);
        int index = entries.indexOf(existing);
        if (index >= 0) entries.set(index, updated);
    }

    synchronized void remove(AgendaEntry entry) {
        entries.remove(entry);
    }
}
