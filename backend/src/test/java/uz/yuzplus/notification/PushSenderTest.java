package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class PushSenderTest {

    @Test
    void payloadEscapesAndCarriesLink() {
        String json = PushSender.payload(List.of("ExponentPushToken[a]", "ExponentPushToken[b]"), "Yangi reys: \"RS-1\"", null, "/driver");
        assertThat(json).startsWith("[{\"to\":\"ExponentPushToken[a]\",\"title\":\"Yangi reys: \\\"RS-1\\\"\"")
                .contains("{\"to\":\"ExponentPushToken[b]\"")
                .contains("\"data\":{\"link\":\"/driver\"}")
                .doesNotContain("\"body\"")
                .endsWith("}]");
        assertThat(PushSender.payload(List.of("ExponentPushToken[a]"), "T", "B", null)).contains("\"body\":\"B\"", "\"link\":null");
        assertThat(PushSender.quote("a\nb\\")).isEqualTo("\"a\\nb\\\\\"");
    }

    /** 250 ta qurilma — 100 + 100 + 50; ikkinchi boʻlak xato bersa ham uchinchisi ketadi, javob oʻz boʻlagi tokenlariga bogʻlanadi. */
    @Test
    void deliversInChunksAndSurvivesFailedChunk() throws Exception {
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            sizes.add(request.split("\"to\":", -1).length - 1);
            if (sizes.size() == 2) {
                exchange.close(); // javobsiz uzilish
                return;
            }
            String ok = sizes.size() == 1 ? "{\"data\":[]}"
                    : "{\"data\":[{\"status\":\"error\",\"details\":{\"error\":\"DeviceNotRegistered\"}}]}";
            byte[] body = ok.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        when(jdbc.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        PushSender push = new PushSender(jdbc, true, "http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try {
            push.deliver(IntStream.range(0, 250).mapToObj(i -> "ExponentPushToken[" + i + "]").toList(), "T", "B", null);
        } finally {
            push.shutdown();
            server.stop(0);
        }
        assertThat(sizes).containsExactly(100, 100, 50);
        verify(spec, times(1)).update();
        verify(spec).param("t", "ExponentPushToken[200]");
    }
}
