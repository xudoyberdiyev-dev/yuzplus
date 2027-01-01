package uz.yuzplus.inventory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.db.ClientRequests;
import uz.yuzplus.shared.security.Actor;

/**
 * Ombor hujjatlari (HC, ZK, OK, FS) uchun takroriy yuborishdan himoya: {@link ClientRequests#replay} + izoh va qatorlar (partiya →
 * miqdor) solishtiriladi. Kalit oʻsha, mazmun boshqa boʻlsa — 409 {@code request.changed}: ekrandagidan boshqa miqdor jimgina qaytmaydi.
 * Chaqiruvchi avval manba zonaga kirish huquqini (filial) tekshiradi.
 */
@Component
public class StockDocReplay {

    private final JdbcClient jdbc;
    private final ClientRequests clientRequests;

    public StockDocReplay(JdbcClient jdbc, ClientRequests clientRequests) {
        this.jdbc = jdbc;
        this.clientRequests = clientRequests;
    }

    /** Shu kalit bilan yaratilgan hujjat id si yoki boʻsh (kalitsiz yoki birinchi soʻrov). */
    @Transactional(propagation = Propagation.MANDATORY)
    public <L> Optional<Long> find(ClientRequests.Doc doc, UUID key, Actor actor, Map<String, ?> expected, String note, List<L> lines,
            ToLongFunction<L> batch, ToLongFunction<L> qty) {
        Optional<Long> again = clientRequests.replay(doc, key, actor.employeeId(), expected);
        if (again.isEmpty()) {
            return again;
        }
        if (!sameContent(doc, again.get(), note, lines, batch, qty)) {
            throw clientRequests.changed(doc, again.get());
        }
        return again;
    }

    /** Saqlangan izoh va qatorlar (partiya → miqdor) soʻrovdagi bilan bir xilmi. Zona/ombor — chaqiruvchida. */
    @Transactional(propagation = Propagation.MANDATORY)
    public <L> boolean sameContent(ClientRequests.Doc doc, long id, String note, List<L> lines, ToLongFunction<L> batch,
            ToLongFunction<L> qty) {
        // Jadval nomlari — shu yerdagi oʻzgarmaslar (soʻrovdan emas)
        String head;
        String line;
        switch (doc) {
            case WRITE_OFF -> {
                head = "write_off";
                line = "write_off_line WHERE write_off_id";
            }
            case ZONE_TRANSFER -> {
                head = "zone_transfer";
                line = "zone_transfer_line WHERE transfer_id";
            }
            case WAREHOUSE_TRANSFER -> {
                head = "warehouse_transfer";
                line = "warehouse_transfer_line WHERE transfer_id";
            }
            case BRANCH_SALE -> {
                head = "branch_sale";
                line = "branch_sale_line WHERE sale_id";
            }
            default -> throw new IllegalArgumentException(doc.name());
        }
        String storedNote = jdbc.sql("SELECT coalesce(note, '') FROM " + head + " WHERE id = :id").param("id", id).query(String.class).single();
        Map<Long, Long> stored = new HashMap<>();
        jdbc.sql("SELECT batch_id, qty FROM " + line + " = :id")
                .param("id", id)
                .query((rs, i) -> stored.merge(rs.getLong("batch_id"), rs.getLong("qty"), Long::sum))
                .list();
        Map<Long, Long> sent = new HashMap<>();
        for (L l : lines) {
            sent.merge(batch.applyAsLong(l), qty.applyAsLong(l), Long::sum);
        }
        return Objects.equals(storedNote, note == null ? "" : note.strip()) && stored.equals(sent);
    }
}
