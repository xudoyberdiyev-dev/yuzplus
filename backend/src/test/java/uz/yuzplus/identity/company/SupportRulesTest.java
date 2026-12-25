package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import uz.yuzplus.identity.company.SupportRules.Priority;
import uz.yuzplus.identity.company.SupportRules.Sla;
import uz.yuzplus.identity.company.SupportRules.Status;

/** SA5-1: birinchi javob muddati (ish vaqti), SLA holati va holat oʻtishlari (Qoidalar «Murojaatlar va SLA»). */
class SupportRulesTest {

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(SupportRules.ZONE).toInstant();
    }

    @Test
    void firstResponseDue() {
        assertThat(SupportRules.firstResponseDue(at("2026-11-25T15:15"), Priority.HIGH)).isEqualTo(at("2026-11-25T16:15"));
        assertThat(SupportRules.firstResponseDue(at("2026-11-25T23:00"), Priority.MEDIUM)).isEqualTo(at("2026-11-26T03:00"));
        // dizayn #1055: seshanba 16:55 → chorshanba 16:55 (9 ish soati)
        assertThat(SupportRules.firstResponseDue(at("2026-11-24T16:55"), Priority.LOW)).isEqualTo(at("2026-11-25T16:55"));
        // juma 17:00 → dushanba 17:00; shanba → dushanba 18:00; ish vaqtidan oldin/keyin
        assertThat(SupportRules.firstResponseDue(at("2026-11-27T17:00"), Priority.LOW)).isEqualTo(at("2026-11-30T17:00"));
        assertThat(SupportRules.firstResponseDue(at("2026-11-28T12:00"), Priority.LOW)).isEqualTo(at("2026-11-30T18:00"));
        assertThat(SupportRules.firstResponseDue(at("2026-11-24T07:00"), Priority.LOW)).isEqualTo(at("2026-11-24T18:00"));
        assertThat(SupportRules.firstResponseDue(at("2026-11-24T18:00"), Priority.LOW)).isEqualTo(at("2026-11-25T18:00"));
    }

    @Test
    void sla() {
        Instant due = at("2026-11-25T16:15");
        assertThat(SupportRules.sla(Status.NEW, due, null, at("2026-11-25T15:30"))).isEqualTo(Sla.OK);
        assertThat(SupportRules.sla(Status.NEW, due, null, at("2026-11-25T15:46"))).isEqualTo(Sla.SOON);
        assertThat(SupportRules.sla(Status.IN_PROGRESS, due, null, due)).isEqualTo(Sla.OVERDUE);
        assertThat(SupportRules.sla(Status.WAITING, due, at("2026-11-25T16:00"), at("2026-11-26T10:00"))).isEqualTo(Sla.MET);
        assertThat(SupportRules.sla(Status.RESOLVED, due, at("2026-11-25T16:40"), at("2026-11-26T10:00"))).isEqualTo(Sla.LATE);
        assertThat(SupportRules.sla(Status.CLOSED, due, null, at("2026-11-26T10:00"))).isEqualTo(Sla.NONE);
    }

    @Test
    void transitions() {
        assertThat(SupportRules.allowed(Status.NEW, Status.IN_PROGRESS)).isTrue();
        assertThat(SupportRules.allowed(Status.IN_PROGRESS, Status.WAITING)).isTrue();
        assertThat(SupportRules.allowed(Status.WAITING, Status.RESOLVED)).isTrue();
        assertThat(SupportRules.allowed(Status.RESOLVED, Status.CLOSED)).isTrue();
        assertThat(SupportRules.allowed(Status.RESOLVED, Status.IN_PROGRESS)).isTrue();
        assertThat(SupportRules.allowed(Status.IN_PROGRESS, Status.CLOSED)).isFalse();
        assertThat(SupportRules.allowed(Status.RESOLVED, Status.WAITING)).isFalse();
        assertThat(SupportRules.allowed(Status.CLOSED, Status.IN_PROGRESS)).isFalse();
        assertThat(SupportRules.allowed(Status.IN_PROGRESS, Status.NEW)).isFalse();
        assertThat(SupportRules.allowed(Status.WAITING, Status.WAITING)).isFalse();
        assertThat(SupportRules.needsAssign(Status.RESOLVED)).isTrue();
        assertThat(SupportRules.needsAssign(Status.WAITING)).isFalse();
        assertThat(SupportRules.afterCustomerMessage(Status.WAITING)).isEqualTo(Status.IN_PROGRESS);
        assertThat(SupportRules.afterCustomerMessage(Status.RESOLVED)).isEqualTo(Status.IN_PROGRESS);
        assertThat(SupportRules.afterCustomerMessage(Status.NEW)).isEqualTo(Status.NEW);
        assertThat(SupportRules.afterCustomerMessage(Status.CLOSED)).isNull();
    }
}
