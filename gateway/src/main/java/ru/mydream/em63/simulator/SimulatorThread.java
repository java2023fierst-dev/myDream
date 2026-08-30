package ru.mydream.em63.simulator;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Фоновый запуск симулятора: обработка запросов и генерация циклов. */
public final class SimulatorThread {

    private final MachineSimulator simulator;
    private final long cyclePeriodMillis;
    private final long pollPeriodMillis;
    private final CountDownLatch stop = new CountDownLatch(1);
    private Thread thread;

    public SimulatorThread(MachineSimulator simulator, long cyclePeriodMillis) {
        this(simulator, cyclePeriodMillis, 50L);
    }

    public SimulatorThread(MachineSimulator simulator, long cyclePeriodMillis, long pollPeriodMillis) {
        this.simulator = simulator;
        this.cyclePeriodMillis = cyclePeriodMillis;
        this.pollPeriodMillis = pollPeriodMillis;
    }

    public MachineSimulator getSimulator() {
        return simulator;
    }

    public void start() {
        thread = new Thread(this::loop, "em63-simulator");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        stop.countDown();
        if (thread != null) {
            try {
                thread.join(5_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Подождать остановки; возвращает {@code true}, если симулятор остановлен. */
    public boolean await(long timeoutMillis) {
        try {
            return stop.await(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private void loop() {
        long nextCycle = System.nanoTime() + cyclePeriodMillis * 1_000_000L;
        while (stop.getCount() > 0) {
            simulator.processPendingSessions();
            simulator.tickTimeReports();
            if (System.nanoTime() >= nextCycle) {
                simulator.runCycle();
                nextCycle = System.nanoTime() + cyclePeriodMillis * 1_000_000L;
            }
            if (await(pollPeriodMillis)) {
                return;
            }
        }
    }
}
