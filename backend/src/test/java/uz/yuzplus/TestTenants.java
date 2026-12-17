package uz.yuzplus;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** SA0-4: testlardagi parallel oqimlar (qatʼiy rejim) — har ishchi oqim 1-kompaniyada. */
public final class TestTenants {

    private TestTenants() {}

    public static ExecutorService pool(int threads) {
        return Executors.newFixedThreadPool(threads, r -> new Thread(() -> {
            TenantContext.enter(Tenant.DEFAULT); // oqim tugaguncha
            r.run();
        }));
    }
}
