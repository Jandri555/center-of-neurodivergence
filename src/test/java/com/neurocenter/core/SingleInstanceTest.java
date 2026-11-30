package com.neurocenter.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SingleInstanceTest {

    @TempDir
    Path tempDir;

    @Test
    void backgroundLaunchDoesNotRestoreExistingWindow() throws Exception {
        CountDownLatch activated = new CountDownLatch(1);
        try (SingleInstance first = SingleInstance.acquireOrActivate(tempDir)) {
            assertNotNull(first);
            first.setActivationHandler(activated::countDown);
            assertNull(SingleInstance.acquireOrActivate(tempDir, null, false),
                    "El inicio automático no puede abrir una segunda instancia.");
            assertFalse(activated.await(300, TimeUnit.MILLISECONDS),
                    "El inicio automático no debe mostrar la instancia que ya estaba abierta.");

            assertNull(SingleInstance.acquireOrActivate(tempDir));
            assertTrue(activated.await(2, TimeUnit.SECONDS),
                    "Un inicio normal sí debe recuperar la ventana existente.");
        }
    }

    @Test
    void secondLaunchActivatesExistingInstanceAndDoesNotAcquireAnotherLock() throws Exception {
        CountDownLatch activated = new CountDownLatch(1);
        AtomicInteger activations = new AtomicInteger();

        SingleInstance first = SingleInstance.acquireOrActivate(tempDir);
        assertNotNull(first, "La primera ejecución debe adquirir el bloqueo.");

        try {
            first.setActivationHandler(() -> {
                activations.incrementAndGet();
                activated.countDown();
            });

            SingleInstance second = SingleInstance.acquireOrActivate(tempDir);

            assertNull(second, "La segunda ejecución debe activar la primera y salir.");
            assertTrue(activated.await(2, TimeUnit.SECONDS),
                    "La instancia principal debe recibir la orden de activación.");
            assertEquals(1, activations.get());
        } finally {
            first.close();
        }

        try (SingleInstance replacement = SingleInstance.acquireOrActivate(tempDir)) {
            assertNotNull(replacement,
                    "Tras cerrar la instancia principal, una nueva ejecución debe poder adquirir el bloqueo.");
        }
    }
}
