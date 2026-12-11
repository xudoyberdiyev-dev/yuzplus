package uz.yuzplus.notification;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.docs.DocRef;
import uz.yuzplus.shared.docs.DocType;
import uz.yuzplus.shared.docs.DocumentDirectory;
import uz.yuzplus.shared.security.Actor;

/** CHT-1/2: hujjatni joriy foydalanuvchi koʻra oladimi — hujjat modullari ({@link DocumentDirectory}) orqali. */
@Component
class DocAccess {

    private final List<DocumentDirectory> directories;

    DocAccess(List<DocumentDirectory> directories) {
        this.directories = directories;
    }

    Optional<DocRef> find(DocType type, long id, Actor actor) {
        return directories.stream().filter(d -> d.types().contains(type)).findFirst().flatMap(d -> d.find(type, id, actor));
    }

    Optional<DocRef> findByNumber(String number, Actor actor) {
        return DocType.ofNumber(number)
                .flatMap(type -> directories.stream().filter(d -> d.types().contains(type)).findFirst()
                        .flatMap(d -> d.findByNumber(type, number, actor)));
    }

    /** Dasturdagi manzil (bildirishnoma va Telegram havolasi). */
    static String link(DocType type, long id) {
        return switch (type) {
            case ORDER -> "/orders?open=" + id + "&tab=comments";
            case RECEIPT -> "/receipts?open=" + id + "&tab=comments";
            case EXPECTED_RECEIPT -> "/expected-receipts/" + id + "?tab=comments";
            case CUSTOMER -> "/customers/" + id + "?tab=comments";
        };
    }
}
