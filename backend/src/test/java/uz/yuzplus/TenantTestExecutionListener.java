package uz.yuzplus;

import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA0-4: testlar qatʼiy rejimda (kontekstsiz ulanish — xato). Test metodining oʻzi (fiksturalar, tekshiruv soʻrovlari)
 * 1-kompaniyada ishlaydi; HTTP soʻrovlar sessiyadagi kompaniya bilan, fon ishlari — oʻz konteksti bilan.
 */
public class TenantTestExecutionListener implements TestExecutionListener {

    private static final String SCOPE = TenantTestExecutionListener.class.getName() + ".scope";
    private static final String CLASS_SCOPE = TenantTestExecutionListener.class.getName() + ".classScope";

    @Override
    public void beforeTestClass(TestContext testContext) {
        testContext.setAttribute(CLASS_SCOPE, TenantContext.enter(Tenant.DEFAULT));
    }

    @Override
    public void afterTestClass(TestContext testContext) {
        if (testContext.removeAttribute(CLASS_SCOPE) instanceof TenantContext.Scope scope) {
            scope.close();
        }
    }

    @Override
    public void beforeTestMethod(TestContext testContext) {
        testContext.setAttribute(SCOPE, TenantContext.enter(Tenant.DEFAULT));
    }

    @Override
    public void afterTestMethod(TestContext testContext) {
        if (testContext.removeAttribute(SCOPE) instanceof TenantContext.Scope scope) {
            scope.close();
        }
    }
}
