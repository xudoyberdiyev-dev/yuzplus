package uz.yuzplus.shared.telegram;

import java.util.List;

/** V5-5: tasdiq soʻrovi — Telegram bogʻlagan, shu filialda tasdiqlash ruxsati bor xodimlarga (identity moduli amalga oshiradi). */
public interface TelegramNotifier {

    /**
     * @param permissions shulardan biri bor xodimlarga (masalan, approvals.director)
     * @param text        xabar matni (oddiy matn)
     */
    void approvalRequest(long orderId, long branchId, List<String> permissions, String text);
}
