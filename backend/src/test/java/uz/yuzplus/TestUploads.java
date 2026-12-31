package uz.yuzplus;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Fayl yuklash testlari uchun: kichik PDF va bir vaqtda yuklash. */
public final class TestUploads {

    private TestUploads() {}

    public static RequestBuilder pdf(String url, Cookie session) {
        return MockMvcRequestBuilders.multipart(url)
                .file(new MockMultipartFile("file", "f.pdf", "application/pdf", "%PDF-1.4 sinov".getBytes(StandardCharsets.UTF_8)))
                .with(csrf())
                .cookie(session);
    }

    /** {@code n} ta bir vaqtda yuklash — HTTP holatlari, oʻsish tartibida. */
    public static List<Integer> parallel(MockMvc mvc, String url, Cookie session, int n) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> out = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            List<Future<Integer>> all = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                all.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return mvc.perform(pdf(url, session)).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> f : all) {
                out.add(f.get(60, TimeUnit.SECONDS));
            }
        }
        return out.stream().sorted().toList();
    }
}
