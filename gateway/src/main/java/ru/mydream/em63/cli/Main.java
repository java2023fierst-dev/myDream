package ru.mydream.em63.cli;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;

import ru.mydream.em63.client.Em63Client;
import ru.mydream.em63.config.GatewayConfig;
import ru.mydream.em63.config.MachineConfig;
import ru.mydream.em63.model.ParameterInfo;
import ru.mydream.em63.publish.BufferedPublisher;
import ru.mydream.em63.publish.JsonlPublisher;
import ru.mydream.em63.publish.MqttPublisher;
import ru.mydream.em63.publish.Publisher;
import ru.mydream.em63.runner.MachineCollector;
import ru.mydream.em63.simulator.MachineSimulator;
import ru.mydream.em63.simulator.SimulatorThread;

/** Командный интерфейс шлюза. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        if (args.length == 0) {
            usage();
            return 2;
        }
        Map<String, String> options = parseOptions(args);
        String command = args[0];

        try {
            if ("run".equals(command)) {
                return commandRun(options);
            }
            if ("connect".equals(command)) {
                return commandConnect(options);
            }
            if ("getid".equals(command)) {
                return commandGetId(options);
            }
            if ("simulate".equals(command)) {
                return commandSimulate(options);
            }
            usage();
            return 2;
        } catch (RuntimeException error) {
            System.err.println("ошибка: " + error.getMessage());
            return 1;
        }
    }

    private static int commandRun(Map<String, String> options) {
        String configPath = required(options, "config");
        GatewayConfig config = GatewayConfig.load(Paths.get(configPath));

        if (config.getMachines().isEmpty()) {
            System.err.println("в конфигурации не описано ни одной машины");
            return 2;
        }

        Publisher publisher = buildPublisher(config);
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown, "em63-shutdown"));

        List<MachineCollector> collectors = new ArrayList<MachineCollector>();
        List<Thread> threads = new ArrayList<Thread>();

        for (MachineConfig machine : config.getMachines()) {
            MachineCollector collector =
                    new MachineCollector(machine, publisher, config.getTopicPrefix());
            collectors.add(collector);
            Thread thread = new Thread(() -> collector.run(stop), machine.getMachineId());
            threads.add(thread);
            thread.start();
        }

        try {
            while (stop.getCount() > 0 && anyAlive(threads)) {
                if (stop.await(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    break;
                }
                writeMetrics(config, collectors);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            stop.countDown();
            for (Thread thread : threads) {
                try {
                    thread.join(5_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            publisher.close();
        }
        return 0;
    }

    private static void writeMetrics(GatewayConfig config, List<MachineCollector> collectors) {
        Path metricsPath = config.getMetricsPath();
        if (metricsPath == null) {
            return;
        }
        for (MachineCollector collector : collectors) {
            String fileName = stripExtension(metricsPath.getFileName().toString())
                    + "-" + collector.getConfig().getMachineId() + ".prom";
            collector.writeMetricsFile(metricsPath.resolveSibling(fileName));
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static boolean anyAlive(List<Thread> threads) {
        for (Thread thread : threads) {
            if (thread.isAlive()) {
                return true;
            }
        }
        return false;
    }

    private static int commandConnect(Map<String, String> options) {
        boolean ok = clientFrom(options).connect();
        System.out.println(ok ? "связь есть" : "машина не ответила");
        return ok ? 0 : 1;
    }

    private static int commandGetId(Map<String, String> options) {
        Map<String, ParameterInfo> parameters =
                new TreeMap<String, ParameterInfo>(clientFrom(options).getId());
        for (ParameterInfo info : parameters.values()) {
            System.out.printf("%-28s %s %s %-12s %s%n",
                    info.getName(),
                    info.getDataType(),
                    info.isWritable() ? "RW" : "RO",
                    info.getUnit(),
                    info.getDescription());
        }
        System.err.println();
        System.err.println("всего параметров: " + parameters.size());
        return 0;
    }

    private static int commandSimulate(Map<String, String> options) {
        MachineSimulator simulator = new MachineSimulator(
                Paths.get(required(options, "session-dir")),
                options.getOrDefault("machine-id", "IMM-SIM-01"),
                Integer.parseInt(options.getOrDefault("max-sessions", "4")),
                Double.parseDouble(options.getOrDefault("cycle-time", "12.0")),
                0.02d,
                1L);

        long cyclePeriod = (long) (Double.parseDouble(
                options.getOrDefault("cycle-period", "1.0")) * 1000.0d);
        SimulatorThread thread = new SimulatorThread(simulator, cyclePeriod);
        thread.start();

        System.out.println("симулятор " + simulator.getMachineId() + " работает в "
                + simulator.getSessionDir() + ", Ctrl+C для остановки");
        Runtime.getRuntime().addShutdownHook(new Thread(thread::stop, "em63-sim-shutdown"));

        while (!thread.await(1_000L)) {
            // работаем до сигнала остановки
        }
        return 0;
    }

    private static Em63Client clientFrom(Map<String, String> options) {
        return Em63Client.builder(
                        Paths.get(required(options, "session-dir")),
                        Paths.get(options.getOrDefault("work-dir", "./work")))
                .maxSessions(Integer.parseInt(options.getOrDefault("max-sessions", "4")))
                .build();
    }

    private static Publisher buildPublisher(GatewayConfig config) {
        if (config.getMqtt().isEnabled()) {
            return new BufferedPublisher(new MqttPublisher(
                    config.getMqtt(), config.getTopicPrefix() + "/gateway/status"));
        }
        Path path = config.getJsonlPath() == null
                ? Paths.get("./em63-output.jsonl")
                : config.getJsonlPath();
        return new BufferedPublisher(new JsonlPublisher(path));
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new LinkedHashMap<String, String>();
        for (int i = 1; i < args.length; i++) {
            String argument = args[i];
            if (!argument.startsWith("--")) {
                continue;
            }
            String key = argument.substring(2);
            int equals = key.indexOf('=');
            if (equals >= 0) {
                options.put(key.substring(0, equals), key.substring(equals + 1));
            } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                options.put(key, args[++i]);
            } else {
                options.put(key, "true");
            }
        }
        // короткий псевдоним для наиболее частого параметра
        if (!options.containsKey("config")) {
            for (int i = 1; i < args.length - 1; i++) {
                if ("-c".equals(args[i])) {
                    options.put("config", args[i + 1]);
                }
            }
        }
        return options;
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) {
            throw new IllegalArgumentException("не задан обязательный параметр --" + key);
        }
        return value;
    }

    private static void usage() {
        System.err.println("em63-gateway — шлюз EUROMAP 63 для ТПА ENGEL CC200");
        System.err.println();
        System.err.println("  run      --config <config.yaml>");
        System.err.println("  connect  --session-dir <каталог> [--work-dir <каталог>] [--max-sessions N]");
        System.err.println("  getid    --session-dir <каталог> [--work-dir <каталог>] [--max-sessions N]");
        System.err.println("  simulate --session-dir <каталог> [--machine-id ID]"
                + " [--cycle-time сек] [--cycle-period сек]");
    }
}
