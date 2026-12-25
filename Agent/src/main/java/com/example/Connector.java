package com.example;

import com.fazecast.jSerialComm.SerialPort;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public class Connector {
    public static final String LOCAL_SIM = "SIM_LOCAL";

    private final String url;
    private final String token;
    private final String portName;   // null = имитатор
    private final int baud;
    private final Consumer<String> logConsumer;   // куда писать журнал

    private volatile boolean running = false;
    private volatile WebSocket ws = null;
    private volatile SerialPort port = null;
    private final AtomicBoolean authOk = new AtomicBoolean(false);
    private volatile CompletableFuture<Void> closed = new CompletableFuture<>();
    private volatile BlockingQueue<byte[]> serialQueue = null;

    // ← НОВОЕ: парсеры полей JSON (структура фиксированная, Jackson не нужен)

    public Connector(String url, String token, String portName, int baud, Consumer<String> logConsumer) {
        this.url = url;
        this.token = token;
        this.portName = portName;
        this.baud = baud;
        this.logConsumer = logConsumer;
    }

    private void log(String line) {

        logConsumer.accept(java.time.LocalTime.now().withNano(0) + " " + line);
    }

    public boolean isRemoteSimulator() {
        return portName == null;
    }

    public boolean isLocalSimulator() {
        return LOCAL_SIM.equals(portName);
    }

    public boolean isSimulator() {
        return isRemoteSimulator() || isLocalSimulator();
    }

    public void start() {
        running = true;
        Thread.ofVirtual().name("agent-main").start(this::runLoop);
    }

    public void stop() {
        running = false;
        WebSocket w = ws;
        if (w != null) w.sendClose(WebSocket.NORMAL_CLOSURE, "stop");
        SerialPort p = port;
        if (p != null) p.closePort();
        closed.complete(null);
    }

    @SuppressWarnings("BusyWait")
    private void runLoop() {
        try {
            while (running) {
                try {
                    if (isLocalSimulator()) {
                        log("Режим имитатора (локальный порт): обмен идёт через виртуальный порт");
                    } else if (isRemoteSimulator()) {
                        log("Режим имитатора (удалённый): всё, что придёт с сервера, вернётся обратно");
                    } else if (port == null || !port.isOpen()) {
                        port = openPort();
                        log("Открыт порт " + portName + " @ " + baud);
                        Thread.ofVirtual().name("serial-reader").start(this::serialReadLoop);
                    }

                    closed = new CompletableFuture<>();   // новый future ДО connect — см. Listener
                    connect();
                    Thread hb = Thread.ofVirtual()
                            .name("heartbeat")
                            .start(() -> heartbeatLoop(closed));

                    closed.join();          // теперь реально ждём закрытия соединения
                    hb.interrupt();         // будим спящий heartbeat, чтобы поток завершился

                    if (!running) break;
                    log("Соединение закрыто, переподключение через 3 сек...");
                } catch (Exception e) {
                    Throwable cause = (e.getCause() != null) ? e.getCause() : e;
                    log("Ошибка соединения: " + cause);
                }
                if (running) {
                    Thread.sleep(3000);
                    authOk.set(false);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (port != null) port.closePort();
            log("Агент остановлен");
        }
    }

    private SerialPort openPort() {
        SerialPort p = SerialPort.getCommPort(portName);
        p.setBaudRate(baud);
        p.setNumDataBits(8);
        p.setNumStopBits(SerialPort.ONE_STOP_BIT);
        p.setParity(SerialPort.NO_PARITY);
        p.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);
        p.setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, 500, 0);
        if (!p.openPort()) {
            throw new IllegalStateException("Не удалось открыть " + portName
                    + ". Проверьте, что порт не занят другим приложением.");
        }
        return p;
    }


    private void serialReadLoop() {
        byte[] buf = new byte[1024];
        SerialPort p = port;
        while (p != null && p.isOpen()) {
            int n = p.readBytes(buf, buf.length);
            if (n <= 0) continue;
            if (!authOk.get()) continue;

            byte[] chunk = java.util.Arrays.copyOfRange(buf, 0, n);
            BlockingQueue<byte[]> q = serialQueue;
            if (q != null) {
                try {
                    q.put(chunk);   // ждём места, байты не теряем
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;          // поток прерван — выходим из цикла чтения
                }                      // байты ждут своего обмена
            } else {
                log(">>> Данные порта без активного запроса: " + HexFormat.of().formatHex(chunk));
            }
        }
    }


    private void connect() {
        HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create(url), new Listener())
                .join();
    }

    private class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();
        private final CompletableFuture<Void> myClosed = closed;

        @Override
        public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            webSocket.sendText(token, true);   // первое сообщение — токен
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String msg = buffer.toString();
                buffer.setLength(0);

                if (msg.startsWith("AUTH_OK:")) {
                    authOk.set(true);
                    log("Авторизация пройдена: " + msg);
                } else if (msg.contains("\"type\":\"exchange\"")) {
                    handleExchangeMessage(w,msg);              // ← наша ветка протокола обмена
                } else if (msg.equals("PONG") || msg.equals("PING")) {
                    log("<<< Служебное: " + msg);   // уровень «сервер ↔ агент», в порт не отправляем
                }  else if (isSimulator()) {
                    Thread.ofVirtual().start(() -> {
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException ignored) {
                        }
                        if (running) w.sendText(msg, true);
                    });
                } else {
                    writeToSerial(msg);
                }
                }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
            log("Соединение закрыто: " + code + " " + reason);
            myClosed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket w, Throwable error) {
            log("Ошибка WebSocket: " + error.getMessage());
            myClosed.complete(null);
        }
    }

    private void handleExchangeMessage(WebSocket w,String json) {
        String requestId = extractField(json, "requestId");
        String frameHex = extractField(json, "frameHex");

        if (requestId == null || frameHex == null || frameHex.length() % 2 != 0) {
            log("Некорректное сообщение обмена: " + json);
            return;
        }

        byte[] frame;
        try {
            frame = HexFormat.of().parseHex(frameHex);
        } catch (IllegalArgumentException e) {
            log("Не удалось разобрать frameHex: " + e.getMessage());
            return;
        }

        log("<<< Запрос обмена " + requestId + " (" + frame.length + " байт): " + frameHex);

        // Виртуальный поток, чтобы не блокировать чтение сообщений
        Thread.ofVirtual().name("exchange-" + requestId).start(() -> {
            try {
                byte[] response;
                if (isRemoteSimulator()) {
                    Thread.sleep(200);
                    response = frame;                       // эхо сразу по сети
                    log(">>> Эхо (удалённый имитатор): " + requestId);
                } else if (isLocalSimulator()) {
                    response = localPortExchange(frame);
                } else {
                    response = serialExchange(frame);
                }
                sendResponse(w, requestId, response);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log("Ошибка обмена " + requestId + ": " + e.getMessage());
                sendResponse(w,requestId, new byte[0]); // пустой ответ = обмен не удался
            }
        });
    }

    // ← НОВОЕ: записать кадр в COM и собрать ответ
    private byte[] serialExchange(byte[] frame) throws InterruptedException {
        BlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        serialQueue = q;
        try {
            SerialPort p = port;
            if (p == null || !p.isOpen()) return new byte[0];

            p.writeBytes(frame, frame.length);
            log(">>> Записано в порт: " + HexFormat.of().formatHex(frame));

            return readResponse(q);          // ← было readResponse(q, frame.length)
        } finally {
            serialQueue = null;
        }
    }

    // ← НОВОЕ: собираем ответ до длины запроса, ждём хвост, таймаут 3 сек
    private byte[] readResponse(BlockingQueue<byte[]> q) throws InterruptedException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long deadline = System.currentTimeMillis() + 3000;
        int silence = 0;

        while (System.currentTimeMillis() < deadline) {
            byte[] chunk = q.poll(50, TimeUnit.MILLISECONDS);
            if (chunk == null) {
                if (out.size() > 0) {
                    silence += 50;
                    if (silence >= 200) break;   // 200 мс без новых байтов — ответ окончен
                }
                continue;
            }
            out.writeBytes(chunk);
            silence = 0;
        }
        return out.toByteArray();
    }

    // ← НОВОЕ: ответ серверу в формате протокола
    private void sendResponse(WebSocket target,String requestId, byte[] response) {
        String json = "{\"type\":\"response\",\"requestId\":\"" + requestId
                + "\",\"responseHex\":\"" + HexFormat.of().formatHex(response) + "\"}";
        log(">>> Ответ серверу (" + response.length + " байт)");
        if (target != null && running) target.sendText(json, true);
    }

    // ← НОВОЕ: простое извлечение поля из JSON без библиотек
    private static String extractField(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private void writeToSerial(String message) {
        SerialPort p = port;
        if (p == null || !p.isOpen()) {
            log("Порт не открыт — команда потеряна: " + message);
            return;
        }
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        p.writeBytes(data, data.length);
    }
    // Обмен через виртуальный локальный порт: тот же путь, что с реальным COM,
// только «железо» на другом конце — эмулятор в памяти

    private byte[] localPortExchange(byte[] frame) throws InterruptedException {
        BlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        serialQueue = q;
        try {
            log(">>> Записано в виртуальный порт: " + HexFormat.of().formatHex(frame));

            // «устройство» на другом конце виртуального порта
            Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(150);          // имитация времени отклика устройства
                    q.put(emulateDevice(frame));
                } catch (InterruptedException ignored) {
                }
            });

            return readResponse(q);             // сбор ответа — тот же код, что и с реального COM
        } finally {
            serialQueue = null;
        }
    }

    // Поведение «устройства». Пока — эхо, как у реального контроллера.
// Позже здесь можно отвечать по протоколу панелей: статусные байты, ACK и т.д.
    private byte[] emulateDevice(byte[] frame) {
        return frame;
    }

    @SuppressWarnings("BusyWait")
    private void heartbeatLoop(CompletableFuture<Void> connClosed) {
        while (running) {
            try {
                Thread.sleep(15000);
                WebSocket w = ws;
                if (w == null || w.isOutputClosed()) {
                    log("Канал закрыт — heartbeat завершается");
                    connClosed.complete(null);          // разбудить runLoop для реконнекта
                    return;
                }
                w.sendText("PING", true).exceptionally(e -> {
                    log("PING не отправлен: " + e.getMessage());
                    connClosed.complete(null);
                    return null;
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
