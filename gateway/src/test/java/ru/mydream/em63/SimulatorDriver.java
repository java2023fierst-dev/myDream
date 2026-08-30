package ru.mydream.em63;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import ru.mydream.em63.simulator.MachineSimulator;

/**
 * Выполняет действие клиента, параллельно прокручивая симулятор машины.
 *
 * <p>Обмен по EUROMAP 63 двусторонний и блокирующий: клиент кладёт файл-запрос и
 * ждёт ответа. В тестах обе стороны живут в одном процессе, поэтому симулятор
 * нужно обслуживать из другого потока, иначе клиент дождётся только таймаута.
 */
final class SimulatorDriver {

    private SimulatorDriver() {
    }

    static <T> T drive(MachineSimulator simulator, Callable<T> action) {
        return drive(simulator, action, 5_000L);
    }

    static <T> T drive(MachineSimulator simulator, Callable<T> action, long timeoutMillis) {
        AtomicReference<T> result = new AtomicReference<T>();
        AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

        Thread worker = new Thread(() -> {
            try {
                result.set(action.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "em63-test-client");
        worker.start();

        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (worker.isAlive() && System.nanoTime() < deadline) {
            simulator.processPendingSessions();
            sleep(10L);
        }

        try {
            worker.join(1_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }

        Throwable error = failure.get();
        if (error instanceof RuntimeException) {
            throw (RuntimeException) error;
        }
        if (error != null) {
            throw new IllegalStateException(error);
        }
        return result.get();
    }

    static void drive(MachineSimulator simulator, Runnable action) {
        drive(simulator, () -> {
            action.run();
            return null;
        });
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
